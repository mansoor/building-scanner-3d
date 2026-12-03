package com.buildingscanner.core.sim

import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.recon.PoseTrack
import com.buildingscanner.core.recon.ScanRecording
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * Measures how good the depth in a saved scan is, to explain a model that came out badly:
 *
 *     ../gradlew checkScan --args="<scan folder> [folder for pictures]"
 *
 * Three questions, each answered without knowing the true shape of the building:
 *  - Do views taken a moment apart agree on how far away things are? Each point of one depth image is
 *    looked up in another; a point the other image sees through or in front of is a disagreement.
 *  - Does the depth respect the floor the phone found? Nothing can be seen below a floor, so depth
 *    that reaches beyond it along the same line of sight is wrong.
 *  - How fast was the phone moved, and how late did the depth arrive?
 */
object CheckScan {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            println("usage: checkScan <scan folder> [folder for pictures]")
            return
        }
        val folder = File(args[0])
        val loaded = RebuildScan.load(folder)
        val scene = loaded.scene
        println("${scene.name}: ${scene.device}, app ${scene.appVersion}, ${scene.mode}, ${loaded.keyframes.size} photos")
        println("surfaces found by the phone: " + scene.planes.joinToString { "${it.kind} at height %.2f, %.1f m²".format(it.center[1], it.area) }.ifEmpty { "none" })
        scene.capture?.let { println("capture: $it") }
        val floorY = scene.storeys.firstOrNull()?.floorY

        movement("photos", loaded.frames, loaded.keyframes.map { it.timestampMs * 1_000_000L })
        report("depth saved with the photos (smoothed)", loaded.frames, listOf(1, 2), floorY, 0)

        val recording = File(folder, ScanRecording.FILE_NAME)
        if (recording.exists()) {
            val entries = ArrayList<ScanRecording.Entry>()
            ScanRecording.read(recording) { entries.add(it) }
            val frames = entries.map { it.frame }
            println()
            println("recording: ${entries.size} depth images, ${recording.length() / 1024} KB")
            val lags = entries.filter { it.depthTimeNs != 0L }.map { (it.frameTimeNs - it.depthTimeNs) / 1_000_000 }.sorted()
            if (lags.isNotEmpty()) println("  depth arrived this long after its picture: median ${lags[lags.size / 2]} ms, longest ${lags.last()} ms")
            movement("recorded depth images", frames, entries.map { it.depthTimeNs })
            confidence(frames)
            // Images about one and two seconds apart: far enough for a different view, near enough to overlap.
            val perSecond = rate(entries.map { it.depthTimeNs }).coerceAtLeast(1)
            for (minConfidence in listOf(0, 100, 180)) {
                report("recorded depth, confidence $minConfidence and up", frames, listOf(perSecond, perSecond * 2), floorY, minConfidence)
            }
        }

        if (args.size > 1) {
            val out = File(args[1]).also { it.mkdirs() }
            for ((i, k) in loaded.keyframes.withIndex()) {
                if (i % 6 != 0) continue
                val f = loaded.frames[i]
                val w = 480
                val h = w * f.height / f.width
                val picture = BufferedImage(w * 2, h, BufferedImage.TYPE_INT_RGB)
                val g = picture.createGraphics()
                g.drawImage(ImageIO.read(File(folder, k.file)), 0, 0, w, h, null)
                g.dispose()
                for (y in 0 until h) for (x in 0 until w) {
                    val d = f.depthMm[(y * f.height / h) * f.width + x * f.width / w].toInt() and 0xFFFF
                    picture.setRGB(w + x, y, depthColour(d / 1000f))
                }
                ImageIO.write(picture, "png", File(out, "${k.id}.png"))
            }
            println()
            println("photo and depth pictures (red is near, blue is 5 m): ${out.absolutePath}")
        }
    }

    private fun rate(timesNs: List<Long>): Int {
        if (timesNs.size < 2 || timesNs.last() <= timesNs.first()) return 8
        return ((timesNs.size - 1) * 1e9 / (timesNs.last() - timesNs.first())).toInt()
    }

    private fun movement(what: String, frames: List<DepthFrame>, timesNs: List<Long>) {
        val turn = ArrayList<Float>()
        val speed = ArrayList<Float>()
        for (i in 1 until frames.size) {
            val seconds = (timesNs[i] - timesNs[i - 1]) / 1e9f
            if (seconds <= 0f || seconds > 5f) continue
            turn.add(PoseTrack.angleBetween(frames[i - 1].pose, frames[i].pose) / seconds)
            speed.add(Mat4.translation(frames[i - 1].pose).distanceTo(Mat4.translation(frames[i].pose)) / seconds)
        }
        if (turn.isEmpty()) return
        turn.sort(); speed.sort()
        println("movement between $what: turning %.0f°/s typically, %.0f°/s at the fastest tenth; walking %.2f m/s typically, %.2f m/s at the fastest tenth".format(
            turn[turn.size / 2], turn[turn.size * 9 / 10], speed[speed.size / 2], speed[speed.size * 9 / 10]))
    }

    private fun confidence(frames: List<DepthFrame>) {
        val bins = LongArray(8)
        var none = 0L
        var all = 0L
        for (f in frames) {
            val c = f.confidence ?: continue
            for (i in f.depthMm.indices) {
                all++
                if (f.depthMm[i].toInt() == 0) none++ else bins[(c[i].toInt() and 0xFF) / 32]++
            }
        }
        if (all == 0L) return
        println("  pixels with no depth at all: ${none * 100 / all}%")
        for (b in bins.indices) println("  confidence %3d-%3d: %2d%% %s".format(b * 32, b * 32 + 31, bins[b] * 100 / all, "#".repeat((bins[b] * 60 / all).toInt())))
    }

    private fun report(title: String, frames: List<DepthFrame>, gaps: List<Int>, floorY: Float?, minConfidence: Int) {
        println()
        println("-- $title")
        var seen = 0L; var within5 = 0L; var within10 = 0L; var inFront = 0L; var behind = 0L
        val edges = floatArrayOf(0.25f, 1f, 1.5f, 2f, 2.5f, 3f, 4f, 9f)
        val binSeen = LongArray(edges.size); val binOk = LongArray(edges.size)
        for (i in frames.indices) for (gap in gaps) for (j in listOf(i - gap, i + gap)) {
            if (j !in frames.indices) continue
            val b = frames[j]
            val origin = Mat4.translation(b.pose)
            points(frames[i], minConfidence) { p, z ->
                val pc = Mat4.inverseRotate(b.pose, p - origin)
                val zb = -pc.z
                if (zb > 0.25f) {
                    val u = (b.cx + b.fx * pc.x / zb).toInt()
                    val v = (b.cy - b.fy * pc.y / zb).toInt()
                    if (u >= 0 && v >= 0 && u < b.width && v < b.height) {
                        val k = v * b.width + u
                        val other = (b.depthMm[k].toInt() and 0xFFFF) / 1000f
                        val sure = b.confidence?.let { (it[k].toInt() and 0xFF) >= minConfidence } ?: true
                        if (other > 0.25f && sure) {
                            val r = zb / other
                            seen++
                            if (abs(r - 1f) < 0.05f) within5++
                            if (abs(r - 1f) < 0.10f) within10++
                            if (r < 0.8f) inFront++
                            if (r > 1.2f) behind++
                            val bin = edges.indexOfLast { z >= it }.coerceAtLeast(0)
                            binSeen[bin]++
                            if (abs(r - 1f) < 0.10f) binOk[bin]++
                        }
                    }
                }
            }
        }
        if (seen == 0L) {
            println("   no overlapping depth to compare")
            return
        }
        println("   views a moment apart agree within 5%%: %d%%, within 10%%: %d%%; plainly in front: %d%%, plainly behind: %d%% (of %,d points)".format(
            within5 * 100 / seen, within10 * 100 / seen, inFront * 100 / seen, behind * 100 / seen, seen))
        println("   agreement within 10% by distance: " + (0 until edges.size - 1).filter { binSeen[it] > 500 }.joinToString {
            "%.1f-%.1f m %d%%".format(edges[it], edges[it + 1], binOk[it] * 100 / binSeen[it])
        })

        if (floorY != null) {
            var floorPixels = 0L; var on = 0L; var beyond = 0L
            for (f in frames) {
                val origin = Mat4.translation(f.pose)
                rays(f, minConfidence) { dir, z ->
                    if (dir.y < -0.2f) {
                        val toFloor = (floorY - origin.y) / dir.y
                        if (toFloor > 0f && toFloor < 4f) {
                            floorPixels++
                            val r = z / toFloor
                            if (abs(r - 1f) <= 0.1f) on++
                            if (r > 1.1f) beyond++
                        }
                    }
                }
            }
            if (floorPixels > 0) {
                println("   looking down at the floor the phone found: %d%% of depth lands on it, %d%% goes through it (%,d points)".format(
                    on * 100 / floorPixels, beyond * 100 / floorPixels, floorPixels))
            }
        }
    }

    /** Every second usable depth pixel as a world point, with its depth. */
    private inline fun points(f: DepthFrame, minConfidence: Int, each: (Vec3, Float) -> Unit) {
        rays(f, minConfidence) { dir, z -> each(Mat4.translation(f.pose) + dir * z, z) }
    }

    /** Every second usable depth pixel as a world direction scaled to one metre of depth, with its depth. */
    private inline fun rays(f: DepthFrame, minConfidence: Int, each: (Vec3, Float) -> Unit) {
        val confidence = f.confidence
        for (v in 0 until f.height step 2) for (u in 0 until f.width step 2) {
            val i = v * f.width + u
            val z = (f.depthMm[i].toInt() and 0xFFFF) / 1000f
            if (z < 0.25f || z > 9f) continue
            if (confidence != null && (confidence[i].toInt() and 0xFF) < minConfidence) continue
            each(Mat4.rotate(f.pose, Vec3((u - f.cx) / f.fx, -(v - f.cy) / f.fy, -1f)), z)
        }
    }

    private fun depthColour(z: Float): Int {
        if (z <= 0f) return 0
        val t = (z / 5f).coerceIn(0f, 1f)
        val r = (255 * (1f - t)).toInt()
        val b = (255 * t).toInt()
        val g = (255 * (1f - abs(t - 0.5f) * 2f)).toInt()
        return (r shl 16) or (g shl 8) or b
    }
}
