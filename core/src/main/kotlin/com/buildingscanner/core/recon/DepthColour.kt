package com.buildingscanner.core.recon

/** Matches depth pixels to the pixels of a camera picture, so each 3D point can be given its colour. */
object DepthColour {
    /**
     * Finds, for every depth pixel of [frame], the pixel of a camera picture that shows the same point.
     *
     * The picture may have been taken a moment after the depth image, from a slightly different place:
     * each depth pixel is put into the world using the depth image's own pose and then looked up in
     * the picture's camera.
     *
     * @param imagePose camera-to-world transform of the picture (column-major 4x4, looking along -Z, +Y up)
     * @param fx,fy,cx,cy pinhole intrinsics of the picture, in its own pixels
     * @return per depth pixel the index `y * imageWidth + x` in the picture, or -1 where there is no
     *   depth or the point is outside the picture
     */
    fun imagePixels(
        frame: DepthFrame,
        imagePose: FloatArray,
        fx: Float, fy: Float, cx: Float, cy: Float,
        imageWidth: Int, imageHeight: Int,
    ): IntArray {
        val d = frame.pose
        val p = imagePose
        // Depth camera to picture camera: the picture pose turned round, applied after the depth pose.
        val r = FloatArray(9)
        for (row in 0 until 3) for (col in 0 until 3) {
            r[row * 3 + col] = p[row * 4] * d[col * 4] + p[row * 4 + 1] * d[col * 4 + 1] + p[row * 4 + 2] * d[col * 4 + 2]
        }
        val tx = d[12] - p[12]; val ty = d[13] - p[13]; val tz = d[14] - p[14]
        val ox = p[0] * tx + p[1] * ty + p[2] * tz
        val oy = p[4] * tx + p[5] * ty + p[6] * tz
        val oz = p[8] * tx + p[9] * ty + p[10] * tz

        val out = IntArray(frame.width * frame.height)
        for (v in 0 until frame.height) for (u in 0 until frame.width) {
            val i = v * frame.width + u
            val z = (frame.depthMm[i].toInt() and 0xFFFF) * 0.001f
            if (z <= 0f) { out[i] = -1; continue }
            val xc = (u - frame.cx) / frame.fx * z
            val yc = -(v - frame.cy) / frame.fy * z
            val zc = -z
            val qx = r[0] * xc + r[1] * yc + r[2] * zc + ox
            val qy = r[3] * xc + r[4] * yc + r[5] * zc + oy
            val forward = -(r[6] * xc + r[7] * yc + r[8] * zc + oz)
            if (forward < 0.05f) { out[i] = -1; continue }
            val x = (cx + fx * qx / forward).toInt()
            val y = (cy - fy * qy / forward).toInt()
            out[i] = if (x < 0 || y < 0 || x >= imageWidth || y >= imageHeight) -1 else y * imageWidth + x
        }
        return out
    }
}
