package com.buildingscanner.app.data

import android.content.Context
import com.buildingscanner.core.export.Glb
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.qa.QaAnswer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One line of the conversation about a scan. */
@Serializable
data class ChatMessage(
    val question: String,
    val answer: String,
    val highlightIds: List<String> = emptyList(),
    /** "offline" or the name of the model that answered. */
    val source: String = "offline",
    /** Set when Claude could not be reached and the offline answer was used instead. */
    val note: String? = null,
) {
    fun toAnswer() = QaAnswer(answer, highlightIds, source)
}

/**
 * Scans on the phone's storage. Each scan is a folder:
 *
 *     scans/<id>/model.glb        the 3D model, with the scene description inside
 *     scans/<id>/scene.json       the scene description on its own
 *     scans/<id>/keyframes/       photos and their depth images
 *     scans/<id>/recording.bin    the depth images the model was built from (optional)
 *     scans/<id>/chat.json        questions asked about the scan
 */
class ScanStore(context: Context) {
    val root: File = File(context.filesDir, "scans").apply { mkdirs() }
    private val exports: File = File(context.cacheDir, "exports")

    private val _scans = MutableStateFlow<List<ScanScene>>(emptyList())

    /** All finished scans, newest first. Call [refresh] after anything changes on disk. */
    val scans: StateFlow<List<ScanScene>> = _scans

    fun folder(id: String) = File(root, id)

    fun refresh() {
        _scans.value = (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { dir -> runCatching { load(dir.name) }.getOrNull() }
            .sortedByDescending { it.createdAt }
    }

    fun load(id: String): ScanScene? {
        val file = File(folder(id), SCENE_FILE)
        if (!file.exists()) return null
        return SceneJson.decodeFromString(ScanScene.serializer(), file.readText())
    }

    /** Saves the scene description, both as scene.json and inside the GLB. */
    fun save(scene: ScanScene) {
        val dir = folder(scene.id)
        val tmp = File(dir, "$SCENE_FILE.tmp")
        tmp.writeText(SceneJson.encodeToString(ScanScene.serializer(), scene))
        val target = File(dir, SCENE_FILE)
        target.delete()
        tmp.renameTo(target)
        val glb = File(dir, scene.mesh.file)
        if (glb.exists()) Glb.updateScene(glb, scene)
        refresh()
    }

    fun delete(id: String) {
        folder(id).deleteRecursively()
        refresh()
    }

    /** Removes folders of scans that were started but never finished. */
    fun removeUnfinished() {
        for (dir in root.listFiles() ?: emptyArray()) {
            if (dir.isDirectory && !File(dir, SCENE_FILE).exists()) dir.deleteRecursively()
        }
    }

    fun readDepth(scanId: String, keyframe: Keyframe): ShortArray {
        val bytes = File(folder(scanId), keyframe.depthFile).readBytes()
        val out = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }

    fun loadChat(id: String): List<ChatMessage> {
        val file = File(folder(id), CHAT_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            SceneJson.decodeFromString(ListSerializer(ChatMessage.serializer()), file.readText())
        }.getOrDefault(emptyList())
    }

    fun saveChat(id: String, messages: List<ChatMessage>) {
        File(folder(id), CHAT_FILE).writeText(
            SceneJson.encodeToString(ListSerializer(ChatMessage.serializer()), messages),
        )
    }

    /** Packs a whole scan folder into one zip in the cache, ready to share. */
    fun exportZip(scene: ScanScene): File {
        exports.mkdirs()
        exports.listFiles()?.forEach { it.delete() }
        val out = File(exports, safeName(scene.name) + ".zip")
        val dir = folder(scene.id)
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            dir.walkTopDown().filter { it.isFile && it.name != CHAT_FILE && !it.name.endsWith(".tmp") }.forEach { file ->
                zip.putNextEntry(ZipEntry(file.relativeTo(dir).invariantSeparatorsPath))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out
    }

    /** Copies the GLB to the cache under the scan's name, ready to share. */
    fun exportGlb(scene: ScanScene): File {
        exports.mkdirs()
        exports.listFiles()?.forEach { it.delete() }
        val out = File(exports, safeName(scene.name) + ".glb")
        File(folder(scene.id), scene.mesh.file).copyTo(out, overwrite = true)
        return out
    }

    private fun safeName(name: String) =
        name.replace(Regex("[^A-Za-z0-9 _-]+"), "").trim().replace(' ', '_').ifEmpty { "scan" }

    companion object {
        const val SCENE_FILE = "scene.json"
        const val CHAT_FILE = "chat.json"
    }
}
