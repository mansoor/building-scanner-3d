package com.buildingscanner.core.sim

import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.semantics.PlaneFacing
import com.buildingscanner.core.semantics.RawPlane
import kotlin.math.cos
import kotlin.math.sin

/**
 * A made-up furnished room, used to test the pipeline without a phone.
 *
 * The room is 4 m wide (x), 2.6 m high (y) and 3 m deep (z), with one corner at the origin.
 * It contains a table. A window is painted on the z = 0 wall and a door on the x = 0 wall.
 * Depth images are produced by casting a ray per pixel, the same data a phone's depth camera gives.
 */
object SyntheticRoom {
    const val WIDTH = 4f
    const val HEIGHT = 2.6f
    const val DEPTH = 3f

    val TABLE_MIN = Vec3(1.5f, 0f, 1.0f)
    val TABLE_MAX = Vec3(2.7f, 0.75f, 1.8f)

    val WINDOW_CENTER = Vec3(1.8f, 1.5f, 0f)
    val DOOR_CENTER = Vec3(0f, 1.0f, 1.45f)

    const val IMAGE_WIDTH = 160
    const val IMAGE_HEIGHT = 120
    const val FOCAL = 130f

    /** Camera poses of a person standing near the middle and turning around, looking level, down and up. */
    fun cameraPoses(): List<FloatArray> {
        val poses = ArrayList<FloatArray>()
        val eye = Vec3(1.0f, 1.5f, 2.2f)
        for (pitch in listOf(0f, -0.6f, 0.6f, -1.1f, 1.1f)) {
            for (i in 0 until 20) {
                val yaw = (i / 20f) * 2f * Math.PI.toFloat()
                val dir = Vec3(cos(yaw) * cos(pitch), sin(pitch), sin(yaw) * cos(pitch))
                poses.add(Mat4.cameraPose(eye, eye + dir))
            }
        }
        // A second standpoint so the far side of the table is seen too.
        val eye2 = Vec3(3.3f, 1.5f, 0.7f)
        for (pitch in listOf(0f, -0.7f, 0.7f)) {
            for (i in 0 until 16) {
                val yaw = (i / 16f) * 2f * Math.PI.toFloat()
                val dir = Vec3(cos(yaw) * cos(pitch), sin(pitch), sin(yaw) * cos(pitch))
                poses.add(Mat4.cameraPose(eye2, eye2 + dir))
            }
        }
        return poses
    }

    fun render(pose: FloatArray): DepthFrame {
        val depth = ShortArray(IMAGE_WIDTH * IMAGE_HEIGHT)
        val rgb = IntArray(IMAGE_WIDTH * IMAGE_HEIGHT)
        val origin = Mat4.translation(pose)
        val cx = IMAGE_WIDTH / 2f
        val cy = IMAGE_HEIGHT / 2f
        for (v in 0 until IMAGE_HEIGHT) for (u in 0 until IMAGE_WIDTH) {
            // A direction whose camera-space depth is 1, so the ray parameter is the depth itself.
            val dir = Mat4.rotate(pose, Vec3((u - cx) / FOCAL, -(v - cy) / FOCAL, -1f))
            val (t, color) = cast(origin, dir)
            depth[v * IMAGE_WIDTH + u] = (t * 1000f).toInt().coerceIn(0, 65535).toShort()
            rgb[v * IMAGE_WIDTH + u] = color
        }
        return DepthFrame(IMAGE_WIDTH, IMAGE_HEIGHT, depth, FOCAL, FOCAL, cx, cy, pose, rgb)
    }

    private fun cast(o: Vec3, d: Vec3): Pair<Float, Int> {
        // Leaving the room: the nearest wall, floor or ceiling along the ray.
        var tRoom = Float.MAX_VALUE
        var axis = 0
        val os = floatArrayOf(o.x, o.y, o.z)
        val ds = floatArrayOf(d.x, d.y, d.z)
        val maxs = floatArrayOf(WIDTH, HEIGHT, DEPTH)
        for (a in 0 until 3) {
            if (ds[a] > 1e-6f) {
                val t = (maxs[a] - os[a]) / ds[a]
                if (t < tRoom) { tRoom = t; axis = a * 2 + 1 }
            } else if (ds[a] < -1e-6f) {
                val t = (0f - os[a]) / ds[a]
                if (t < tRoom) { tRoom = t; axis = a * 2 }
            }
        }
        // Entering the table.
        var tNear = 0f
        var tFar = Float.MAX_VALUE
        var hitsTable = true
        val tmin = floatArrayOf(TABLE_MIN.x, TABLE_MIN.y, TABLE_MIN.z)
        val tmax = floatArrayOf(TABLE_MAX.x, TABLE_MAX.y, TABLE_MAX.z)
        for (a in 0 until 3) {
            if (kotlin.math.abs(ds[a]) < 1e-6f) {
                if (os[a] < tmin[a] || os[a] > tmax[a]) { hitsTable = false; break }
            } else {
                var t1 = (tmin[a] - os[a]) / ds[a]
                var t2 = (tmax[a] - os[a]) / ds[a]
                if (t1 > t2) { val s = t1; t1 = t2; t2 = s }
                if (t1 > tNear) tNear = t1
                if (t2 < tFar) tFar = t2
                if (tNear > tFar) { hitsTable = false; break }
            }
        }
        if (hitsTable && tNear > 0f && tNear < tRoom) return Pair(tNear, 0x5A3C28)

        val p = o + d * tRoom
        val color = when (axis) {
            2 -> 0x966E46 // floor
            3 -> 0xF0F0F0 // ceiling
            0 -> if (p.z in 1.0f..1.9f && p.y < 2.0f) 0x78502F else 0xE1D7C3 // x = 0 wall with a door
            4 -> if (p.x in 1.2f..2.4f && p.y in 1.0f..2.0f) 0x96C8F0 else 0xD7CDB9 // z = 0 wall with a window
            1 -> 0xDCD2BE
            else -> 0xD2C8B4
        }
        return Pair(tRoom, color)
    }

    /** The room's flat surfaces as an AR tracker would report them. */
    fun rawPlanes(areaId: String? = null): List<RawPlane> = listOf(
        plane(PlaneFacing.UP, Vec3(2f, 0f, 1.5f), Vec3(0f, 1f, 0f), 2f, 1.5f, areaId),
        plane(PlaneFacing.DOWN, Vec3(2f, HEIGHT, 1.5f), Vec3(0f, -1f, 0f), 2f, 1.5f, areaId),
        plane(PlaneFacing.VERTICAL, Vec3(2f, 1.3f, 0f), Vec3(0f, 0f, 1f), 2f, 1.3f, areaId),
        plane(PlaneFacing.VERTICAL, Vec3(2f, 1.3f, DEPTH), Vec3(0f, 0f, -1f), 2f, 1.3f, areaId),
        plane(PlaneFacing.VERTICAL, Vec3(0f, 1.3f, 1.5f), Vec3(1f, 0f, 0f), 1.5f, 1.3f, areaId),
        plane(PlaneFacing.VERTICAL, Vec3(WIDTH, 1.3f, 1.5f), Vec3(-1f, 0f, 0f), 1.5f, 1.3f, areaId),
        plane(PlaneFacing.UP, Vec3(2.1f, 0.75f, 1.4f), Vec3(0f, 1f, 0f), 0.6f, 0.4f, areaId),
    )

    /**
     * Builds a plane whose local +Y is [normal]. For walls the local X axis is horizontal, so
     * [halfX] is half the length and [halfZ] half the height.
     */
    fun plane(facing: PlaneFacing, center: Vec3, normal: Vec3, halfX: Float, halfZ: Float, areaId: String? = null): RawPlane {
        val y = normal.normalized()
        val x = if (facing == PlaneFacing.VERTICAL) Vec3.UP.cross(y).normalized() else Vec3(1f, 0f, 0f)
        val z = x.cross(y)
        val pose = floatArrayOf(
            x.x, x.y, x.z, 0f,
            y.x, y.y, y.z, 0f,
            z.x, z.y, z.z, 0f,
            center.x, center.y, center.z, 1f,
        )
        return RawPlane(facing, pose, floatArrayOf(-halfX, -halfZ, halfX, -halfZ, halfX, halfZ, -halfX, halfZ), areaId)
    }
}
