package com.buildingscanner.core.math

import kotlin.math.sqrt

/** A point or direction in metres. The world is right-handed with +Y up (same as ARCore and glTF). */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(x * x + y * y + z * z)
    fun distanceTo(o: Vec3) = (this - o).length()

    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-9f) ZERO else this / l
    }

    fun toList(): List<Float> = listOf(x, y, z)

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)

        fun of(v: List<Float>) = Vec3(v[0], v[1], v[2])
    }
}

/**
 * Helpers for 4x4 rigid transforms stored column-major in a FloatArray(16),
 * the layout ARCore's `Pose.toMatrix` and OpenGL use:
 * columns 0..2 are the X, Y and Z axes, column 3 is the translation.
 */
object Mat4 {
    fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun transformPoint(m: FloatArray, p: Vec3) = Vec3(
        m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12],
        m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13],
        m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14],
    )

    /** Rotates a direction from local to world space. */
    fun rotate(m: FloatArray, v: Vec3) = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z,
        m[1] * v.x + m[5] * v.y + m[9] * v.z,
        m[2] * v.x + m[6] * v.y + m[10] * v.z,
    )

    /** Rotates a direction from world to local space (transpose of the rotation). */
    fun inverseRotate(m: FloatArray, v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[4] * v.x + m[5] * v.y + m[6] * v.z,
        m[8] * v.x + m[9] * v.y + m[10] * v.z,
    )

    fun translation(m: FloatArray) = Vec3(m[12], m[13], m[14])

    /**
     * Builds a camera pose in the ARCore convention: the camera sits at [position],
     * looks along its local -Z towards [target], with local +Y as close to [up] as possible.
     */
    fun cameraPose(position: Vec3, target: Vec3, up: Vec3 = Vec3.UP): FloatArray {
        val back = (position - target).normalized()
        var right = up.cross(back)
        right = if (right.length() < 1e-6f) Vec3(1f, 0f, 0f) else right.normalized()
        val camUp = back.cross(right)
        return floatArrayOf(
            right.x, right.y, right.z, 0f,
            camUp.x, camUp.y, camUp.z, 0f,
            back.x, back.y, back.z, 0f,
            position.x, position.y, position.z, 1f,
        )
    }
}
