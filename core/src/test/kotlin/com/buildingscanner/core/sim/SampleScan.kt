package com.buildingscanner.core.sim

import com.buildingscanner.core.export.Glb
import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.model.Area
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.MeshInfo
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.recon.Mesh
import com.buildingscanner.core.recon.TsdfVolume
import com.buildingscanner.core.semantics.Detection
import com.buildingscanner.core.semantics.ImageRotation
import com.buildingscanner.core.semantics.Locator
import com.buildingscanner.core.semantics.ObjectMerger
import com.buildingscanner.core.semantics.Observation
import com.buildingscanner.core.semantics.PlaneClassifier
import com.buildingscanner.core.semantics.SceneBuilder
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/**
 * Runs the whole pipeline on the made-up room and writes a scan folder exactly like the phone app does:
 * model.glb, scene.json and keyframes. Used by the tests and by `gradlew sampleScan`.
 */
object SampleScan {
    /** Things placed in the room, with their true position and size, standing in for what the AI would find. */
    private class Known(val category: String, val label: String, val center: Vec3, val half: Vec3, val attributes: Map<String, String> = emptyMap())

    private val KNOWN = listOf(
        Known(Category.WINDOW, "window", SyntheticRoom.WINDOW_CENTER, Vec3(0.6f, 0.5f, 0.01f), mapOf("state" to "closed")),
        Known(Category.DOOR, "door", SyntheticRoom.DOOR_CENTER, Vec3(0.01f, 1.0f, 0.45f), mapOf("material" to "wood", "color" to "brown")),
        Known(Category.FURNITURE, "table", (SyntheticRoom.TABLE_MIN + SyntheticRoom.TABLE_MAX) / 2f,
            (SyntheticRoom.TABLE_MAX - SyntheticRoom.TABLE_MIN) / 2f, mapOf("material" to "wood")),
        Known(Category.OUTLET, "double wall plug", Vec3(SyntheticRoom.WIDTH, 0.3f, 0.6f), Vec3(0.01f, 0.05f, 0.07f)),
        Known(Category.OUTLET, "wall plug", Vec3(1.0f, 0.3f, SyntheticRoom.DEPTH), Vec3(0.05f, 0.05f, 0.01f)),
        Known(Category.SWITCH, "light switch", Vec3(0f, 1.2f, 2.3f), Vec3(0.01f, 0.05f, 0.05f)),
        Known(Category.FIXTURE, "ceiling light", Vec3(2f, SyntheticRoom.HEIGHT - 0.05f, 1.5f), Vec3(0.2f, 0.05f, 0.2f), mapOf("state" to "on")),
    )

    class Result(val scene: ScanScene, val mesh: Mesh, val folder: File)

    fun build(folder: File, voxelSize: Float = 0.04f): Result {
        folder.mkdirs()
        File(folder, "keyframes").mkdirs()
        val area = Area("area_1", "Living room")
        val poses = SyntheticRoom.cameraPoses()

        val volume = TsdfVolume(voxelSize)
        val frames = poses.map { SyntheticRoom.render(it) }
        for (f in frames) volume.integrate(f, maxDepth = 6f)
        val mesh = volume.extractMesh().removeSmallComponents(30).limitTriangles(400_000, voxelSize * 1.5f)

        val classified = PlaneClassifier.classify(SyntheticRoom.rawPlanes(area.id), listOf(area))

        val keyframes = ArrayList<Keyframe>()
        val observations = ArrayList<Observation>()
        for ((n, i) in (frames.indices step 2).withIndex()) {
            val f = frames[i]
            val id = "kf_%04d".format(n + 1)
            writeJpeg(f, File(folder, "keyframes/$id.jpg"))
            writeDepth(f, File(folder, "keyframes/$id.depth"))
            val kf = Keyframe(
                id = id, file = "keyframes/$id.jpg", depthFile = "keyframes/$id.depth",
                width = f.width, height = f.height, depthWidth = f.width, depthHeight = f.height,
                fx = f.fx, fy = f.fy, cx = f.cx, cy = f.cy, pose = f.pose.toList(), areaId = area.id,
                rotation = ImageRotation.uprightRotation(f.pose), timestampMs = n * 500L,
            )
            keyframes.add(kf)
            for (k in KNOWN) {
                val box = project(f, k) ?: continue
                val located = Locator.locate(kf, f.depthMm, box, k.category, classified.planes) ?: continue
                if (located.center.distanceTo(k.center) > 0.75f) continue // hidden behind something else in this photo
                observations.add(Observation(Detection(k.category, k.label, box, 0.9f, k.attributes), located, id, area.id))
            }
        }
        val objects = ObjectMerger.combineWithGeometry(ObjectMerger.merge(observations, classified.storeys), classified.stairs)

        val scene = ScanScene(
            id = "sample", name = "Sample room", createdAt = "2026-01-01T12:00:00Z", mode = "indoor",
            voxelSize = voxelSize, device = "synthetic", appVersion = "sample",
            areas = listOf(area), storeys = classified.storeys, planes = classified.planes, objects = objects,
            keyframes = keyframes, mesh = MeshInfo("model.glb", mesh.vertexCount, mesh.triangleCount),
            bounds = mesh.bounds(), stats = SceneBuilder.stats(classified.planes, objects),
        )
        Glb.write(File(folder, "model.glb"), mesh, scene)
        File(folder, "scene.json").writeText(SceneJson.encodeToString(ScanScene.serializer(), scene))
        return Result(scene, mesh, folder)
    }

    /** The box an object covers in a photo, as fractions of the photo, or null when it is out of view. */
    private fun project(f: DepthFrame, k: Known): List<Float>? {
        val origin = Mat4.translation(f.pose)
        var minU = Float.MAX_VALUE; var minV = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) for (sz in listOf(-1f, 1f)) {
            val p = Mat4.inverseRotate(f.pose, k.center + Vec3(k.half.x * sx, k.half.y * sy, k.half.z * sz) - origin)
            if (p.z > -0.15f) return null
            val u = f.cx + f.fx * p.x / -p.z
            val v = f.cy - f.fy * p.y / -p.z
            minU = minOf(minU, u); maxU = maxOf(maxU, u); minV = minOf(minV, v); maxV = maxOf(maxV, v)
        }
        // Most of the object must be in the picture; the box is cut off at the picture's edge.
        val cu1 = minU.coerceIn(0f, f.width - 1f); val cu2 = maxU.coerceIn(0f, f.width - 1f)
        val cv1 = minV.coerceIn(0f, f.height - 1f); val cv2 = maxV.coerceIn(0f, f.height - 1f)
        val visible = (cu2 - cu1) * (cv2 - cv1) / ((maxU - minU) * (maxV - minV))
        if (visible.isNaN() || visible < 0.6f) return null
        return listOf(cu1 / f.width, cv1 / f.height, cu2 / f.width, cv2 / f.height)
    }

    private fun writeJpeg(f: DepthFrame, file: File) {
        val img = BufferedImage(f.width, f.height, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, f.width, f.height, f.rgb!!, 0, f.width)
        ImageIO.write(img, "jpg", file)
    }

    private fun writeDepth(f: DepthFrame, file: File) {
        val buf = ByteBuffer.allocate(f.depthMm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.asShortBuffer().put(f.depthMm)
        file.writeBytes(buf.array())
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val folder = File(args.firstOrNull() ?: "build/sample-scan")
        val r = build(folder)
        println("Wrote ${folder.absolutePath}: ${r.mesh.vertexCount} vertices, ${r.mesh.triangleCount} triangles, " +
            "${r.scene.planes.size} surfaces, ${r.scene.objects.size} objects")
    }
}
