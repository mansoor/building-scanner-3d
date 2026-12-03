package com.buildingscanner.core

import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.recon.DepthColour
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.recon.Mesh
import com.buildingscanner.core.recon.PoseTrack
import com.buildingscanner.core.recon.ScanRecording
import com.buildingscanner.core.recon.TsdfVolume
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The parts that decide which depth goes into the model and where: camera track, recording, colour, carving. */
class CaptureTest {
    private fun near(expected: Float, actual: Float, tolerance: Float, what: String) =
        assertTrue(abs(expected - actual) <= tolerance, "$what: expected about $expected but was $actual")

    /** A camera at [x] metres along X, turned [degrees] to the left about the vertical. */
    private fun pose(x: Float, degrees: Float): FloatArray {
        val a = Math.toRadians(degrees.toDouble())
        val forward = Vec3(-sin(a).toFloat(), 0f, -cos(a).toFloat())
        val position = Vec3(x, 1.2f, 0f)
        return Mat4.cameraPose(position, position + forward)
    }

    /** A depth image in which every pixel is [metres] away, seen by a camera at [pose]. */
    private fun flat(metres: Float, pose: FloatArray, confidence: Int? = null, colour: Int = 0x808080): DepthFrame {
        val w = 80; val h = 60
        return DepthFrame(
            w, h, ShortArray(w * h) { (metres * 1000).toInt().toShort() }, 60f, 60f, 40f, 30f, pose,
            IntArray(w * h) { colour }, confidence?.let { c -> ByteArray(w * h) { c.toByte() } },
        )
    }

    private fun Mesh.countWhere(test: (Float, Float, Float) -> Boolean): Int {
        var n = 0
        for (i in 0 until vertexCount) if (test(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2])) n++
        return n
    }

    // ------------------------------------------------------------------ camera track

    @Test
    fun `track gives the pose a depth image was taken at`() {
        val track = PoseTrack()
        // 30 pictures a second, walking at 0.3 m/s and turning at 20 degrees a second.
        for (i in 0..30) track.add(1_000_000_000L + i * 33_333_333L, pose(i * 0.01f, i * (20f / 30f)))

        val exact = assertNotNull(track.poseAt(1_000_000_000L + 12 * 33_333_333L))
        near(0.12f, exact[12], 1e-4f, "x at frame 12")

        // Half way between frames 12 and 13.
        val between = assertNotNull(track.poseAt(1_000_000_000L + 12 * 33_333_333L + 16_666_666L))
        near(0.125f, between[12], 1e-3f, "x between frames")
        near(12.5f * 20f / 30f, PoseTrack.angleBetween(pose(0f, 0f), between), 0.05f, "turn between frames")

        assertNull(track.poseAt(999_000_000L), "before the track starts")
        assertNull(track.poseAt(3_000_000_000L), "after the newest picture")
    }

    @Test
    fun `track measures how fast the camera moves`() {
        val track = PoseTrack()
        for (i in 0..30) track.add(i * 33_333_333L + 5, pose(i * 0.01f, i * (20f / 30f)))
        val m = track.motion()
        near(20f, m.turnRate, 1f, "degrees per second")
        near(0.3f, m.speed, 0.02f, "metres per second")
    }

    @Test
    fun `track keeps only the newest poses and restarts when time jumps back`() {
        val track = PoseTrack(capacity = 8)
        for (i in 0 until 20) track.add(1000L + i * 10, pose(i.toFloat(), 0f))
        assertEquals(8, track.size)
        assertNull(track.poseAt(1000L + 5 * 10), "dropped long ago")
        near(15f, assertNotNull(track.poseAt(1000L + 15 * 10))[12], 1e-4f, "still held")
        track.add(500L, pose(0f, 0f))
        assertEquals(1, track.size)
    }

    // ------------------------------------------------------------------ recording

    @Test
    fun `recording gives back what was put in`(@TempDir dir: File) {
        val file = File(dir, ScanRecording.FILE_NAME)
        val frames = listOf(flat(1.5f, pose(0f, 0f), 200), flat(2.5f, pose(0.3f, 15f)), flat(0.8f, pose(0.6f, 30f), 90))
        ScanRecording.Writer(file).use { w ->
            for ((i, f) in frames.withIndex()) assertTrue(w.add(f, 100L + i, 200L + i))
            assertEquals(3, w.frameCount)
        }
        // Flat images pack down to very little.
        assertTrue(file.length() < 3000, "recording was ${file.length()} bytes")

        val read = ArrayList<ScanRecording.Entry>()
        assertEquals(3, ScanRecording.read(file) { read.add(it) })
        for ((i, f) in frames.withIndex()) {
            val r = read[i]
            assertEquals(100L + i, r.depthTimeNs)
            assertEquals(200L + i, r.frameTimeNs)
            assertEquals(f.width, r.frame.width)
            assertEquals(f.fx, r.frame.fx)
            assertContentEquals(f.pose, r.frame.pose)
            assertContentEquals(f.depthMm, r.frame.depthMm)
            assertContentEquals(f.confidence, r.frame.confidence)
        }
    }

    @Test
    fun `recording cut short still gives its complete images`(@TempDir dir: File) {
        val file = File(dir, ScanRecording.FILE_NAME)
        ScanRecording.Writer(file).use { w ->
            for (i in 0 until 4) w.add(flat(1f + i, pose(i * 0.1f, 0f), 255), i.toLong(), i.toLong())
        }
        val whole = file.readBytes()
        file.writeBytes(whole.copyOf(whole.size - 20))
        var count = 0
        assertEquals(3, ScanRecording.read(file) { count++ })
        assertEquals(3, count)
    }

    @Test
    fun `recording stops growing at its size limit`(@TempDir dir: File) {
        ScanRecording.Writer(File(dir, ScanRecording.FILE_NAME), maxBytes = 300).use { w ->
            var added = 0
            for (i in 0 until 50) if (w.add(flat(1f, pose(0f, 0f), 255), 0, 0)) added++
            assertTrue(added in 1..49, "added $added")
            assertEquals(added, w.frameCount)
        }
    }

    // ------------------------------------------------------------------ colour

    @Test
    fun `colour is looked up where the point shows in the picture`() {
        val depth = flat(2f, pose(0f, 0f))
        // A picture eight times the size of the depth image, taken from the same place.
        val same = DepthColour.imagePixels(depth, pose(0f, 0f), 480f, 480f, 320f, 240f, 640, 480)
        val centre = same[30 * 80 + 40]
        assertEquals(240 * 640 + 320, centre)
        assertEquals(240 * 640 + 320 + 80, same[30 * 80 + 50], "ten depth pixels right is eighty picture pixels right")

        // The picture camera has since moved 0.2 m to the right: the same point now shows further left.
        val moved = DepthColour.imagePixels(depth, pose(0.2f, 0f), 480f, 480f, 320f, 240f, 640, 480)
        assertEquals(240 * 640 + 320 - 48, moved[30 * 80 + 40])
        // A point that was at the left edge is no longer in the picture.
        assertEquals(-1, moved[30 * 80])
    }

    // ------------------------------------------------------------------ fusion

    @Test
    fun `a surface that later views look through is removed`() {
        // One bad depth image puts a wall 1.2 m away; the real wall is 2.5 m away.
        fun build(carve: Boolean): Mesh {
            val volume = TsdfVolume(0.05f)
            volume.integrate(flat(1.2f, pose(0f, 0f)), carve = carve)
            for (i in 0 until 6) volume.integrate(flat(2.5f, pose(-0.1f + i * 0.04f, 0f)), carve = carve)
            // Specks along the very edge of the camera's view are cleared as on the phone.
            return volume.extractMesh(minWeight = 0.5f).removeSmallComponents(40)
        }
        val kept = build(carve = false)
        val carved = build(carve = true)
        // Judged where every later view looked through it; its outer rim was seen by only some of them.
        assertTrue(kept.countWhere { x, _, z -> z > -1.5f && abs(x) < 0.6f } > 100, "without carving the false wall stays")
        assertEquals(0, carved.countWhere { x, _, z -> z > -1.5f && abs(x) < 0.6f }, "false wall left after carving")
        assertTrue(carved.countWhere { _, _, z -> abs(z + 2.5f) < 0.06f } > 500, "the real wall is there")
    }

    @Test
    fun `uncertain depth is left out`() {
        val volume = TsdfVolume(0.05f)
        assertEquals(0, volume.integrate(flat(2f, pose(0f, 0f), confidence = 60), minConfidence = 100))
        assertEquals(0, volume.blockCount)
        assertTrue(volume.integrate(flat(2f, pose(0f, 0f), confidence = 180), minConfidence = 100) > 4000)
    }

    @Test
    fun `a close look outweighs a distant one`() {
        // From 3.2 m the wall was measured 10 cm too far; from 1 m it is measured right.
        val volume = TsdfVolume(0.05f, truncation = 0.2f)
        for (i in 0 until 4) volume.integrate(flat(3.3f, Mat4.cameraPose(Vec3(i * 0.02f, 1.2f, 0f), Vec3(i * 0.02f, 1.2f, -5f))))
        for (i in 0 until 4) volume.integrate(flat(1.0f, Mat4.cameraPose(Vec3(i * 0.02f, 1.2f, -2.2f), Vec3(i * 0.02f, 1.2f, -5f))))
        val mesh = volume.extractMesh(minWeight = 0.5f)
        // Where both saw the wall, it sits where the close look put it (z = -3.2), not at -3.3.
        var sum = 0f
        var n = 0
        for (i in 0 until mesh.vertexCount) {
            val x = mesh.positions[i * 3]; val y = mesh.positions[i * 3 + 1]
            if (abs(x) < 0.3f && abs(y - 1.2f) < 0.3f) { sum += mesh.positions[i * 3 + 2]; n++ }
        }
        assertTrue(n > 50, "wall vertices in the middle: $n")
        near(-3.2f, sum / n, 0.03f, "wall position")
    }
}
