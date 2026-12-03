package com.buildingscanner.core.sim

import com.buildingscanner.core.export.Glb
import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.MeshInfo
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.recon.DepthColour
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.recon.Mesh
import com.buildingscanner.core.recon.PoseTrack
import com.buildingscanner.core.recon.ScanRecording
import com.buildingscanner.core.recon.TsdfVolume
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/**
 * Builds the 3D model of a scan again from the photos and depth images saved with it, using this
 * version of the engine, and draws pictures of the result. This is how a scan sent in from a phone
 * is examined on a computer:
 *
 *     ../gradlew rebuildScan --args="<scan folder> <output folder>"
 *
 * A scan made with version 0.2 or later holds a recording of every depth image it was built from,
 * and the rebuilt model matches the phone's. Older scans only hold the depth of the photos they kept,
 * one every step or turn, so their rebuilt model is coarser; it shows the same faults, though.
 *
 * Settings can follow as name=value: maxDepth, minWeight, minConfidence, minPiece, voxel, truncation, carve=off.
 */
object RebuildScan {
    /**
     * @param frames the depth image of each kept photo, with its colours
     * @param recorded every depth image the scan was built from, with colours, when the scan has a recording
     */
    class Loaded(val scene: ScanScene, val keyframes: List<Keyframe>, val frames: List<DepthFrame>, val recorded: List<DepthFrame>)

    fun load(folder: File): Loaded {
        val scene = SceneJson.decodeFromString(ScanScene.serializer(), File(folder, "scene.json").readText())
        val keyframes = ArrayList<Keyframe>()
        val frames = ArrayList<DepthFrame>()
        val photos = ArrayList<BufferedImage>()
        for (k in scene.keyframes) {
            val depthFile = File(folder, k.depthFile)
            val photoFile = File(folder, k.file)
            if (!depthFile.exists() || !photoFile.exists()) continue
            val depth = ShortArray(k.depthWidth * k.depthHeight)
            ByteBuffer.wrap(depthFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(depth)
            val photo = ImageIO.read(photoFile)
            keyframes.add(k)
            photos.add(photo)
            frames.add(DepthFrame(k.depthWidth, k.depthHeight, depth, k.fx, k.fy, k.cx, k.cy, k.pose.toFloatArray(), colours(k, photo)))
        }

        val recorded = ArrayList<DepthFrame>()
        val recording = File(folder, ScanRecording.FILE_NAME)
        if (recording.exists()) {
            ScanRecording.read(recording) { entry -> recorded.add(coloured(entry.frame, keyframes, photos)) }
        }
        return Loaded(scene, keyframes, frames, recorded)
    }

    /** A recorded depth image has no colour of its own; take it from the photo taken from the most similar place. */
    private fun coloured(f: DepthFrame, keyframes: List<Keyframe>, photos: List<BufferedImage>): DepthFrame {
        var best = -1
        var bestCost = Float.MAX_VALUE
        for ((i, k) in keyframes.withIndex()) {
            val pose = k.pose.toFloatArray()
            val cost = Mat4.translation(pose).distanceTo(Mat4.translation(f.pose)) + PoseTrack.angleBetween(pose, f.pose) / 30f
            if (cost < bestCost) { bestCost = cost; best = i }
        }
        if (best < 0) return f
        val k = keyframes[best]
        val photo = photos[best]
        val s = photo.width.toFloat() / k.depthWidth
        val where = DepthColour.imagePixels(f, k.pose.toFloatArray(), k.fx * s, k.fy * s, k.cx * s, k.cy * s, photo.width, photo.height)
        val rgb = IntArray(f.width * f.height) { i ->
            val p = where[i]
            if (p < 0) 0x808080 else photo.getRGB(p % photo.width, p / photo.width) and 0xFFFFFF
        }
        return DepthFrame(f.width, f.height, f.depthMm, f.fx, f.fy, f.cx, f.cy, f.pose, rgb, f.confidence)
    }

    /** The photo's colour under each depth pixel. */
    private fun colours(k: Keyframe, photo: BufferedImage): IntArray {
        // imageToDepth maps photo to depth; turn it round to go from depth to photo.
        val m = k.imageToDepth ?: listOf(1f, 0f, 0f, 0f, 1f, 0f)
        val det = m[0] * m[4] - m[1] * m[3]
        val out = IntArray(k.depthWidth * k.depthHeight)
        for (v in 0 until k.depthHeight) for (u in 0 until k.depthWidth) {
            val du = (u + 0.5f) / k.depthWidth - m[2]
            val dv = (v + 0.5f) / k.depthHeight - m[5]
            val x = (m[4] * du - m[1] * dv) / det
            val y = (-m[3] * du + m[0] * dv) / det
            val px = (x * photo.width).toInt().coerceIn(0, photo.width - 1)
            val py = (y * photo.height).toInt().coerceIn(0, photo.height - 1)
            out[v * k.depthWidth + u] = photo.getRGB(px, py) and 0xFFFFFF
        }
        return out
    }

    /**
     * Fuses the scan's depth images the way the phone does. With only the photos' depth to go on there are
     * far fewer images than the phone had, so less evidence ([minWeight]) has to be enough.
     */
    fun fuse(
        loaded: Loaded, maxDepth: Float, minWeight: Float = if (loaded.recorded.isEmpty()) 0.5f else 2f,
        carve: Boolean = true, minPiece: Int = 150, voxel: Float = loaded.scene.voxelSize,
        truncation: Float = voxel * 4f, minConfidence: Int = 80,
    ): Mesh {
        val volume = TsdfVolume(voxel, truncation, maxBlocks = 200_000)
        for (f in loaded.recorded.ifEmpty { loaded.frames }) {
            volume.integrate(f, maxDepth = maxDepth, minConfidence = minConfidence, carve = carve)
        }
        return volume.extractMesh(minWeight).removeSmallComponents(minPiece).limitTriangles(600_000, voxel * 1.5f)
    }

    /** Pictures of [mesh]: a floor plan, and the model next to every [every]-th photo, seen from where it was taken. */
    fun pictures(loaded: Loaded, mesh: Mesh, folder: File, out: File, every: Int = 6) {
        out.mkdirs()
        val path = loaded.recorded.ifEmpty { loaded.frames }.map { Mat4.translation(it.pose) }
        val eyeLevel = path.map { it.y }.sorted()[path.size / 2]
        ImageIO.write(MeshPicture.topView(mesh, eyeLevel + 0.4f, 900, path), "png", File(out, "plan.png"))
        for ((i, k) in loaded.keyframes.withIndex()) {
            if (i % every != every / 2) continue
            val w = 480
            val h = w * k.depthHeight / k.depthWidth
            val s = w.toFloat() / k.depthWidth
            val render = MeshPicture.fromCamera(mesh, loaded.frames[i].pose, k.fx * s, k.fy * s, k.cx * s, k.cy * s, w, h)
            val photo = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = photo.createGraphics()
            g.drawImage(ImageIO.read(File(folder, k.file)), 0, 0, w, h, null)
            g.dispose()
            ImageIO.write(MeshPicture.sideBySide(photo, render), "png", File(out, "${k.id}.png"))
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) {
            println("usage: rebuildScan <scan folder> <output folder>")
            return
        }
        val folder = File(args[0])
        val out = File(args[1]).also { it.mkdirs() }
        val loaded = load(folder)
        val mode = loaded.scene.mode
        val maxDepth = when (mode) { "outdoor" -> 8f; "mixed" -> 5.5f; else -> 4f }
        val start = System.currentTimeMillis()
        val option = args.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') }
        val voxel = option["voxel"]?.toFloat() ?: loaded.scene.voxelSize
        val mesh = fuse(
            loaded,
            maxDepth = option["maxDepth"]?.toFloat() ?: maxDepth,
            minWeight = option["minWeight"]?.toFloat() ?: if (loaded.recorded.isEmpty()) 0.5f else 2f,
            carve = option["carve"] != "off",
            minPiece = option["minPiece"]?.toInt() ?: 150,
            voxel = voxel,
            truncation = option["truncation"]?.toFloat() ?: (voxel * 4f),
            minConfidence = option["minConfidence"]?.toInt() ?: 80,
        )
        val seconds = (System.currentTimeMillis() - start) / 1000f
        val scene = loaded.scene.copy(mesh = MeshInfo("model.glb", mesh.vertexCount, mesh.triangleCount), bounds = mesh.bounds())
        Glb.write(File(out, "model.glb"), mesh, scene)
        pictures(loaded, mesh, folder, out)
        val b = mesh.bounds()
        val source = if (loaded.recorded.isEmpty()) "${loaded.frames.size} photos" else "${loaded.recorded.size} recorded depth images"
        println("Rebuilt from $source in %.1f s: ${mesh.vertexCount} vertices, ${mesh.triangleCount} triangles, %.1f m² of surface".format(seconds, mesh.surfaceArea()))
        if (b != null) println("Size: %.2f x %.2f x %.2f m".format(b.size[0], b.size[1], b.size[2]))
        println("Wrote ${out.absolutePath}")
    }
}
