package com.buildingscanner.core.recon

import com.buildingscanner.core.model.Bounds
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * An indexed triangle mesh with one colour per vertex.
 *
 * @param positions x, y, z per vertex, metres
 * @param colors r, g, b per vertex, 0..255
 * @param indices three vertex indices per triangle, counter-clockwise when seen from outside the surface
 */
class Mesh(val positions: FloatArray, val colors: ByteArray, val indices: IntArray) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3

    init {
        require(positions.size % 3 == 0 && colors.size == positions.size && indices.size % 3 == 0) {
            "inconsistent mesh arrays"
        }
    }

    fun bounds(): Bounds? {
        if (vertexCount == 0) return null
        val min = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        val max = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in positions.indices) {
            val a = i % 3
            val v = positions[i]
            if (v < min[a]) min[a] = v
            if (v > max[a]) max[a] = v
        }
        return Bounds(min.toList(), max.toList())
    }

    fun surfaceArea(): Float {
        var sum = 0.0
        for (t in 0 until triangleCount) {
            val a = indices[t * 3] * 3
            val b = indices[t * 3 + 1] * 3
            val c = indices[t * 3 + 2] * 3
            val ux = positions[b] - positions[a]
            val uy = positions[b + 1] - positions[a + 1]
            val uz = positions[b + 2] - positions[a + 2]
            val vx = positions[c] - positions[a]
            val vy = positions[c + 1] - positions[a + 1]
            val vz = positions[c + 2] - positions[a + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            sum += 0.5 * sqrt((nx * nx + ny * ny + nz * nz).toDouble())
        }
        return sum.toFloat()
    }

    /**
     * Drops small loose pieces (depth noise shows up as floating specks).
     * Keeps every connected piece that has at least [minTriangles] triangles.
     */
    fun removeSmallComponents(minTriangles: Int): Mesh {
        if (triangleCount == 0 || minTriangles <= 1) return this
        val parent = IntArray(vertexCount) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != r) {
                val next = parent[c]
                parent[c] = r
                c = next
            }
            return r
        }
        for (t in 0 until triangleCount) {
            val a = find(indices[t * 3])
            val b = find(indices[t * 3 + 1])
            val c = find(indices[t * 3 + 2])
            if (b != a) parent[b] = a
            if (c != a) parent[find(c)] = a
        }
        val trianglesPerRoot = IntArray(vertexCount)
        for (t in 0 until triangleCount) trianglesPerRoot[find(indices[t * 3])]++

        val keepTriangle = BooleanArray(triangleCount)
        var kept = 0
        for (t in 0 until triangleCount) {
            if (trianglesPerRoot[find(indices[t * 3])] >= minTriangles) {
                keepTriangle[t] = true
                kept++
            }
        }
        if (kept == triangleCount) return this
        return compact(keepTriangle, kept)
    }

    private fun compact(keepTriangle: BooleanArray, kept: Int): Mesh {
        val remap = IntArray(vertexCount) { -1 }
        val newIndices = IntArray(kept * 3)
        val pos = FloatList(kept * 3)
        val col = ByteList(kept * 3)
        var next = 0
        var o = 0
        for (t in 0 until triangleCount) {
            if (!keepTriangle[t]) continue
            for (k in 0 until 3) {
                val v = indices[t * 3 + k]
                if (remap[v] < 0) {
                    remap[v] = next++
                    pos.add(positions[v * 3]); pos.add(positions[v * 3 + 1]); pos.add(positions[v * 3 + 2])
                    col.add(colors[v * 3]); col.add(colors[v * 3 + 1]); col.add(colors[v * 3 + 2])
                }
                newIndices[o++] = remap[v]
            }
        }
        return Mesh(pos.toArray(), col.toArray(), newIndices)
    }

    /**
     * Reduces detail by merging all vertices that fall in the same cube of side [cellSize]
     * (vertex clustering). Fast and safe on noisy scans; flat areas keep their shape.
     */
    fun simplify(cellSize: Float): Mesh {
        if (triangleCount == 0) return this
        val inv = 1f / cellSize
        val cellOf = LongIntMap(vertexCount / 4 + 16)
        val remap = IntArray(vertexCount)
        val sumX = FloatList(); val sumY = FloatList(); val sumZ = FloatList()
        val sumR = IntList(); val sumG = IntList(); val sumB = IntList()
        val count = IntList()
        for (v in 0 until vertexCount) {
            val x = positions[v * 3]
            val y = positions[v * 3 + 1]
            val z = positions[v * 3 + 2]
            val key = packCell(floor(x * inv).toInt(), floor(y * inv).toInt(), floor(z * inv).toInt())
            var id = cellOf.get(key)
            if (id < 0) {
                id = count.size
                cellOf.put(key, id)
                sumX.add(0f); sumY.add(0f); sumZ.add(0f)
                sumR.add(0); sumG.add(0); sumB.add(0)
                count.add(0)
            }
            sumX.data[id] += x; sumY.data[id] += y; sumZ.data[id] += z
            sumR.data[id] += colors[v * 3].toInt() and 0xFF
            sumG.data[id] += colors[v * 3 + 1].toInt() and 0xFF
            sumB.data[id] += colors[v * 3 + 2].toInt() and 0xFF
            count.data[id]++
            remap[v] = id
        }
        val n = count.size
        val newPos = FloatArray(n * 3)
        val newCol = ByteArray(n * 3)
        for (i in 0 until n) {
            val c = count.data[i]
            newPos[i * 3] = sumX.data[i] / c
            newPos[i * 3 + 1] = sumY.data[i] / c
            newPos[i * 3 + 2] = sumZ.data[i] / c
            newCol[i * 3] = (sumR.data[i] / c).toByte()
            newCol[i * 3 + 1] = (sumG.data[i] / c).toByte()
            newCol[i * 3 + 2] = (sumB.data[i] / c).toByte()
        }
        val out = IntList(indices.size / 2 + 16)
        // The same triangle can appear several times after clustering; keep one copy.
        // Three indices fit in one Long while there are fewer than 2^21 vertices.
        val dedupe = n < (1 shl 21)
        val seen = LongIntMap(if (dedupe) indices.size / 6 + 16 else 16)
        for (t in 0 until triangleCount) {
            val a = remap[indices[t * 3]]
            val b = remap[indices[t * 3 + 1]]
            val c = remap[indices[t * 3 + 2]]
            if (a == b || b == c || a == c) continue
            if (dedupe) {
                val key = when (minOf(a, b, c)) {
                    a -> packCell(a, b, c)
                    b -> packCell(b, c, a)
                    else -> packCell(c, a, b)
                }
                if (seen.get(key) >= 0) continue
                seen.put(key, 1)
            }
            out.add(a); out.add(b); out.add(c)
        }
        return Mesh(newPos, newCol, out.toArray()).dropUnusedVertices()
    }

    /** Simplifies with growing cell sizes until the mesh has at most [maxTriangles] triangles. */
    fun limitTriangles(maxTriangles: Int, startCell: Float): Mesh {
        var mesh = this
        var cell = startCell
        var guard = 0
        while (mesh.triangleCount > maxTriangles && guard++ < 8) {
            mesh = this.simplify(cell)
            cell *= 1.4f
        }
        return mesh
    }

    private fun dropUnusedVertices(): Mesh {
        val used = BooleanArray(vertexCount)
        for (i in indices) used[i] = true
        if (used.all { it }) return this
        val keep = BooleanArray(triangleCount) { true }
        return compact(keep, triangleCount)
    }

    private fun packCell(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x1FFFFF) shl 42) or ((y.toLong() and 0x1FFFFF) shl 21) or (z.toLong() and 0x1FFFFF)

    companion object {
        val EMPTY = Mesh(FloatArray(0), ByteArray(0), IntArray(0))
    }
}
