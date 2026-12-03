package com.buildingscanner.app.scan

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder

/** A copy of one camera image (YUV 4:2:0), taken so the camera's own buffer can be released at once. */
class YuvCopy(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val u: ByteArray,
    val v: ByteArray,
    val yRowStride: Int,
    val uvRowStride: Int,
    val uvPixelStride: Int,
) {
    /** Colour of one pixel as 0xRRGGBB. */
    fun rgbAt(px: Int, py: Int): Int {
        val x = px.coerceIn(0, width - 1)
        val yy = py.coerceIn(0, height - 1)
        val luma = y[yy * yRowStride + x].toInt() and 0xFF
        val ci = (yy / 2) * uvRowStride + (x / 2) * uvPixelStride
        val cb = (u[ci.coerceAtMost(u.size - 1)].toInt() and 0xFF) - 128
        val cr = (v[ci.coerceAtMost(v.size - 1)].toInt() and 0xFF) - 128
        val r = (luma + 1.402f * cr).toInt().coerceIn(0, 255)
        val g = (luma - 0.344f * cb - 0.714f * cr).toInt().coerceIn(0, 255)
        val b = (luma + 1.772f * cb).toInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    fun toJpeg(quality: Int = 85): ByteArray {
        // YuvImage wants NV21: all of Y, then V and U interleaved.
        val nv21 = ByteArray(width * height * 3 / 2)
        for (row in 0 until height) System.arraycopy(y, row * yRowStride, nv21, row * width, width)
        var o = width * height
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                val i = (row * uvRowStride + col * uvPixelStride)
                nv21[o++] = v[i.coerceAtMost(v.size - 1)]
                nv21[o++] = u[i.coerceAtMost(u.size - 1)]
            }
        }
        val out = ByteArrayOutputStream(width * height / 4)
        YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, out)
        return out.toByteArray()
    }

    companion object {
        fun from(image: Image): YuvCopy {
            val planes = image.planes
            fun bytes(i: Int): ByteArray {
                val buffer = planes[i].buffer
                val out = ByteArray(buffer.remaining())
                buffer.get(out)
                return out
            }
            return YuvCopy(
                width = image.width, height = image.height,
                y = bytes(0), u = bytes(1), v = bytes(2),
                yRowStride = planes[0].rowStride,
                uvRowStride = planes[1].rowStride,
                uvPixelStride = planes[1].pixelStride,
            )
        }
    }
}

/** Copies an image with one byte per pixel into an array, row by row. Null if it is not [w] x [h]. */
fun copyBytes(image: Image, w: Int, h: Int): ByteArray? {
    if (image.width != w || image.height != h) return null
    val plane = image.planes[0]
    val buffer = plane.buffer
    val out = ByteArray(w * h)
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    if (pixelStride == 1 && rowStride == w && buffer.remaining() >= out.size) {
        buffer.get(out, 0, out.size)
    } else {
        for (row in 0 until h) for (col in 0 until w) out[row * w + col] = buffer.get(row * rowStride + col * pixelStride)
    }
    return out
}

/** Copies a 16 bit depth image (millimetres) into an array, row by row. */
fun copyDepth(image: Image): ShortArray {
    val w = image.width
    val h = image.height
    val plane = image.planes[0]
    val buffer = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
    val out = ShortArray(w * h)
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    if (pixelStride == 2 && rowStride == w * 2) {
        buffer.asShortBuffer().get(out)
    } else {
        for (row in 0 until h) for (col in 0 until w) out[row * w + col] = buffer.getShort(row * rowStride + col * pixelStride)
    }
    return out
}
