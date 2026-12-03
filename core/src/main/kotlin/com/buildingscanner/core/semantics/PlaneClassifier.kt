package com.buildingscanner.core.semantics

import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.math.fmt
import com.buildingscanner.core.model.Area
import com.buildingscanner.core.model.AreaKind
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.PlaneSurface
import com.buildingscanner.core.model.SceneObject
import com.buildingscanner.core.model.Storey
import kotlin.math.abs
import kotlin.math.sqrt

/** How a flat surface faces, as reported by the tracker. */
enum class PlaneFacing { UP, DOWN, VERTICAL }

/**
 * A flat surface exactly as the AR tracker reported it.
 *
 * @param pose plane-to-world transform (column-major 4x4); the plane lies in its local XZ plane, local +Y is its normal
 * @param polygonXZ outline in the plane's local frame as x0, z0, x1, z1, ...
 * @param areaId the area the person was scanning when the plane first appeared
 */
class RawPlane(
    val facing: PlaneFacing,
    val pose: FloatArray,
    val polygonXZ: FloatArray,
    val areaId: String? = null,
)

class ClassifiedPlanes(
    val planes: List<PlaneSurface>,
    val storeys: List<Storey>,
    /** Staircases recognised from runs of small level surfaces. */
    val stairs: List<SceneObject>,
)

/**
 * Names the flat surfaces of a scan: which are floors, ceilings, walls, table-like surfaces or
 * stair steps, and which level ("storey") of the building each belongs to.
 */
object PlaneClassifier {
    private const val MIN_STOREY_AREA = 3f
    private const val MIN_STOREY_GAP = 1.8f
    private const val LEVEL_TOLERANCE = 0.3f
    private const val MIN_WALL_HEIGHT = 0.8f

    private class Measured(
        val raw: RawPlane,
        val polygon: List<Vec3>,
        val center: Vec3,
        val normal: Vec3,
        val area: Float,
        val width: Float,
        val height: Float,
    )

    fun classify(rawPlanes: List<RawPlane>, areas: List<Area>): ClassifiedPlanes {
        val outdoorAreas = areas.filter { it.kind == AreaKind.OUTDOOR }.map { it.id }.toSet()
        val measured = rawPlanes.mapNotNull { measure(it) }
        val up = measured.filter { it.raw.facing == PlaneFacing.UP }
        val down = measured.filter { it.raw.facing == PlaneFacing.DOWN }

        val levels = findLevels(up.filter { it.raw.areaId !in outdoorAreas }.ifEmpty { up })

        // Decide the kind of every plane.
        val kinds = HashMap<Measured, String>()
        val storeyOf = HashMap<Measured, Int>()
        for (p in measured) {
            when (p.raw.facing) {
                PlaneFacing.VERTICAL -> {
                    kinds[p] = if (p.height >= MIN_WALL_HEIGHT) PlaneKind.WALL else PlaneKind.SURFACE
                    storeyOf[p] = levelBelow(levels, p.center.y + 0.3f)
                }
                PlaneFacing.DOWN -> {
                    kinds[p] = PlaneKind.CEILING
                    storeyOf[p] = levelBelow(levels, p.center.y)
                }
                PlaneFacing.UP -> {
                    val level = levelBelow(levels, p.center.y + LEVEL_TOLERANCE)
                    storeyOf[p] = level
                    val above = if (level >= 0) p.center.y - levels[level] else Float.MAX_VALUE
                    val outdoors = p.raw.areaId in outdoorAreas
                    kinds[p] = when {
                        outdoors && (levels.isEmpty() || above < 0.6f) && p.area >= 1f -> PlaneKind.GROUND
                        abs(above) <= LEVEL_TOLERANCE && p.area >= 0.5f -> PlaneKind.FLOOR
                        levels.isEmpty() && p.area >= MIN_STOREY_AREA -> PlaneKind.FLOOR
                        else -> PlaneKind.SURFACE
                    }
                }
            }
        }

        // Staircases: a run of small level surfaces, each a step higher and a step further along.
        val stairRuns = findStairRuns(up.filter { kinds[it] == PlaneKind.SURFACE && it.area in 0.06f..2.5f })
        for (run in stairRuns) for (p in run) kinds[p] = PlaneKind.STAIR_STEP

        val ordered = measured.sortedWith(compareBy({ kindOrder(kinds[it]!!) }, { -it.area }))
        val counters = HashMap<String, Int>()
        val idOf = HashMap<Measured, String>()
        val planes = ordered.map { p ->
            val kind = kinds[p]!!
            val n = (counters[kind] ?: 0) + 1
            counters[kind] = n
            val id = "${kind}_$n"
            idOf[p] = id
            PlaneSurface(
                id = id,
                kind = kind,
                areaId = p.raw.areaId,
                storeyId = storeyOf[p]?.takeIf { it >= 0 }?.let { "storey_$it" },
                center = p.center.toList(),
                normal = p.normal.toList(),
                polygon = p.polygon.map { it.toList() },
                area = p.area,
                width = p.width,
                height = p.height,
            )
        }

        val storeys = levels.mapIndexed { i, floorY ->
            val top = levels.getOrNull(i + 1) ?: Float.MAX_VALUE
            val ceilings = down.filter { it.center.y > floorY + 1.7f && it.center.y < minOf(top, floorY + 6f) }
            val ceilingArea = ceilings.sumOf { it.area.toDouble() }.toFloat()
            val ceilingY = if (ceilingArea > 0f) {
                (ceilings.sumOf { (it.center.y * it.area).toDouble() } / ceilingArea).toFloat()
            } else null
            Storey(
                id = "storey_$i",
                index = i,
                floorY = floorY,
                ceilingY = ceilingY,
                ceilingHeight = ceilingY?.let { it - floorY },
                floorArea = measured.filter { kinds[it] == PlaneKind.FLOOR && storeyOf[it] == i }
                    .sumOf { it.area.toDouble() }.toFloat(),
            )
        }

        val stairs = stairRuns.mapIndexed { i, run ->
            val min = Vec3(run.minOf { it.center.x }, run.minOf { it.center.y }, run.minOf { it.center.z })
            val max = Vec3(run.maxOf { it.center.x }, run.maxOf { it.center.y }, run.maxOf { it.center.z })
            val rise = (max.y - min.y) / (run.size - 1)
            val stepWidth = run.map { maxOf(it.width, it.height) }.average().toFloat()
            SceneObject(
                id = "stairs_geo_${i + 1}",
                category = Category.STAIRS,
                label = "staircase",
                areaId = run.first().raw.areaId,
                storeyId = storeyOf[run.first()]?.takeIf { it >= 0 }?.let { "storey_$it" },
                center = ((min + max) / 2f).toList(),
                size = listOf(
                    maxOf(max.x - min.x, stepWidth), max.y - min.y + rise, maxOf(max.z - min.z, stepWidth),
                ),
                attributes = mapOf(
                    "steps_seen" to run.size.toString(),
                    "step_rise_m" to rise.fmt(2),
                    "total_rise_m" to (max.y - min.y + rise).fmt(2),
                ),
                observations = run.size,
                source = "geometry",
            )
        }
        return ClassifiedPlanes(planes, storeys, stairs)
    }

    private fun kindOrder(kind: String) = when (kind) {
        PlaneKind.FLOOR -> 0
        PlaneKind.GROUND -> 1
        PlaneKind.CEILING -> 2
        PlaneKind.WALL -> 3
        PlaneKind.STAIR_STEP -> 4
        else -> 5
    }

    private fun measure(raw: RawPlane): Measured? {
        val n = raw.polygonXZ.size / 2
        if (n < 3) return null
        val polygon = List(n) { i ->
            Mat4.transformPoint(raw.pose, Vec3(raw.polygonXZ[i * 2], 0f, raw.polygonXZ[i * 2 + 1]))
        }
        val normal = Mat4.rotate(raw.pose, Vec3.UP).normalized()
        val area = polygonArea(polygon)
        if (area < 0.02f) return null
        var center = Vec3.ZERO
        for (p in polygon) center += p
        center /= n.toFloat()

        val width: Float
        val height: Float
        if (raw.facing == PlaneFacing.VERTICAL) {
            val along = Vec3.UP.cross(normal).normalized()
            width = polygon.maxOf { it.dot(along) } - polygon.minOf { it.dot(along) }
            height = polygon.maxOf { it.y } - polygon.minOf { it.y }
        } else {
            // Longest and shortest horizontal extent, from the principal direction of the outline.
            val dir = principalDirectionXZ(polygon, center)
            val side = Vec3(-dir.z, 0f, dir.x)
            val a = polygon.maxOf { it.dot(dir) } - polygon.minOf { it.dot(dir) }
            val b = polygon.maxOf { it.dot(side) } - polygon.minOf { it.dot(side) }
            width = maxOf(a, b)
            height = minOf(a, b)
        }
        return Measured(raw, polygon, center, normal, area, width, height)
    }

    private fun principalDirectionXZ(points: List<Vec3>, center: Vec3): Vec3 {
        var sxx = 0f; var sxz = 0f; var szz = 0f
        for (p in points) {
            val dx = p.x - center.x
            val dz = p.z - center.z
            sxx += dx * dx; sxz += dx * dz; szz += dz * dz
        }
        // Largest eigenvector of the 2x2 covariance matrix.
        val trace = sxx + szz
        val det = sxx * szz - sxz * sxz
        val lambda = trace / 2f + sqrt(maxOf(0f, trace * trace / 4f - det))
        val v = if (abs(sxz) > 1e-6f) Vec3(lambda - szz, 0f, sxz) else if (sxx >= szz) Vec3(1f, 0f, 0f) else Vec3(0f, 0f, 1f)
        return v.normalized()
    }

    /** Area of a flat polygon in 3D (Newell's method). */
    fun polygonArea(polygon: List<Vec3>): Float {
        var nx = 0f; var ny = 0f; var nz = 0f
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            nx += (a.y - b.y) * (a.z + b.z)
            ny += (a.z - b.z) * (a.x + b.x)
            nz += (a.x - b.x) * (a.y + b.y)
        }
        return 0.5f * sqrt(nx * nx + ny * ny + nz * nz)
    }

    /**
     * Finds the floor heights of the building's levels: heights where a lot of upward-facing
     * surface gathers, at least a storey's height apart (so tables and beds do not count as floors).
     */
    private fun findLevels(up: List<Measured>): List<Float> {
        if (up.isEmpty()) return emptyList()
        class Cluster(var y: Float, var area: Float)
        val clusters = ArrayList<Cluster>()
        for (p in up.sortedBy { it.center.y }) {
            val last = clusters.lastOrNull()
            if (last != null && p.center.y - last.y <= LEVEL_TOLERANCE) {
                last.y = (last.y * last.area + p.center.y * p.area) / (last.area + p.area)
                last.area += p.area
            } else {
                clusters.add(Cluster(p.center.y, p.area))
            }
        }
        val levels = ArrayList<Float>()
        for (c in clusters) {
            if (c.area < MIN_STOREY_AREA) continue
            if (levels.isEmpty() || c.y - levels.last() >= MIN_STOREY_GAP) levels.add(c.y)
        }
        return levels
    }

    /** Index of the highest level at or below [y], or -1. */
    private fun levelBelow(levels: List<Float>, y: Float): Int {
        var best = -1
        for (i in levels.indices) if (levels[i] <= y) best = i
        return best
    }

    private fun findStairRuns(candidates: List<Measured>): List<List<Measured>> {
        val sorted = candidates.sortedBy { it.center.y }
        val used = HashSet<Measured>()
        val runs = ArrayList<List<Measured>>()
        for (start in sorted) {
            if (start in used) continue
            val run = arrayListOf(start)
            var current = start
            while (true) {
                val next = sorted.firstOrNull { c ->
                    c !in used && c !in run &&
                        (c.center.y - current.center.y) in 0.09f..0.26f &&
                        horizontalDistance(c.center, current.center) in 0.12f..0.9f
                } ?: break
                run.add(next)
                current = next
            }
            if (run.size >= 3) {
                used.addAll(run)
                runs.add(run)
            }
        }
        return runs
    }

    private fun horizontalDistance(a: Vec3, b: Vec3): Float {
        val dx = a.x - b.x
        val dz = a.z - b.z
        return sqrt(dx * dx + dz * dz)
    }
}
