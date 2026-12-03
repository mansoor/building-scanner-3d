package com.buildingscanner.core.recon

import kotlin.math.acos
import kotlin.math.sqrt

/** How fast the camera is moving. */
class Motion(
    /** Degrees per second the camera is turning. */
    val turnRate: Float,
    /** Metres per second the camera is travelling. */
    val speed: Float,
)

/**
 * Where the camera was over the last second or two.
 *
 * A phone works out depth a little after it takes the picture, so a depth image can belong to a
 * camera frame from a moment ago. Placing it with the newest camera position instead would smear
 * the model whenever the phone moves; [poseAt] gives the position the camera had at the depth
 * image's own time. [motion] tells when the phone moves too fast for sharp pictures.
 *
 * Poses are camera-to-world transforms (column-major 4x4), times are in nanoseconds. Not thread safe.
 */
class PoseTrack(private val capacity: Int = 64) {
    private val times = LongArray(capacity)
    private val poses = Array(capacity) { FloatArray(16) }
    private var next = 0
    var size = 0
        private set

    /** Adds the pose of a new camera frame. Times must increase; anything else starts the track afresh. */
    fun add(timeNs: Long, pose: FloatArray) {
        if (size > 0 && timeNs <= times[index(size - 1)]) clear()
        times[next] = timeNs
        System.arraycopy(pose, 0, poses[next], 0, 16)
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    /** Forgets everything, for when tracking was lost and positions no longer connect. */
    fun clear() {
        size = 0
        next = 0
    }

    /** The i-th oldest entry's slot. */
    private fun index(i: Int) = (next - size + i + capacity * 2) % capacity

    val newestTimeNs: Long get() = if (size == 0) 0L else times[index(size - 1)]
    val oldestTimeNs: Long get() = if (size == 0) 0L else times[index(0)]

    /**
     * The camera pose at [timeNs], or null when that moment is not covered by the track.
     * Between two frames the pose is blended.
     */
    fun poseAt(timeNs: Long): FloatArray? {
        if (size == 0 || timeNs < oldestTimeNs || timeNs > newestTimeNs) return null
        // The moment asked for is almost always one of the newest, so search from that end.
        var i = size - 1
        while (i > 0 && times[index(i)] > timeNs) i--
        val a = index(i)
        if (times[a] == timeNs || i == size - 1) return poses[a].copyOf()
        val b = index(i + 1)
        val t = (timeNs - times[a]).toFloat() / (times[b] - times[a]).toFloat()
        return blend(poses[a], poses[b], t)
    }

    /** How fast the camera moved over the last [windowNs] before the newest frame. */
    fun motion(windowNs: Long = 200_000_000L): Motion {
        if (size < 2) return Motion(0f, 0f)
        val last = index(size - 1)
        var i = size - 2
        while (i > 0 && times[last] - times[index(i)] < windowNs) i--
        val first = index(i)
        val seconds = (times[last] - times[first]) / 1e9f
        if (seconds <= 0f) return Motion(0f, 0f)
        val a = poses[first]; val b = poses[last]
        val dx = b[12] - a[12]; val dy = b[13] - a[13]; val dz = b[14] - a[14]
        return Motion(angleBetween(a, b) / seconds, sqrt(dx * dx + dy * dy + dz * dz) / seconds)
    }

    companion object {
        /** The angle in degrees of the turn that takes pose [a]'s orientation to pose [b]'s. */
        fun angleBetween(a: FloatArray, b: FloatArray): Float {
            // The trace of the relative rotation is the sum of the dot products of matching axes.
            var trace = 0f
            for (i in 0 until 11) if (i % 4 != 3) trace += a[i] * b[i]
            return Math.toDegrees(acos(((trace - 1f) / 2f).coerceIn(-1f, 1f)).toDouble()).toFloat()
        }

        /** A pose part of the way ([t] from 0 to 1) from [a] to [b]. */
        fun blend(a: FloatArray, b: FloatArray, t: Float): FloatArray {
            val qa = quaternion(a)
            val qb = quaternion(b)
            // The same rotation has two quaternions; use the pair on the same side.
            val sign = if (qa[0] * qb[0] + qa[1] * qb[1] + qa[2] * qb[2] + qa[3] * qb[3] < 0f) -1f else 1f
            val q = FloatArray(4) { qa[it] * (1f - t) + qb[it] * sign * t }
            val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
            val x = q[0] / n; val y = q[1] / n; val z = q[2] / n; val w = q[3] / n
            return floatArrayOf(
                1f - 2f * (y * y + z * z), 2f * (x * y + z * w), 2f * (x * z - y * w), 0f,
                2f * (x * y - z * w), 1f - 2f * (x * x + z * z), 2f * (y * z + x * w), 0f,
                2f * (x * z + y * w), 2f * (y * z - x * w), 1f - 2f * (x * x + y * y), 0f,
                a[12] + (b[12] - a[12]) * t, a[13] + (b[13] - a[13]) * t, a[14] + (b[14] - a[14]) * t, 1f,
            )
        }

        /** The rotation of a column-major pose as a quaternion [x, y, z, w]. */
        private fun quaternion(m: FloatArray): FloatArray {
            val m00 = m[0]; val m10 = m[1]; val m20 = m[2]
            val m01 = m[4]; val m11 = m[5]; val m21 = m[6]
            val m02 = m[8]; val m12 = m[9]; val m22 = m[10]
            val trace = m00 + m11 + m22
            return when {
                trace > 0f -> {
                    val s = sqrt(trace + 1f) * 2f
                    floatArrayOf((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, s / 4f)
                }
                m00 > m11 && m00 > m22 -> {
                    val s = sqrt(1f + m00 - m11 - m22) * 2f
                    floatArrayOf(s / 4f, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
                }
                m11 > m22 -> {
                    val s = sqrt(1f + m11 - m00 - m22) * 2f
                    floatArrayOf((m01 + m10) / s, s / 4f, (m12 + m21) / s, (m02 - m20) / s)
                }
                else -> {
                    val s = sqrt(1f + m22 - m00 - m11) * 2f
                    floatArrayOf((m02 + m20) / s, (m12 + m21) / s, s / 4f, (m10 - m01) / s)
                }
            }
        }
    }
}
