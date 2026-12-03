package com.buildingscanner.core.recon

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * The depth images a scan was built from, kept in one file (`recording.bin`) next to the model.
 *
 * With it the model can be built again later, on the phone or on a computer, with a newer engine or
 * other settings, and a scan that came out badly can be examined. Colour is not recorded.
 *
 * Layout: the 8 bytes `BSREC1\n\0`, then one record per depth image. A record is a 4 byte big-endian
 * length followed by that many bytes of zlib-compressed data, which unpack to (little-endian):
 *
 *     int64    time of the depth image, nanoseconds
 *     int64    time of the camera frame it arrived with, nanoseconds
 *     int32    width, int32 height
 *     float32  fx, fy, cx, cy            pinhole intrinsics at this size
 *     float32  x 16                      camera-to-world pose, column-major
 *     int32    flags                     bit 0: confidence follows
 *     uint16   x width*height            depth in millimetres, 0 = none
 *     uint8    x width*height            confidence 0..255 (only if flagged)
 */
object ScanRecording {
    const val FILE_NAME = "recording.bin"
    private val MAGIC = byteArrayOf('B'.code.toByte(), 'S'.code.toByte(), 'R'.code.toByte(), 'E'.code.toByte(), 'C'.code.toByte(), '1'.code.toByte(), '\n'.code.toByte(), 0)
    private const val HEADER_BYTES = 8 + 8 + 4 + 4 + 16 + 64 + 4
    private const val FLAG_CONFIDENCE = 1

    /** One recorded depth image and when it was taken. */
    class Entry(val frame: DepthFrame, val depthTimeNs: Long, val frameTimeNs: Long)

    /** Appends depth images to a recording. Not thread safe; [close] it when the scan ends. */
    class Writer(file: File, private val maxBytes: Long = 150L * 1024 * 1024) : Closeable {
        private val out = DataOutputStream(BufferedOutputStream(FileOutputStream(file), 1 shl 16))
        private val deflater = Deflater(Deflater.BEST_SPEED)
        private var packed = ByteArray(1 shl 16)
        var bytesWritten = MAGIC.size.toLong()
            private set
        var frameCount = 0
            private set

        init {
            out.write(MAGIC)
        }

        /** Adds one depth image. Returns false, and writes nothing, once the recording has reached its size limit. */
        fun add(frame: DepthFrame, depthTimeNs: Long, frameTimeNs: Long): Boolean {
            if (bytesWritten >= maxBytes) return false
            val pixels = frame.width * frame.height
            val confidence = frame.confidence
            val raw = ByteBuffer.allocate(HEADER_BYTES + pixels * 2 + (if (confidence != null) pixels else 0)).order(ByteOrder.LITTLE_ENDIAN)
            raw.putLong(depthTimeNs).putLong(frameTimeNs).putInt(frame.width).putInt(frame.height)
            raw.putFloat(frame.fx).putFloat(frame.fy).putFloat(frame.cx).putFloat(frame.cy)
            for (i in 0 until 16) raw.putFloat(frame.pose[i])
            raw.putInt(if (confidence != null) FLAG_CONFIDENCE else 0)
            raw.asShortBuffer().put(frame.depthMm, 0, pixels)
            raw.position(raw.position() + pixels * 2)
            if (confidence != null) raw.put(confidence, 0, pixels)

            deflater.reset()
            deflater.setInput(raw.array())
            deflater.finish()
            var length = 0
            while (!deflater.finished()) {
                if (length == packed.size) packed = packed.copyOf(packed.size * 2)
                length += deflater.deflate(packed, length, packed.size - length)
            }
            out.writeInt(length)
            out.write(packed, 0, length)
            bytesWritten += 4 + length
            frameCount++
            return true
        }

        override fun close() {
            deflater.end()
            out.close()
        }
    }

    /**
     * Reads a recording, calling [each] for every depth image in the order they were recorded.
     * A recording cut short (the app was closed mid-scan) gives the images that are complete.
     * Returns the number of images read.
     */
    fun read(file: File, each: (Entry) -> Unit): Int {
        var count = 0
        DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { input ->
            val magic = ByteArray(MAGIC.size)
            try {
                input.readFully(magic)
            } catch (e: EOFException) {
                return 0
            }
            require(magic.contentEquals(MAGIC)) { "${file.name} is not a scan recording" }
            val inflater = Inflater()
            try {
                while (true) {
                    val packed: ByteArray
                    try {
                        val length = input.readInt()
                        if (length <= 0 || length > MAX_RECORD_BYTES) break
                        packed = ByteArray(length)
                        input.readFully(packed)
                    } catch (e: EOFException) {
                        break
                    }
                    inflater.reset()
                    inflater.setInput(packed)
                    val head = ByteArray(HEADER_BYTES)
                    if (!fill(inflater, head)) break
                    val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                    val depthTime = h.long
                    val frameTime = h.long
                    val width = h.int
                    val height = h.int
                    if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) break
                    val fx = h.float; val fy = h.float; val cx = h.float; val cy = h.float
                    val pose = FloatArray(16) { h.float }
                    val flags = h.int
                    val pixels = width * height
                    val depthBytes = ByteArray(pixels * 2)
                    if (!fill(inflater, depthBytes)) break
                    val depth = ShortArray(pixels)
                    ByteBuffer.wrap(depthBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(depth)
                    var confidence: ByteArray? = null
                    if (flags and FLAG_CONFIDENCE != 0) {
                        confidence = ByteArray(pixels)
                        if (!fill(inflater, confidence)) break
                    }
                    each(Entry(DepthFrame(width, height, depth, fx, fy, cx, cy, pose, null, confidence), depthTime, frameTime))
                    count++
                }
            } finally {
                inflater.end()
            }
        }
        return count
    }

    /** Unpacks exactly enough bytes to fill [into]; false when the record is cut short or damaged. */
    private fun fill(inflater: Inflater, into: ByteArray): Boolean {
        var done = 0
        while (done < into.size) {
            val n = try {
                inflater.inflate(into, done, into.size - done)
            } catch (e: DataFormatException) {
                return false
            }
            if (n <= 0) return false
            done += n
        }
        return true
    }

    private const val MAX_RECORD_BYTES = 64 * 1024 * 1024
    private const val MAX_PIXELS = 4_000_000L
}
