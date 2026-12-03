package com.buildingscanner.core.export

import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.recon.Mesh
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads and writes binary glTF 2.0 (`.glb`), the format scans are saved in.
 *
 * A GLB opens in common 3D software (Blender, Windows 3D Viewer, web viewers). Ours holds:
 *  - the scanned surface as one mesh with a colour per vertex (linear, 16 bit, as glTF specifies),
 *  - one empty node per recognised object, at the object's position, with its details in `extras`,
 *  - the whole [ScanScene] under `scenes[0].extras.buildingScan`.
 */
object Glb {
    private const val MAGIC = 0x46546C67 // "glTF"
    private const val CHUNK_JSON = 0x4E4F534A
    private const val CHUNK_BIN = 0x004E4942
    const val SCENE_EXTRA = "buildingScan"

    /**
     * glTF wants vertex colours as linear light, while camera pixels are sRGB. Converting to
     * 16 bit keeps the dark shades from banding.
     */
    private val LINEAR = ShortArray(256) { i ->
        val c = i / 255.0
        val linear = if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        Math.round(linear * 65535.0).toInt().toShort()
    }

    fun write(file: File, mesh: Mesh, scene: ScanScene) {
        val vertexCount = mesh.vertexCount
        val positionsLength = vertexCount * 12
        val colorsLength = vertexCount * 8
        val indicesLength = mesh.indices.size * 4
        val binLength = positionsLength + colorsLength + indicesLength // each part is a multiple of 4

        val json = buildJsonObject {
            putJsonObject("asset") {
                put("version", "2.0")
                put("generator", "building-scanner-3d")
            }
            put("scene", 0)
            if (vertexCount > 0) {
                putJsonArray("extensionsUsed") { add("KHR_materials_unlit") }
                putJsonArray("buffers") { addJsonObject { put("byteLength", binLength) } }
                putJsonArray("bufferViews") {
                    addJsonObject {
                        put("buffer", 0); put("byteOffset", 0); put("byteLength", positionsLength); put("target", 34962)
                    }
                    addJsonObject {
                        put("buffer", 0); put("byteOffset", positionsLength); put("byteLength", colorsLength)
                        put("target", 34962)
                    }
                    addJsonObject {
                        put("buffer", 0); put("byteOffset", positionsLength + colorsLength)
                        put("byteLength", indicesLength); put("target", 34963)
                    }
                }
                val bounds = mesh.bounds()!!
                putJsonArray("accessors") {
                    addJsonObject {
                        put("bufferView", 0); put("componentType", 5126); put("count", vertexCount); put("type", "VEC3")
                        putJsonArray("min") { bounds.min.forEach { add(it) } }
                        putJsonArray("max") { bounds.max.forEach { add(it) } }
                    }
                    addJsonObject {
                        put("bufferView", 1); put("componentType", 5123); put("normalized", true)
                        put("count", vertexCount); put("type", "VEC4")
                    }
                    addJsonObject {
                        put("bufferView", 2); put("componentType", 5125); put("count", mesh.indices.size)
                        put("type", "SCALAR")
                    }
                }
                putJsonArray("materials") {
                    addJsonObject {
                        put("name", "scan")
                        put("doubleSided", true)
                        putJsonObject("pbrMetallicRoughness") {
                            put("metallicFactor", 0)
                            put("roughnessFactor", 1)
                        }
                        // Colours come straight from the camera, so they already include the lighting.
                        putJsonObject("extensions") { putJsonObject("KHR_materials_unlit") {} }
                    }
                }
                putJsonArray("meshes") {
                    addJsonObject {
                        put("name", "scan")
                        putJsonArray("primitives") {
                            addJsonObject {
                                putJsonObject("attributes") { put("POSITION", 0); put("COLOR_0", 1) }
                                put("indices", 2)
                                put("material", 0)
                                put("mode", 4)
                            }
                        }
                    }
                }
            }
            put("nodes", nodes(scene, hasMesh = vertexCount > 0))
            put("scenes", scenes(scene, hasMesh = vertexCount > 0))
        }

        BufferedOutputStream(file.outputStream(), 1 shl 16).use { out ->
            val jsonBytes = padded(json.toString().toByteArray(Charsets.UTF_8), ' '.code.toByte())
            val hasBin = binLength > 0
            val total = 12 + 8 + jsonBytes.size + if (hasBin) 8 + binLength else 0
            out.writeInts(MAGIC, 2, total, jsonBytes.size, CHUNK_JSON)
            out.write(jsonBytes)
            if (hasBin) {
                out.writeInts(binLength, CHUNK_BIN)
                val buf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
                fun flushIfNeeded(need: Int) {
                    if (buf.remaining() < need) {
                        out.write(buf.array(), 0, buf.position())
                        buf.clear()
                    }
                }
                for (p in mesh.positions) { flushIfNeeded(4); buf.putFloat(p) }
                for (v in 0 until vertexCount) {
                    flushIfNeeded(8)
                    buf.putShort(LINEAR[mesh.colors[v * 3].toInt() and 0xFF])
                    buf.putShort(LINEAR[mesh.colors[v * 3 + 1].toInt() and 0xFF])
                    buf.putShort(LINEAR[mesh.colors[v * 3 + 2].toInt() and 0xFF])
                    buf.putShort(0xFFFF.toShort())
                }
                for (i in mesh.indices) { flushIfNeeded(4); buf.putInt(i) }
                out.write(buf.array(), 0, buf.position())
            }
        }
    }

    /**
     * Replaces the scene description inside an existing GLB (for example after the AI pass has
     * added objects) without touching the mesh data.
     */
    fun updateScene(file: File, scene: ScanScene) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        RandomAccessFile(file, "r").use { src ->
            val header = ByteArray(20)
            src.readFully(header)
            val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(hb.getInt(0) == MAGIC) { "not a GLB file" }
            val jsonLength = hb.getInt(12)
            require(hb.getInt(16) == CHUNK_JSON) { "GLB has no JSON chunk" }
            val jsonBytes = ByteArray(jsonLength)
            src.readFully(jsonBytes)
            val old = Json.parseToJsonElement(String(jsonBytes, Charsets.UTF_8)).jsonObject
            val hasMesh = old["meshes"] != null
            val updated = JsonObject(old.toMutableMap().apply {
                put("nodes", nodes(scene, hasMesh))
                put("scenes", scenes(scene, hasMesh))
            })
            val newJson = padded(updated.toString().toByteArray(Charsets.UTF_8), ' '.code.toByte())
            val rest = src.length() - src.filePointer
            BufferedOutputStream(tmp.outputStream(), 1 shl 16).use { out ->
                out.writeInts(MAGIC, 2, (12 + 8 + newJson.size + rest).toInt(), newJson.size, CHUNK_JSON)
                out.write(newJson)
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = src.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        if (!file.delete() || !tmp.renameTo(file)) error("could not replace ${file.name}")
    }

    /** Reads the scene description back out of a GLB written by this app. */
    fun readScene(file: File): ScanScene? {
        val json = readJson(file)
        val extra = json["scenes"]?.jsonArray?.firstOrNull()?.jsonObject?.get("extras")?.jsonObject?.get(SCENE_EXTRA)
            ?: return null
        return SceneJson.decodeFromJsonElement(ScanScene.serializer(), extra)
    }

    fun readJson(file: File): JsonObject {
        DataInputStream(file.inputStream().buffered()).use { input ->
            val header = ByteArray(20)
            input.readFully(header)
            val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(hb.getInt(0) == MAGIC) { "not a GLB file" }
            val jsonBytes = ByteArray(hb.getInt(12))
            input.readFully(jsonBytes)
            return Json.parseToJsonElement(String(jsonBytes, Charsets.UTF_8)).jsonObject
        }
    }

    private fun nodes(scene: ScanScene, hasMesh: Boolean): JsonArray = buildJsonArray {
        // Node 0: the scanned surface. Node 1: parent of one empty node per object.
        addJsonObject {
            put("name", "scan")
            if (hasMesh) put("mesh", 0)
        }
        addJsonObject {
            put("name", "objects")
            if (scene.objects.isNotEmpty()) {
                putJsonArray("children") { scene.objects.indices.forEach { add(it + 2) } }
            }
        }
        for (o in scene.objects) {
            addJsonObject {
                put("name", "${o.category}: ${o.label}")
                putJsonArray("translation") { o.center.forEach { add(it) } }
                putJsonObject("extras") {
                    put("id", o.id)
                    put("category", o.category)
                    put("label", o.label)
                    o.areaId?.let { id -> scene.areas.firstOrNull { it.id == id }?.let { put("area", it.name) } }
                    putJsonArray("size") { o.size.forEach { add(it) } }
                    for ((k, v) in o.attributes) put("attr_$k", JsonPrimitive(v))
                }
            }
        }
    }

    private fun scenes(scene: ScanScene, hasMesh: Boolean): JsonArray = buildJsonArray {
        addJsonObject {
            put("name", scene.name)
            putJsonArray("nodes") { add(0); add(1) }
            putJsonObject("extras") {
                put(SCENE_EXTRA, SceneJson.encodeToJsonElement(scene))
            }
        }
    }

    private fun padded(bytes: ByteArray, pad: Byte): ByteArray {
        val rem = bytes.size % 4
        if (rem == 0) return bytes
        val out = bytes.copyOf(bytes.size + 4 - rem)
        for (i in bytes.size until out.size) out[i] = pad
        return out
    }

    private fun OutputStream.writeInts(vararg values: Int) {
        val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buf.putInt(it) }
        write(buf.array())
    }
}
