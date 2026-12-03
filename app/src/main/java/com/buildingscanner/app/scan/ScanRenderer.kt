package com.buildingscanner.app.scan

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.buildingscanner.core.recon.DepthFrame
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * The coloured dots drawn over the camera picture to show what has been scanned so far.
 * Holds the most recent [capacity] points; older ones are overwritten. GL thread only.
 */
class PointPreview(private val capacity: Int) {
    /** x, y, z, r, g, b per point. */
    val buffer: FloatBuffer = ByteBuffer.allocateDirect(capacity * STRIDE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    var count = 0
        private set
    private var next = 0
    private val point = FloatArray(6)

    /** Adds a thinned-out copy of one depth image's points, leaving out those the phone is unsure of. */
    fun add(frame: DepthFrame, maxDepth: Float, minConfidence: Int = 0) {
        val step = if (frame.width > 200) 10 else 6
        val m = frame.pose
        val confidence = frame.confidence
        var v = step / 2
        while (v < frame.height) {
            var u = step / 2
            while (u < frame.width) {
                val i = v * frame.width + u
                val z = (frame.depthMm[i].toInt() and 0xFFFF) * 0.001f
                if (z > 0.25f && z <= maxDepth && (confidence == null || (confidence[i].toInt() and 0xFF) >= minConfidence)) {
                    val xc = (u - frame.cx) / frame.fx * z
                    val yc = -(v - frame.cy) / frame.fy * z
                    val zc = -z
                    point[0] = m[0] * xc + m[4] * yc + m[8] * zc + m[12]
                    point[1] = m[1] * xc + m[5] * yc + m[9] * zc + m[13]
                    point[2] = m[2] * xc + m[6] * yc + m[10] * zc + m[14]
                    val c = frame.rgb?.get(i) ?: 0x808080
                    point[3] = ((c shr 16) and 0xFF) / 255f
                    point[4] = ((c shr 8) and 0xFF) / 255f
                    point[5] = (c and 0xFF) / 255f
                    buffer.position(next * 6)
                    buffer.put(point)
                    next = (next + 1) % capacity
                    if (count < capacity) count++
                }
                u += step
            }
            v += step
        }
    }

    companion object {
        const val STRIDE_BYTES = 6 * 4
    }
}

/** Draws the camera picture and the scanned points, and hands every camera frame to the [ScanEngine]. */
class ScanRenderer(private val engine: ScanEngine, private val displayRotation: () -> Int) : GLSurfaceView.Renderer {
    private var cameraTexture = 0
    private var backgroundProgram = 0
    private var pointProgram = 0
    private var width = 1
    private var height = 1
    private var geometryChanged = true
    private var texCoordsReady = false

    private val quad: FloatBuffer = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val quadTexCoords: FloatBuffer = floatBuffer(FloatArray(8))
    private val view = FloatArray(16)
    private val projection = FloatArray(16)
    private val viewProjection = FloatArray(16)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.08f, 0.09f, 0.11f, 1f)
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        cameraTexture = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        backgroundProgram = program(BACKGROUND_VERTEX, BACKGROUND_FRAGMENT)
        pointProgram = program(POINT_VERTEX, POINT_FRAGMENT)
        texCoordsReady = false
        geometryChanged = true
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        GLES20.glViewport(0, 0, w, h)
        geometryChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        // Held for the whole frame so the session cannot be paused or closed half way through.
        synchronized(engine.lock) {
            val session = engine.session ?: return
            if (!engine.running) return
            val frame: Frame
            try {
                session.setCameraTextureName(cameraTexture)
                if (geometryChanged) {
                    session.setDisplayGeometry(displayRotation(), width, height)
                    geometryChanged = false
                }
                frame = session.update()
            } catch (e: Exception) {
                return
            }
            if (frame.hasDisplayGeometryChanged() || !texCoordsReady) {
                quad.position(0)
                quadTexCoords.position(0)
                frame.transformCoordinates2d(
                    Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad,
                    Coordinates2d.TEXTURE_NORMALIZED, quadTexCoords,
                )
                texCoordsReady = true
            }
            if (frame.timestamp != 0L) drawBackground()

            try {
                engine.onFrame(frame)
            } catch (e: Exception) {
                // A frame that cannot be read is skipped.
            }

            val camera = frame.camera
            if (camera.trackingState == TrackingState.TRACKING && engine.preview.count > 0) {
                camera.getViewMatrix(view, 0)
                camera.getProjectionMatrix(projection, 0, 0.1f, 100f)
                Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
                drawPoints()
            }
        }
    }

    private fun drawBackground() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(backgroundProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(backgroundProgram, "u_Texture"), 0)
        val position = GLES20.glGetAttribLocation(backgroundProgram, "a_Position")
        val texCoord = GLES20.glGetAttribLocation(backgroundProgram, "a_TexCoord")
        quad.position(0)
        quadTexCoords.position(0)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glEnableVertexAttribArray(texCoord)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
        GLES20.glDisableVertexAttribArray(texCoord)
    }

    private fun drawPoints() {
        val preview = engine.preview
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(pointProgram, "u_ViewProjection"), 1, false, viewProjection, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(pointProgram, "u_PointSize"), maxOf(4f, width / 180f))
        val position = GLES20.glGetAttribLocation(pointProgram, "a_Position")
        val color = GLES20.glGetAttribLocation(pointProgram, "a_Color")
        val buffer = preview.buffer
        buffer.position(0)
        GLES20.glVertexAttribPointer(position, 3, GLES20.GL_FLOAT, false, PointPreview.STRIDE_BYTES, buffer)
        buffer.position(3)
        GLES20.glVertexAttribPointer(color, 3, GLES20.GL_FLOAT, false, PointPreview.STRIDE_BYTES, buffer)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glEnableVertexAttribArray(color)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, preview.count)
        GLES20.glDisableVertexAttribArray(position)
        GLES20.glDisableVertexAttribArray(color)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun program(vertexSource: String, fragmentSource: String): Int {
        fun shader(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertexSource))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragmentSource))
        GLES20.glLinkProgram(p)
        return p
    }

    private fun floatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }

    private companion object {
        const val BACKGROUND_VERTEX = """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = a_Position;
                v_TexCoord = a_TexCoord;
            }
        """
        const val BACKGROUND_FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_TexCoord;
            uniform samplerExternalOES u_Texture;
            void main() {
                gl_FragColor = texture2D(u_Texture, v_TexCoord);
            }
        """
        const val POINT_VERTEX = """
            uniform mat4 u_ViewProjection;
            uniform float u_PointSize;
            attribute vec3 a_Position;
            attribute vec3 a_Color;
            varying vec3 v_Color;
            void main() {
                gl_Position = u_ViewProjection * vec4(a_Position, 1.0);
                gl_PointSize = u_PointSize;
                v_Color = a_Color;
            }
        """
        // Scanned points are tinted green so covered areas stand out from the camera picture.
        const val POINT_FRAGMENT = """
            precision mediump float;
            varying vec3 v_Color;
            void main() {
                gl_FragColor = vec4(mix(v_Color, vec3(0.2, 0.9, 0.5), 0.45), 0.8);
            }
        """
    }
}
