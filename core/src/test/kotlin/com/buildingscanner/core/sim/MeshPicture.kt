package com.buildingscanner.core.sim

import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.recon.Mesh
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Draws a mesh to a picture without a graphics card, so a rebuilt scan can be looked at from a script. */
object MeshPicture {
    private const val BACKGROUND = 0x14181F

    /**
     * The model seen from the camera of one photo, for laying next to that photo.
     *
     * @param pose camera-to-world transform; the camera looks along local -Z with +Y up
     * @param fx,fy,cx,cy pinhole intrinsics for a picture of [width] x [height]
     */
    fun fromCamera(mesh: Mesh, pose: FloatArray, fx: Float, fy: Float, cx: Float, cy: Float, width: Int, height: Int): BufferedImage {
        val ox = pose[12]; val oy = pose[13]; val oz = pose[14]
        return draw(mesh, width, height) { x, y, z, out ->
            val dx = x - ox; val dy = y - oy; val dz = z - oz
            val xc = pose[0] * dx + pose[1] * dy + pose[2] * dz
            val yc = pose[4] * dx + pose[5] * dy + pose[6] * dz
            val zc = -(pose[8] * dx + pose[9] * dy + pose[10] * dz)
            if (zc < 0.1f) false else {
                out[0] = cx + fx * xc / zc
                out[1] = cy - fy * yc / zc
                out[2] = zc
                true
            }
        }
    }

    /**
     * The model seen from straight above with everything higher than [cutY] taken away, like a floor plan.
     * [path] is drawn on top as a line (where the camera went).
     */
    fun topView(mesh: Mesh, cutY: Float, size: Int, path: List<Vec3> = emptyList()): BufferedImage {
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until mesh.vertexCount) {
            val x = mesh.positions[i * 3]; val z = mesh.positions[i * 3 + 2]
            minX = min(minX, x); maxX = max(maxX, x); minZ = min(minZ, z); maxZ = max(maxZ, z)
        }
        for (p in path) { minX = min(minX, p.x); maxX = max(maxX, p.x); minZ = min(minZ, p.z); maxZ = max(maxZ, p.z) }
        if (minX > maxX) return BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val scale = (size - 20) / max(maxX - minX, maxZ - minZ).coerceAtLeast(0.5f)
        val img = draw(mesh, size, size) { x, y, z, out ->
            if (y > cutY) false else {
                out[0] = 10 + (x - minX) * scale
                out[1] = 10 + (z - minZ) * scale
                out[2] = 100f - y
                true
            }
        }
        val g = img.createGraphics()
        g.color = Color(255, 196, 0)
        for (i in 1 until path.size) {
            g.drawLine(
                (10 + (path[i - 1].x - minX) * scale).toInt(), (10 + (path[i - 1].z - minZ) * scale).toInt(),
                (10 + (path[i].x - minX) * scale).toInt(), (10 + (path[i].z - minZ) * scale).toInt(),
            )
        }
        // A one metre bar for scale.
        g.color = Color.WHITE
        g.fillRect(10, size - 8, scale.toInt(), 3)
        g.dispose()
        return img
    }

    /** Several pictures side by side. */
    fun sideBySide(vararg images: BufferedImage): BufferedImage {
        val h = images.maxOf { it.height }
        val out = BufferedImage(images.sumOf { it.width }, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        var x = 0
        for (i in images) { g.drawImage(i, x, 0, null); x += i.width }
        g.dispose()
        return out
    }

    private fun draw(mesh: Mesh, width: Int, height: Int, project: (Float, Float, Float, FloatArray) -> Boolean): BufferedImage {
        val depth = FloatArray(width * height) { Float.MAX_VALUE }
        val pixels = IntArray(width * height) { BACKGROUND }
        val a = FloatArray(3); val b = FloatArray(3); val c = FloatArray(3)
        val p = mesh.positions
        for (t in 0 until mesh.triangleCount) {
            val ia = mesh.indices[t * 3]; val ib = mesh.indices[t * 3 + 1]; val ic = mesh.indices[t * 3 + 2]
            if (!project(p[ia * 3], p[ia * 3 + 1], p[ia * 3 + 2], a)) continue
            if (!project(p[ib * 3], p[ib * 3 + 1], p[ib * 3 + 2], b)) continue
            if (!project(p[ic * 3], p[ic * 3 + 1], p[ic * 3 + 2], c)) continue
            val x0 = max(0, min(a[0], min(b[0], c[0])).toInt())
            val x1 = min(width - 1, max(a[0], max(b[0], c[0])).toInt() + 1)
            val y0 = max(0, min(a[1], min(b[1], c[1])).toInt())
            val y1 = min(height - 1, max(a[1], max(b[1], c[1])).toInt() + 1)
            if (x0 > x1 || y0 > y1) continue
            val area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
            if (abs(area) < 1e-6f) continue

            // Light from the viewer's side: surfaces seen head-on are brightest.
            val ux = p[ib * 3] - p[ia * 3]; val uy = p[ib * 3 + 1] - p[ia * 3 + 1]; val uz = p[ib * 3 + 2] - p[ia * 3 + 2]
            val vx = p[ic * 3] - p[ia * 3]; val vy = p[ic * 3 + 1] - p[ia * 3 + 1]; val vz = p[ic * 3 + 2] - p[ia * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-9f)
            val shade = 0.55f + 0.45f * abs(0.4f * nx + 0.8f * ny + 0.45f * nz) / nl

            for (y in y0..y1) for (x in x0..x1) {
                val px = x + 0.5f; val py = y + 0.5f
                val w0 = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / area
                val w1 = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / area
                val w2 = 1f - w0 - w1
                if (w0 < 0f || w1 < 0f || w2 < 0f) continue
                val z = w0 * a[2] + w1 * b[2] + w2 * c[2]
                val i = y * width + x
                if (z >= depth[i]) continue
                depth[i] = z
                fun channel(k: Int) = (((mesh.colors[ia * 3 + k].toInt() and 0xFF) * w0 + (mesh.colors[ib * 3 + k].toInt() and 0xFF) * w1 +
                    (mesh.colors[ic * 3 + k].toInt() and 0xFF) * w2) * shade).toInt().coerceIn(0, 255)
                pixels[i] = (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            }
        }
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, width, height, pixels, 0, width)
        return img
    }
}
