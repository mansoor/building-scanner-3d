package com.buildingscanner.core.recon

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * One depth image with everything needed to place its pixels in the world.
 *
 * @param depthMm row-major unsigned 16 bit depth in millimetres along the camera's viewing axis; 0 means no data
 * @param fx,fy,cx,cy pinhole intrinsics at this depth image's resolution
 * @param pose camera-to-world transform (column-major 4x4); the camera looks along local -Z with +Y up
 * @param rgb optional colour per depth pixel as 0xRRGGBB
 * @param confidence optional confidence per depth pixel, 0..255
 */
class DepthFrame(
    val width: Int,
    val height: Int,
    val depthMm: ShortArray,
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float,
    val pose: FloatArray,
    val rgb: IntArray? = null,
    val confidence: ByteArray? = null,
)

/**
 * Fuses many depth images into one surface (a truncated signed distance field, "TSDF").
 *
 * Space is cut into cubes ("voxels") of [voxelSize] metres. Each voxel near a surface stores how far
 * it is in front of (+) or behind (-) that surface, averaged over every depth image that saw it, plus
 * an averaged colour. Averaging is what turns noisy phone depth into a smooth, stable model.
 * Voxels are kept in 8x8x8 blocks that are only created near surfaces, so empty air costs nothing.
 *
 * Not thread safe: call [integrate] from one thread, and [extractMesh] when integration is idle.
 */
class TsdfVolume(
    val voxelSize: Float,
    val truncation: Float = voxelSize * 3f,
    /** Upper limit on memory: each block takes about 3 KB. */
    val maxBlocks: Int = 40_000,
) {
    internal class Block(val bx: Int, val by: Int, val bz: Int) {
        val tsdf = ShortArray(BLOCK_VOXELS) { Short.MAX_VALUE }
        val weight = ByteArray(BLOCK_VOXELS)
        val r = ByteArray(BLOCK_VOXELS)
        val g = ByteArray(BLOCK_VOXELS)
        val b = ByteArray(BLOCK_VOXELS)
    }

    private val blocks = HashMap<Long, Block>(4096)

    val blockCount: Int get() = blocks.size

    /** True once [maxBlocks] is reached; new areas are then no longer added. */
    var isFull: Boolean = false
        private set

    private fun key(bx: Int, by: Int, bz: Int): Long =
        ((bx.toLong() and 0x1FFFFF) shl 42) or ((by.toLong() and 0x1FFFFF) shl 21) or (bz.toLong() and 0x1FFFFF)

    /**
     * Adds one depth image.
     *
     * @param minDepth,maxDepth pixels outside this range (metres) are ignored
     * @param stride use every n-th pixel in both directions
     * @param minConfidence pixels with lower confidence are ignored (when the frame has confidence)
     * @return the number of depth pixels that were used
     */
    fun integrate(
        frame: DepthFrame,
        minDepth: Float = 0.25f,
        maxDepth: Float = 5f,
        stride: Int = 1,
        minConfidence: Int = 0,
    ): Int {
        val w = frame.width
        val h = frame.height
        val depth = frame.depthMm
        val m = frame.pose
        val ox = m[12]; val oy = m[13]; val oz = m[14]
        val inv = 1f / voxelSize
        val trunc = truncation
        val rgb = frame.rgb
        val conf = frame.confidence
        var used = 0

        var cachedKey = Long.MIN_VALUE
        var cachedBlock: Block? = null

        var v = 0
        while (v < h) {
            var u = 0
            while (u < w) {
                val idx = v * w + u
                val dmm = depth[idx].toInt() and 0xFFFF
                if (dmm == 0) { u += stride; continue }
                val z = dmm * 0.001f
                if (z < minDepth || z > maxDepth) { u += stride; continue }
                if (conf != null && (conf[idx].toInt() and 0xFF) < minConfidence) { u += stride; continue }
                // Depth jumps at object outlines produce points hanging in mid air; skip them.
                if (isDepthEdge(depth, w, h, u, v, dmm)) { u += stride; continue }

                // Pixel to camera space (camera looks along -Z, +Y up), then to the world.
                val xc = (u - frame.cx) / frame.fx * z
                val yc = -(v - frame.cy) / frame.fy * z
                val zc = -z
                val px = m[0] * xc + m[4] * yc + m[8] * zc + ox
                val py = m[1] * xc + m[5] * yc + m[9] * zc + oy
                val pz = m[2] * xc + m[6] * yc + m[10] * zc + oz

                var dx = px - ox; var dy = py - oy; var dz = pz - oz
                val len = sqrt(dx * dx + dy * dy + dz * dz)
                if (len < 1e-4f) { u += stride; continue }
                dx /= len; dy /= len; dz /= len

                var cr = 128; var cg = 128; var cb = 128
                if (rgb != null) {
                    val c = rgb[idx]
                    cr = (c shr 16) and 0xFF; cg = (c shr 8) and 0xFF; cb = c and 0xFF
                }

                // Walk along the viewing ray through the band around the measured surface.
                var t = len - trunc
                if (t < 0.05f) t = 0.05f
                val tEnd = len + trunc
                while (t <= tEnd) {
                    val gx = floor((ox + dx * t) * inv).toInt()
                    val gy = floor((oy + dy * t) * inv).toInt()
                    val gz = floor((oz + dz * t) * inv).toInt()
                    t += voxelSize

                    // Signed distance from this voxel's centre to the surface, measured along the ray.
                    val vx = (gx + 0.5f) * voxelSize - ox
                    val vy = (gy + 0.5f) * voxelSize - oy
                    val vz = (gz + 0.5f) * voxelSize - oz
                    val sdf = len - (vx * dx + vy * dy + vz * dz)
                    if (sdf < -trunc) continue
                    val value = if (sdf > trunc) 1f else sdf / trunc

                    val bx = gx shr BLOCK_SHIFT; val by = gy shr BLOCK_SHIFT; val bz = gz shr BLOCK_SHIFT
                    val k = key(bx, by, bz)
                    val block: Block
                    if (k == cachedKey) {
                        block = cachedBlock!!
                    } else {
                        var found = blocks[k]
                        if (found == null) {
                            if (blocks.size >= maxBlocks) {
                                isFull = true
                                continue
                            }
                            found = Block(bx, by, bz)
                            blocks[k] = found
                        }
                        block = found
                        cachedKey = k
                        cachedBlock = found
                    }
                    val i = (gx and BLOCK_MASK) or ((gy and BLOCK_MASK) shl BLOCK_SHIFT) or
                        ((gz and BLOCK_MASK) shl (2 * BLOCK_SHIFT))
                    val wOld = block.weight[i].toInt()
                    val wNew = wOld + 1
                    val old = block.tsdf[i] / TSDF_SCALE
                    block.tsdf[i] = ((old * wOld + value) / wNew * TSDF_SCALE).toInt().toShort()
                    if (abs(sdf) <= trunc) {
                        block.r[i] = (((block.r[i].toInt() and 0xFF) * wOld + cr) / wNew).toByte()
                        block.g[i] = (((block.g[i].toInt() and 0xFF) * wOld + cg) / wNew).toByte()
                        block.b[i] = (((block.b[i].toInt() and 0xFF) * wOld + cb) / wNew).toByte()
                    }
                    block.weight[i] = (if (wNew > MAX_WEIGHT) MAX_WEIGHT else wNew).toByte()
                }
                used++
                u += stride
            }
            v += stride
        }
        return used
    }

    private fun isDepthEdge(depth: ShortArray, w: Int, h: Int, u: Int, v: Int, dmm: Int): Boolean {
        val limit = dmm * EDGE_RATIO
        if (u > 0) {
            val n = depth[v * w + u - 1].toInt() and 0xFFFF
            if (n != 0 && abs(n - dmm) > limit) return true
        }
        if (u < w - 1) {
            val n = depth[v * w + u + 1].toInt() and 0xFFFF
            if (n != 0 && abs(n - dmm) > limit) return true
        }
        if (v > 0) {
            val n = depth[(v - 1) * w + u].toInt() and 0xFFFF
            if (n != 0 && abs(n - dmm) > limit) return true
        }
        if (v < h - 1) {
            val n = depth[(v + 1) * w + u].toInt() and 0xFFFF
            if (n != 0 && abs(n - dmm) > limit) return true
        }
        return false
    }

    /**
     * Turns the fused distance field into a triangle mesh (marching cubes).
     *
     * @param minWeight a voxel must have been seen at least this many times to take part
     * @param progress called with 0..1 as blocks are processed
     */
    fun extractMesh(minWeight: Int = 2, progress: (Float) -> Unit = {}): Mesh {
        val positions = FloatList(1 shl 16)
        val colors = ByteList(1 shl 16)
        val indices = IntList(1 shl 16)
        val edgeVertex = LongIntMap(1 shl 16)

        val cornerValue = FloatArray(8)
        val cornerBlock = arrayOfNulls<Block>(8)
        val cornerIndex = IntArray(8)
        val edgeVerts = IntArray(12)
        val neighbours = arrayOfNulls<Block>(8)

        var done = 0
        val total = blocks.size.coerceAtLeast(1)
        for (block in blocks.values) {
            // The cells of this block reach one voxel into the next block along each axis.
            for (n in 0 until 8) {
                neighbours[n] = if (n == 0) block else blocks[key(
                    block.bx + (n and 1), block.by + ((n shr 1) and 1), block.bz + ((n shr 2) and 1),
                )]
            }
            for (lz in 0 until BLOCK_SIZE) for (ly in 0 until BLOCK_SIZE) for (lx in 0 until BLOCK_SIZE) {
                var cubeIndex = 0
                var valid = true
                for (c in 0 until 8) {
                    val x = lx + CORNER_X[c]; val y = ly + CORNER_Y[c]; val z = lz + CORNER_Z[c]
                    val nb = neighbours[(x shr BLOCK_SHIFT) or ((y shr BLOCK_SHIFT) shl 1) or ((z shr BLOCK_SHIFT) shl 2)]
                    if (nb == null) { valid = false; break }
                    val i = (x and BLOCK_MASK) or ((y and BLOCK_MASK) shl BLOCK_SHIFT) or
                        ((z and BLOCK_MASK) shl (2 * BLOCK_SHIFT))
                    if (nb.weight[i] < minWeight) { valid = false; break }
                    val value = nb.tsdf[i] / TSDF_SCALE
                    cornerValue[c] = value
                    cornerBlock[c] = nb
                    cornerIndex[c] = i
                    if (value < 0f) cubeIndex = cubeIndex or (1 shl c)
                }
                if (!valid) continue
                val edges = McTables.EDGE_TABLE[cubeIndex]
                if (edges == 0) continue

                val gx = block.bx * BLOCK_SIZE + lx
                val gy = block.by * BLOCK_SIZE + ly
                val gz = block.bz * BLOCK_SIZE + lz

                for (e in 0 until 12) {
                    if (edges and (1 shl e) == 0) continue
                    val a = EDGE_A[e]; val b = EDGE_B[e]
                    // An edge is shared by up to four cells; identify it by its lower corner and its axis.
                    val ek = edgeKey(gx + CORNER_X[a], gy + CORNER_Y[a], gz + CORNER_Z[a], EDGE_AXIS[e])
                    var vi = edgeVertex.get(ek)
                    if (vi < 0) {
                        val va = cornerValue[a]; val vb = cornerValue[b]
                        val denom = va - vb
                        val s = if (abs(denom) < 1e-6f) 0.5f else (va / denom).coerceIn(0f, 1f)
                        val ax = gx + CORNER_X[a] + 0.5f; val ay = gy + CORNER_Y[a] + 0.5f; val az = gz + CORNER_Z[a] + 0.5f
                        positions.add((ax + s * (CORNER_X[b] - CORNER_X[a])) * voxelSize)
                        positions.add((ay + s * (CORNER_Y[b] - CORNER_Y[a])) * voxelSize)
                        positions.add((az + s * (CORNER_Z[b] - CORNER_Z[a])) * voxelSize)
                        val ba = cornerBlock[a]!!; val bb = cornerBlock[b]!!
                        val ia = cornerIndex[a]; val ib = cornerIndex[b]
                        colors.add(mix(ba.r[ia], bb.r[ib], s))
                        colors.add(mix(ba.g[ia], bb.g[ib], s))
                        colors.add(mix(ba.b[ia], bb.b[ib], s))
                        vi = positions.size / 3 - 1
                        edgeVertex.put(ek, vi)
                    }
                    edgeVerts[e] = vi
                }
                var t = cubeIndex * 16
                while (McTables.TRI_TABLE[t].toInt() != -1) {
                    val i0 = edgeVerts[McTables.TRI_TABLE[t].toInt()]
                    val i1 = edgeVerts[McTables.TRI_TABLE[t + 1].toInt()]
                    val i2 = edgeVerts[McTables.TRI_TABLE[t + 2].toInt()]
                    t += 3
                    if (i0 == i1 || i1 == i2 || i0 == i2) continue
                    // Wound so the front of each triangle faces the open side of the surface.
                    indices.add(i0); indices.add(i2); indices.add(i1)
                }
            }
            done++
            if (done and 0xFF == 0) progress(done.toFloat() / total)
        }
        progress(1f)
        return Mesh(positions.toArray(), colors.toArray(), indices.toArray())
    }

    private fun mix(a: Byte, b: Byte, s: Float): Byte {
        val x = a.toInt() and 0xFF
        val y = b.toInt() and 0xFF
        return (x + (y - x) * s).toInt().toByte()
    }

    private fun edgeKey(x: Int, y: Int, z: Int, axis: Int): Long =
        ((x.toLong() and 0xFFFFF) shl 42) or ((y.toLong() and 0xFFFFF) shl 22) or
            ((z.toLong() and 0xFFFFF) shl 2) or axis.toLong()

    companion object {
        const val BLOCK_SHIFT = 3
        const val BLOCK_SIZE = 1 shl BLOCK_SHIFT
        const val BLOCK_MASK = BLOCK_SIZE - 1
        const val BLOCK_VOXELS = BLOCK_SIZE * BLOCK_SIZE * BLOCK_SIZE
        private const val TSDF_SCALE = 32767f
        private const val MAX_WEIGHT = 100
        private const val EDGE_RATIO = 0.12f

        /** Approximate bytes used per block, for sizing [maxBlocks] to the device. */
        const val BYTES_PER_BLOCK = BLOCK_VOXELS * 6 + 96

        // Corner and edge numbering that matches McTables.
        private val CORNER_X = intArrayOf(0, 1, 1, 0, 0, 1, 1, 0)
        private val CORNER_Y = intArrayOf(0, 0, 1, 1, 0, 0, 1, 1)
        private val CORNER_Z = intArrayOf(0, 0, 0, 0, 1, 1, 1, 1)
        // Each edge listed from its lower corner to its upper corner.
        private val EDGE_A = intArrayOf(0, 1, 3, 0, 4, 5, 7, 4, 0, 1, 2, 3)
        private val EDGE_B = intArrayOf(1, 2, 2, 3, 5, 6, 6, 7, 4, 5, 6, 7)
        private val EDGE_AXIS = intArrayOf(0, 1, 0, 1, 0, 1, 0, 1, 2, 2, 2, 2)
    }
}
