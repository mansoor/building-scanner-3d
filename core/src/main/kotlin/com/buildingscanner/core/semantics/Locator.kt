package com.buildingscanner.core.semantics

import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.PlaneSurface
import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Something recognised in one photo.
 *
 * @param box left, top, right, bottom as fractions (0..1) of the photo as it was shown to the recogniser (upright)
 */
@Serializable
data class Detection(
    val category: String,
    val label: String,
    val box: List<Float>,
    val confidence: Float = 0.7f,
    val attributes: Map<String, String> = emptyMap(),
)

/** Where a detection is in the world. */
class Located(
    val center: Vec3,
    /** Width (horizontal), height (vertical), depth in metres. */
    val size: Vec3,
    /** Direction the object faces, set when it was matched to a wall. */
    val normal: Vec3?,
    /** Distance from the camera in metres. */
    val distance: Float,
)

/** Works out which way up a photo is, and converts positions between the upright and the stored photo. */
object ImageRotation {
    /**
     * Clockwise rotation in degrees (0, 90, 180 or 270) that turns the stored camera image upright,
     * found from where "up" in the world points in the image.
     */
    fun uprightRotation(pose: FloatArray): Int {
        val up = Mat4.inverseRotate(pose, Vec3.UP)
        val ix = up.x      // towards the right of the image
        val iy = -up.y     // towards the bottom of the image
        if (abs(ix) < 0.3f && abs(iy) < 0.3f) return 0 // looking straight up or down
        return if (abs(iy) >= abs(ix)) {
            if (iy < 0f) 0 else 180
        } else {
            if (ix > 0f) 270 else 90
        }
    }

    /** Converts a point of the upright (rotated) photo to the stored photo, both as 0..1 fractions. */
    fun toStored(u: Float, v: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        90 -> Pair(v, 1f - u)
        180 -> Pair(1f - u, 1f - v)
        270 -> Pair(1f - v, u)
        else -> Pair(u, v)
    }

    /** Converts a box of the upright photo to the stored photo. */
    fun boxToStored(box: List<Float>, rotation: Int): List<Float> {
        val (ax, ay) = toStored(box[0], box[1], rotation)
        val (bx, by) = toStored(box[2], box[3], rotation)
        return listOf(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by))
    }
}

/** Places a detection from a photo into the 3D scan using the photo's depth image and camera pose. */
object Locator {
    private val WALL_MOUNTED = setOf(Category.DOOR, Category.WINDOW, Category.OUTLET, Category.SWITCH)
    private const val MAX_DEPTH_MM = 25_000

    /**
     * @param depthMm the keyframe's depth image (unsigned 16 bit millimetres, row-major)
     * @param storedBox the detection's box as fractions of the stored (unrotated) photo
     * @param planes the scan's flat surfaces; doors, windows, plugs and switches are snapped onto walls
     */
    fun locate(
        keyframe: Keyframe,
        depthMm: ShortArray,
        storedBox: List<Float>,
        category: String,
        planes: List<PlaneSurface>,
    ): Located? {
        val dw = keyframe.depthWidth
        val dh = keyframe.depthHeight
        if (depthMm.size < dw * dh) return null
        // The photo and the depth image need not cover exactly the same view; work in depth-image fractions.
        val (ax, ay) = keyframe.photoToDepth(storedBox[0], storedBox[1])
        val (bx, by) = keyframe.photoToDepth(storedBox[2], storedBox[3])
        val x1 = minOf(ax, bx).coerceIn(0f, 1f); val y1 = minOf(ay, by).coerceIn(0f, 1f)
        val x2 = maxOf(ax, bx).coerceIn(0f, 1f); val y2 = maxOf(ay, by).coerceIn(0f, 1f)
        if (x2 - x1 < 0.005f || y2 - y1 < 0.005f) return null
        val pose = keyframe.pose.toFloatArray()
        val origin = Mat4.translation(pose)

        // Depth in the middle of the box; fall back to the whole box when the middle has no data.
        var depths = collectDepths(depthMm, dw, dh, x1, y1, x2, y2, shrink = 0.2f)
        if (depths.size < 4) depths = collectDepths(depthMm, dw, dh, x1, y1, x2, y2, shrink = 0f)
        depths.sort()
        val z: Float? = if (depths.isEmpty()) null else depths[(depths.size * 0.4f).toInt()] * 0.001f

        val uc = (x1 + x2) / 2f * dw
        val vc = (y1 + y2) / 2f * dh
        // Viewing ray through the middle of the box, in camera space scaled so that its depth is 1.
        val rayCam = Vec3((uc - keyframe.cx) / keyframe.fx, -(vc - keyframe.cy) / keyframe.fy, -1f)
        val rayLen = rayCam.length()
        val dir = Mat4.rotate(pose, rayCam).normalized()

        var center: Vec3? = z?.let { origin + dir * (it * rayLen) }
        var distance = z?.let { it * rayLen }
        var normal: Vec3? = null
        var onWallSize: Vec3? = null

        if (category in WALL_MOUNTED) {
            val hit = hitWall(origin, dir, distance, planes)
            if (hit != null) {
                center = hit.first
                distance = (hit.first - origin).length()
                normal = hit.second
                onWallSize = sizeOnWall(keyframe, pose, origin, hit.first, hit.second, x1, y1, x2, y2)
            }
        }
        if (center == null || distance == null) return null
        if (onWallSize != null && normal != null) return Located(center, onWallSize, normal, distance)

        val zForSize = distance / rayLen
        val a = (x2 - x1) * dw / keyframe.fx * zForSize // along the image's x axis
        val b = (y2 - y1) * dh / keyframe.fy * zForSize // along the image's y axis
        val sideways = keyframe.rotation == 90 || keyframe.rotation == 270
        val width = if (sideways) b else a
        val height = if (sideways) a else b
        val depth = if (normal != null || depths.size < 4) {
            0.05f
        } else {
            val spread = (depths[(depths.size * 0.9f).toInt().coerceAtMost(depths.size - 1)] -
                depths[(depths.size * 0.1f).toInt()]) * 0.001f
            spread.coerceIn(0.05f, maxOf(width, height))
        }
        // The depth camera sees the front of a free-standing thing; its middle lies a little further along the ray.
        val middle = if (normal == null) center + dir * minOf(depth / 2f, 0.4f) else center
        return Located(middle, Vec3(width, height, depth), normal, distance)
    }

    /**
     * Size of a flat thing on a wall: where the middles of the box's four edges land on the wall.
     * Unlike scaling the box by the distance, this stays right when the wall is seen at an angle.
     */
    private fun sizeOnWall(
        keyframe: Keyframe, pose: FloatArray, origin: Vec3, onWall: Vec3, normal: Vec3,
        x1: Float, y1: Float, x2: Float, y2: Float,
    ): Vec3? {
        val along = Vec3.UP.cross(normal).normalized()
        val mx = (x1 + x2) / 2f
        val my = (y1 + y2) / 2f
        var minS = Float.MAX_VALUE; var maxS = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for ((fx, fy) in listOf(Pair(x1, my), Pair(x2, my), Pair(mx, y1), Pair(mx, y2))) {
            val ray = Mat4.rotate(pose, Vec3(
                (fx * keyframe.depthWidth - keyframe.cx) / keyframe.fx,
                -(fy * keyframe.depthHeight - keyframe.cy) / keyframe.fy,
                -1f,
            ))
            val denom = ray.dot(normal)
            if (abs(denom) < 1e-4f) return null
            val t = (onWall - origin).dot(normal) / denom
            if (t <= 0f) return null
            val p = origin + ray * t
            val s = p.dot(along)
            minS = minOf(minS, s); maxS = maxOf(maxS, s)
            minY = minOf(minY, p.y); maxY = maxOf(maxY, p.y)
        }
        return Vec3(maxS - minS, maxY - minY, 0.05f)
    }

    private fun collectDepths(
        depthMm: ShortArray, dw: Int, dh: Int,
        x1: Float, y1: Float, x2: Float, y2: Float, shrink: Float,
    ): IntArray {
        val mx = (x2 - x1) * shrink
        val my = (y2 - y1) * shrink
        val u1 = ((x1 + mx) * dw).toInt().coerceIn(0, dw - 1)
        val u2 = ((x2 - mx) * dw).toInt().coerceIn(u1, dw - 1)
        val v1 = ((y1 + my) * dh).toInt().coerceIn(0, dh - 1)
        val v2 = ((y2 - my) * dh).toInt().coerceIn(v1, dh - 1)
        val out = IntArray((u2 - u1 + 1) * (v2 - v1 + 1))
        var n = 0
        for (v in v1..v2) for (u in u1..u2) {
            val d = depthMm[v * dw + u].toInt() and 0xFFFF
            if (d in 1..MAX_DEPTH_MM) out[n++] = d
        }
        return out.copyOf(n)
    }

    /**
     * Finds the wall the viewing ray lands on. With a measured distance the wall must agree with it
     * (glass and open doors make the depth look through the wall, so some slack is allowed).
     */
    private fun hitWall(origin: Vec3, dir: Vec3, measured: Float?, planes: List<PlaneSurface>): Pair<Vec3, Vec3>? {
        var best: Pair<Vec3, Vec3>? = null
        var bestT = Float.MAX_VALUE
        for (p in planes) {
            if (p.kind != PlaneKind.WALL) continue
            var n = Vec3.of(p.normal)
            val c = Vec3.of(p.center)
            val denom = dir.dot(n)
            if (abs(denom) < 0.2f) continue
            val t = (c - origin).dot(n) / denom
            if (t <= 0.1f || t >= bestT) continue
            if (measured != null && t > measured + maxOf(0.6f, measured * 0.3f)) continue
            if (measured != null && t < measured - maxOf(0.6f, measured * 0.3f)) continue
            val hit = origin + dir * t
            val along = Vec3.UP.cross(n).normalized()
            val s = (hit - c).dot(along)
            val y = hit.y - c.y
            if (abs(s) > p.width / 2f + 0.3f || abs(y) > p.height / 2f + 0.3f) continue
            if (denom > 0f) n = -n // face the camera
            best = Pair(hit, n)
            bestT = t
        }
        return best
    }
}
