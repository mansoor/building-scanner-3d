package com.buildingscanner.app.scan

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.buildingscanner.app.BuildConfig
import com.buildingscanner.app.data.ScanStore
import com.buildingscanner.app.data.Settings
import com.buildingscanner.core.export.Glb
import com.buildingscanner.core.model.Area
import com.buildingscanner.core.model.AreaKind
import com.buildingscanner.core.model.CaptureInfo
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.MeshInfo
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.recon.DepthColour
import com.buildingscanner.core.recon.DepthFrame
import com.buildingscanner.core.recon.PoseTrack
import com.buildingscanner.core.recon.ScanRecording
import com.buildingscanner.core.recon.TsdfVolume
import com.buildingscanner.core.semantics.ImageRotation
import com.buildingscanner.core.semantics.PlaneClassifier
import com.buildingscanner.core.semantics.PlaneFacing
import com.buildingscanner.core.semantics.RawPlane
import com.buildingscanner.core.semantics.SceneBuilder
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Camera
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/** What is being scanned; decides how fine the model is and how far the depth is trusted. */
enum class ScanMode(val id: String, val label: String, val voxelSize: Float, val maxDepth: Float) {
    INDOOR("indoor", "Indoor", 0.04f, 4f),
    OUTDOOR("outdoor", "Outdoor", 0.08f, 8f),
    MIXED("mixed", "Both", 0.05f, 5.5f),
}

data class ScanConfig(val name: String, val mode: ScanMode, val firstArea: String)

/** What the scan screen shows while scanning. */
data class ScanStatus(
    val running: Boolean = false,
    val tracking: Boolean = false,
    val message: String = "Starting the camera…",
    val areaName: String = "",
    val areaCount: Int = 1,
    val photos: Int = 0,
    val depthFrames: Int = 0,
    val surfaces: Int = 0,
    /** How much of the memory set aside for the model is used, 0..1. */
    val fill: Float = 0f,
    val paused: Boolean = false,
    /** The message is a warning about how the phone is being moved. */
    val warning: Boolean = false,
    /** A problem that ends the scan, such as a phone without depth support. */
    val error: String? = null,
)

/**
 * Runs one scan: owns the ARCore session, takes depth and colour from each camera frame, fuses
 * the depth into a 3D model, keeps photos for later recognition, and at the end writes the scan folder.
 *
 * Most phones have no depth sensor and work depth out from how the picture shifts as the phone moves.
 * That depth is only good where the phone is sure of it and while the phone moves slowly, so the
 * engine uses the unsmoothed depth with its per-pixel confidence, leaves out uncertain pixels and
 * blurred moments, and places each depth image with the camera position of its own moment.
 *
 * Threads: [onFrame] is called on the GL thread; depth fusion and file writing each have their own
 * single thread; [finish] blocks and must be called from a background thread.
 */
class ScanEngine(
    context: Context,
    val config: ScanConfig,
    private val store: ScanStore,
    private val settings: Settings,
) {
    private val appContext = context.applicationContext
    val scanId: String = "scan_" + java.lang.Long.toString(System.currentTimeMillis(), 36)
    private val folder: File = store.folder(scanId)

    /** Guards the session: the GL thread updates it while the main thread may pause or close it. */
    val lock = Any()

    @Volatile var session: Session? = null
        private set
    @Volatile var running = false
        private set
    private var installRequested = false

    private val volume = TsdfVolume(
        voxelSize = config.mode.voxelSize,
        truncation = config.mode.voxelSize * 4f,
        maxBlocks = ((Runtime.getRuntime().maxMemory() * 0.42) / TsdfVolume.BYTES_PER_BLOCK).toInt().coerceIn(6_000, 90_000),
    )
    val preview = PointPreview(180_000)

    private val integrator = Executors.newSingleThreadExecutor()
    private val writer = Executors.newSingleThreadExecutor()
    private val integrating = AtomicBoolean(false)
    private val depthFrames = AtomicInteger(0)

    private val areas = ArrayList<Area>()
    @Volatile private var currentArea: Area
    private val keyframes = Collections.synchronizedList(ArrayList<Keyframe>())
    private val planeAreas = HashMap<Plane, String>()

    @Volatile private var paused = false
    @Volatile private var finishing = false
    private val startMs = SystemClock.elapsedRealtime()
    private var lastIntegrateMs = 0L
    private var lastKeyframeMs = 0L
    private var lastKeyframePose: FloatArray? = null
    private var lastStatusMs = 0L
    private val poseMatrix = FloatArray(16)

    // Depth capture; all of this is touched on the GL thread only.
    private val track = PoseTrack()
    private var lastFrameNs = 0L
    private var lastDepthNs = 0L
    private var lastNewDepthMs = startMs
    /** Until this moment the phone counts as moving too fast for a sharp picture. */
    private var fastUntilMs = 0L
    /** Until this moment the "slow down" warning stays up, so it can be read. */
    private var warnUntilMs = 0L
    /** Until this moment the phone counts as being turned on the spot. */
    private var pivotUntilMs = 0L
    private var unplacedInARow = 0
    /** Set when this phone's depth images carry times that never match its camera frames. */
    private var depthTimesUnusable = false
    @Volatile private var skippedFast = 0
    @Volatile private var skippedUnplaced = 0
    @Volatile private var lagTotalMs = 0L
    @Volatile private var lagCount = 0
    private val usedPixels = AtomicLong(0)
    private val seenPixels = AtomicLong(0)
    /** The depth images the model is built from, kept for rebuilding and troubleshooting. Writer thread only. */
    private var recorder: ScanRecording.Writer? = null

    private val _status = MutableStateFlow(ScanStatus(areaName = config.firstArea))
    val status: StateFlow<ScanStatus> = _status

    init {
        currentArea = Area("area_1", config.firstArea, if (config.mode == ScanMode.OUTDOOR) AreaKind.OUTDOOR else AreaKind.INDOOR)
        areas.add(currentArea)
        File(folder, "keyframes").mkdirs()
        if (settings.keepRecording) {
            recorder = try { ScanRecording.Writer(File(folder, ScanRecording.FILE_NAME)) } catch (_: Exception) { null }
        }
    }

    // ------------------------------------------------------------------ session lifecycle

    /** Starts or restarts the camera. Call from the activity's onResume, on the main thread. */
    fun resume(activity: Activity) {
        if (finishing || _status.value.error != null) return
        synchronized(lock) {
            if (running && session != null) return
            try {
                if (session == null) {
                    when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                        ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                            // Google Play Services for AR is being installed; resume is called again afterwards.
                            installRequested = true
                            return
                        }
                        else -> {}
                    }
                    val s = Session(appContext)
                    if (!s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                        s.close()
                        fail("This phone's ARCore does not provide depth, which scanning needs.")
                        return
                    }
                    chooseCameraConfig(s)
                    val c = Config(s)
                    c.depthMode = Config.DepthMode.AUTOMATIC
                    c.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                    c.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    c.focusMode = Config.FocusMode.AUTO
                    c.lightEstimationMode = Config.LightEstimationMode.DISABLED
                    s.configure(c)
                    session = s
                }
                session!!.resume()
                running = true
                _status.value = _status.value.copy(running = true)
            } catch (e: UnavailableUserDeclinedInstallationException) {
                fail("Scanning needs Google Play Services for AR. Install it and try again.")
            } catch (e: UnavailableArcoreNotInstalledException) {
                fail("Scanning needs Google Play Services for AR. Install it and try again.")
            } catch (e: UnavailableApkTooOldException) {
                fail("Google Play Services for AR is out of date. Update it in the Play Store.")
            } catch (e: UnavailableSdkTooOldException) {
                fail("This app is too old for the installed Google Play Services for AR. Update the app.")
            } catch (e: UnavailableDeviceNotCompatibleException) {
                fail("This phone does not support ARCore, which scanning needs.")
            } catch (e: CameraNotAvailableException) {
                fail("The camera is in use by another app. Close it and try again.")
            } catch (e: Exception) {
                fail("Could not start scanning: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Stops the camera. Call from the activity's onPause. */
    fun pause() {
        synchronized(lock) {
            running = false
            try { session?.pause() } catch (_: Exception) {}
        }
        _status.value = _status.value.copy(running = false)
    }

    /** A larger camera image gives Claude more to work with than the 640x480 default. */
    private fun chooseCameraConfig(s: Session) {
        try {
            val configs = s.getSupportedCameraConfigs(CameraConfigFilter(s))
            val best = configs.minByOrNull { c ->
                abs(c.imageSize.width - 1280) +
                    if (c.depthSensorUsage == CameraConfig.DepthSensorUsage.REQUIRE_AND_USE) -300 else 0
            }
            if (best != null) s.cameraConfig = best
        } catch (_: Exception) {
            // The default configuration works too.
        }
    }

    private fun fail(message: String) {
        running = false
        _status.value = _status.value.copy(error = message, running = false)
    }

    // ------------------------------------------------------------------ controls

    fun setPaused(value: Boolean) {
        paused = value
        _status.value = _status.value.copy(paused = value)
    }

    /** Everything scanned from now on belongs to a new named area. */
    fun nextArea(name: String, outdoor: Boolean) {
        val area = Area("area_${areas.size + 1}", name.trim().ifEmpty { "Area ${areas.size + 1}" }, if (outdoor) AreaKind.OUTDOOR else AreaKind.INDOOR)
        synchronized(areas) { areas.add(area) }
        currentArea = area
        _status.value = _status.value.copy(areaName = area.name, areaCount = areas.size)
    }

    val depthFrameCount: Int get() = depthFrames.get()

    // ------------------------------------------------------------------ per frame (GL thread)

    fun onFrame(frame: Frame) {
        val camera = frame.camera
        val now = SystemClock.elapsedRealtime()
        if (camera.trackingState != TrackingState.TRACKING) {
            // Positions before and after a loss of tracking do not connect.
            track.clear()
            publish(now, tracking = false, message = when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark. Turn on more lights."
                TrackingFailureReason.EXCESSIVE_MOTION -> "Moving too fast. Slow down."
                TrackingFailureReason.INSUFFICIENT_FEATURES -> "Not enough detail. Point at something with texture or edges."
                TrackingFailureReason.CAMERA_UNAVAILABLE -> "The camera is not available."
                else -> "Finding your position. Move the phone slowly from side to side."
            })
            return
        }
        for (plane in frame.getUpdatedTrackables(Plane::class.java)) {
            if (plane.trackingState == TrackingState.TRACKING && plane !in planeAreas) planeAreas[plane] = currentArea.id
        }
        // The screen is redrawn more often than the camera delivers pictures.
        val frameNs = frame.timestamp
        if (frameNs == lastFrameNs) return
        lastFrameNs = frameNs
        camera.pose.toMatrix(poseMatrix, 0)
        track.add(frameNs, poseMatrix)

        if (paused || finishing) {
            lastNewDepthMs = now
            publish(now, tracking = true, message = if (finishing) "Finishing…" else "Paused")
            return
        }

        val motion = track.motion()
        if (motion.turnRate > MAX_TURN_RATE || motion.speed > MAX_SPEED) {
            fastUntilMs = now + 300
            warnUntilMs = now + 1200
        }
        // Depth comes from the picture shifting as the phone travels; a turn on the spot shifts nothing.
        val lately = track.motion(1_500_000_000L)
        if (lately.turnRate > PIVOT_TURN_RATE && lately.speed < PIVOT_SPEED) pivotUntilMs = now + 1500

        var yuv: YuvCopy? = null
        var yuvTried = false
        // The camera picture of this frame, copied at most once however many parts ask for it.
        val picture: () -> YuvCopy? = {
            if (!yuvTried) {
                yuvTried = true
                yuv = try {
                    val image = frame.acquireCameraImage()
                    try { YuvCopy.from(image) } finally { image.close() }
                } catch (e: Exception) {
                    null
                }
            }
            yuv
        }

        if (!integrating.get() && now - lastIntegrateMs >= 90) addDepth(frame, camera, frameNs, now, picture)
        addKeyframe(frame, camera, now, picture)
        publish(
            now, tracking = true, message = guidance(now),
            warning = now < warnUntilMs || now < pivotUntilMs || now - lastNewDepthMs > DEPTH_WAIT_MS,
        )
    }

    /** Fuses this frame's depth image into the model, if it is a new one and good enough to use. */
    private fun addDepth(frame: Frame, camera: Camera, frameNs: Long, now: Long, picture: () -> YuvCopy?) {
        val image = try {
            frame.acquireRawDepthImage16Bits()
        } catch (e: NotYetAvailableException) {
            return
        }
        val depthNs: Long
        val dw: Int
        val dh: Int
        val depth: ShortArray
        try {
            depthNs = image.timestamp
            // The phone hands out the same depth image until it has worked out a new one.
            if (depthNs != 0L && depthNs == lastDepthNs) return
            dw = image.width
            dh = image.height
            depth = copyDepth(image)
        } finally {
            image.close()
        }
        val confidence = try {
            val c = frame.acquireRawDepthConfidenceImage()
            try { copyBytes(c, dw, dh) } finally { c.close() }
        } catch (e: NotYetAvailableException) {
            return
        } ?: return
        lastDepthNs = depthNs
        lastNewDepthMs = now

        // Depth is worked out a little after the picture is taken, so the image often belongs to an
        // earlier camera frame. Place it with the camera position of that moment, not the newest one.
        val pose: FloatArray
        if (depthNs == frameNs || depthNs == 0L || depthTimesUnusable) {
            pose = poseMatrix.copyOf()
        } else {
            val then = track.poseAt(depthNs)
            if (then == null) {
                skippedUnplaced++
                if (++unplacedInARow >= 20) depthTimesUnusable = true
                return
            }
            pose = then
            lagTotalMs += (frameNs - depthNs) / 1_000_000
            lagCount++
        }
        unplacedInARow = 0

        if (now < fastUntilMs) {
            skippedFast++
            return
        }

        // The depth image covers the camera texture; scale the texture's intrinsics to its size.
        val intrinsics = camera.textureIntrinsics
        val dims = intrinsics.imageDimensions
        val fx = intrinsics.focalLength[0] * dw / dims[0]
        val fy = intrinsics.focalLength[1] * dh / dims[1]
        val cx = intrinsics.principalPoint[0] * dw / dims[0]
        val cy = intrinsics.principalPoint[1] * dh / dims[1]

        var rgb: IntArray? = null
        val yuv = picture()
        if (yuv != null) {
            // Colour comes from the newest picture: find where each depth point shows in it.
            val ii = camera.imageIntrinsics
            val idims = ii.imageDimensions
            val sx = yuv.width.toFloat() / idims[0]
            val sy = yuv.height.toFloat() / idims[1]
            val where = DepthColour.imagePixels(
                DepthFrame(dw, dh, depth, fx, fy, cx, cy, pose), poseMatrix,
                ii.focalLength[0] * sx, ii.focalLength[1] * sy, ii.principalPoint[0] * sx, ii.principalPoint[1] * sy,
                yuv.width, yuv.height,
            )
            rgb = IntArray(dw * dh) { i ->
                val p = where[i]
                if (p < 0) UNKNOWN_COLOUR else yuv.rgbAt(p % yuv.width, p / yuv.width)
            }
        }
        val depthFrame = DepthFrame(dw, dh, depth, fx, fy, cx, cy, pose, rgb, confidence)

        lastIntegrateMs = now
        integrating.set(true)
        preview.add(depthFrame, config.mode.maxDepth, MIN_CONFIDENCE)
        val stride = if (dw > 200) 2 else 1
        integrator.execute {
            try {
                val used = volume.integrate(depthFrame, maxDepth = config.mode.maxDepth, stride = stride, minConfidence = MIN_CONFIDENCE)
                usedPixels.addAndGet(used.toLong())
                seenPixels.addAndGet((dw / stride).toLong() * (dh / stride))
                depthFrames.incrementAndGet()
            } catch (_: Throwable) {
                // One bad frame must not end the scan.
            } finally {
                integrating.set(false)
            }
        }
        writer.execute {
            try {
                recorder?.add(depthFrame, depthNs, frameNs)
            } catch (_: Throwable) {
                // The recording is a help for later, never a reason to fail.
            }
        }
    }

    /** Keeps a photo of this frame, with its depth, when the camera has moved on far enough from the last one. */
    private fun addKeyframe(frame: Frame, camera: Camera, now: Long, picture: () -> YuvCopy?) {
        val last = lastKeyframePose
        val due = now - lastKeyframeMs >= 600 && (
            (last == null && now - startMs > 1500) ||
                (last != null && (distance(last, poseMatrix) > 0.6f || angleBetween(last, poseMatrix) > 0.45f))
            )
        if (!due) return
        // A photo taken while the phone swings round is blurred; wait for a steadier moment, but not for ever.
        if (now < fastUntilMs && now - lastKeyframeMs < 4000) return

        val depthImage = try {
            frame.acquireDepthImage16Bits()
        } catch (e: NotYetAvailableException) {
            return
        }
        val dw = depthImage.width
        val dh = depthImage.height
        val depth = try { copyDepth(depthImage) } finally { depthImage.close() }
        val yuv = picture() ?: return

        val intrinsics = camera.textureIntrinsics
        val dims = intrinsics.imageDimensions
        lastKeyframeMs = now
        lastKeyframePose = poseMatrix.copyOf()
        val id = "kf_%04d".format(keyframes.size + 1)
        val keyframe = Keyframe(
            id = id,
            file = "keyframes/$id.jpg",
            depthFile = "keyframes/$id.depth",
            width = yuv.width, height = yuv.height,
            depthWidth = dw, depthHeight = dh,
            fx = intrinsics.focalLength[0] * dw / dims[0],
            fy = intrinsics.focalLength[1] * dh / dims[1],
            cx = intrinsics.principalPoint[0] * dw / dims[0],
            cy = intrinsics.principalPoint[1] * dh / dims[1],
            pose = poseMatrix.toList(),
            areaId = currentArea.id,
            rotation = ImageRotation.uprightRotation(poseMatrix),
            timestampMs = now - startMs,
            imageToDepth = affine(frame, Coordinates2d.IMAGE_NORMALIZED, Coordinates2d.TEXTURE_NORMALIZED).toList(),
        )
        keyframes.add(keyframe)
        writer.execute {
            try {
                File(folder, keyframe.file).writeBytes(yuv.toJpeg())
                val bytes = ByteBuffer.allocate(depth.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(depth)
                File(folder, keyframe.depthFile).writeBytes(bytes.array())
            } catch (_: Throwable) {
                keyframes.remove(keyframe)
            }
        }
    }

    private fun guidance(now: Long): String = when {
        volume.isFull -> "The model's memory is full. Finish this scan and start another for the rest."
        now < warnUntilMs -> "Too fast. Move and turn more slowly."
        now - lastNewDepthMs > DEPTH_WAIT_MS -> "No depth here yet. Step slowly sideways; turning on the spot is not enough."
        now < pivotUntilMs -> "Turning on the spot. Step sideways as you turn, so the phone can measure depth."
        depthFrames.get() < 8 -> "Move slowly. Point at walls, floor and ceiling from 1 to 3 metres."
        else -> "Scanning ${currentArea.name}. Step sideways as you go and cover every wall and corner."
    }

    private fun publish(now: Long, tracking: Boolean, message: String, warning: Boolean = false) {
        if (now - lastStatusMs < 200) return
        lastStatusMs = now
        _status.value = _status.value.copy(
            tracking = tracking,
            message = message,
            warning = warning,
            photos = keyframes.size,
            depthFrames = depthFrames.get(),
            surfaces = planeAreas.size,
            fill = volume.blockCount.toFloat() / volume.maxBlocks,
        )
    }

    /**
     * The map between two of ARCore's 2D coordinate systems as [a, b, c, d, e, f] with
     * `x' = a*x + b*y + c`, `y' = d*x + e*y + f`. Measured near the image centre, which
     * every coordinate system covers.
     */
    private fun affine(frame: Frame, from: Coordinates2d, to: Coordinates2d): FloatArray {
        val input = floatArrayOf(0.4f, 0.4f, 0.6f, 0.4f, 0.4f, 0.6f)
        val out = FloatArray(6)
        frame.transformCoordinates2d(from, input, to, out)
        val a = (out[2] - out[0]) / 0.2f
        val d = (out[3] - out[1]) / 0.2f
        val b = (out[4] - out[0]) / 0.2f
        val e = (out[5] - out[1]) / 0.2f
        return floatArrayOf(a, b, out[0] - 0.4f * a - 0.4f * b, d, e, out[1] - 0.4f * d - 0.4f * e)
    }

    private fun distance(a: FloatArray, b: FloatArray): Float {
        val dx = a[12] - b[12]; val dy = a[13] - b[13]; val dz = a[14] - b[14]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Angle in radians between the viewing directions of two poses. */
    private fun angleBetween(a: FloatArray, b: FloatArray): Float {
        val dot = a[8] * b[8] + a[9] * b[9] + a[10] * b[10]
        return acos(dot.coerceIn(-1f, 1f))
    }

    // ------------------------------------------------------------------ finishing

    /**
     * Turns what was captured into a saved scan and returns its id.
     * Blocks for several seconds on a large scan; call from a background thread.
     */
    fun finish(progress: (String) -> Unit): String {
        finishing = true
        progress("Collecting surfaces…")
        val rawPlanes = ArrayList<RawPlane>()
        synchronized(lock) {
            val s = session
            if (s != null) {
                for (plane in s.getAllTrackables(Plane::class.java)) {
                    if (plane.trackingState == TrackingState.STOPPED || plane.subsumedBy != null) continue
                    val facing = when (plane.type) {
                        Plane.Type.HORIZONTAL_UPWARD_FACING -> PlaneFacing.UP
                        Plane.Type.HORIZONTAL_DOWNWARD_FACING -> PlaneFacing.DOWN
                        else -> PlaneFacing.VERTICAL
                    }
                    val pose = FloatArray(16)
                    plane.centerPose.toMatrix(pose, 0)
                    val polygon = plane.polygon
                    val outline = FloatArray(polygon.remaining())
                    polygon.get(outline)
                    rawPlanes.add(RawPlane(facing, pose, outline, planeAreas[plane] ?: currentArea.id))
                }
                running = false
                try { s.pause() } catch (_: Exception) {}
            }
        }
        // Let the last depth frame and the last photo finish.
        integrator.submit {}.get()
        val recorded = writer.submit<Int> {
            val r = recorder
            recorder = null
            try { r?.close() } catch (_: Exception) {}
            r?.frameCount ?: 0
        }.get()

        progress("Building the 3D model…")
        var lastPercent = -1
        var mesh = volume.extractMesh { p ->
            val percent = (p * 100).toInt()
            if (percent != lastPercent) {
                lastPercent = percent
                progress("Building the 3D model… $percent%")
            }
        }
        progress("Tidying the model…")
        mesh = mesh.removeSmallComponents(MIN_PIECE_TRIANGLES).limitTriangles(settings.maxTriangles, config.mode.voxelSize * 1.5f)

        progress("Naming floors, walls and ceilings…")
        val areaList = synchronized(areas) { areas.toList() }
        val classified = PlaneClassifier.classify(rawPlanes, areaList)
        val savedKeyframes = synchronized(keyframes) { keyframes.toList() }

        progress("Saving…")
        val scene = ScanScene(
            id = scanId,
            name = config.name,
            createdAt = Instant.now().toString(),
            mode = config.mode.id,
            voxelSize = config.mode.voxelSize,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = BuildConfig.VERSION_NAME,
            areas = areaList,
            storeys = classified.storeys,
            planes = classified.planes,
            objects = classified.stairs,
            keyframes = savedKeyframes,
            mesh = MeshInfo("model.glb", mesh.vertexCount, mesh.triangleCount),
            bounds = mesh.bounds(),
            stats = SceneBuilder.stats(classified.planes, classified.stairs),
            capture = CaptureInfo(
                depthSource = "raw",
                depthFrames = depthFrames.get(),
                skippedFast = skippedFast,
                skippedUnplaced = skippedUnplaced,
                depthLagMs = if (lagCount > 0) (lagTotalMs / lagCount).toInt() else 0,
                usableDepth = seenPixels.get().let { if (it > 0) usedPixels.get().toFloat() / it else 0f },
                durationSeconds = ((SystemClock.elapsedRealtime() - startMs) / 1000).toInt(),
                recording = if (recorded > 0) ScanRecording.FILE_NAME else null,
            ),
        )
        if (recorded == 0) File(folder, ScanRecording.FILE_NAME).delete()
        Glb.write(File(folder, "model.glb"), mesh, scene)
        File(folder, ScanStore.SCENE_FILE).writeText(SceneJson.encodeToString(ScanScene.serializer(), scene))
        store.refresh()
        return scanId
    }

    /** Releases the camera and worker threads. Safe to call more than once; may take a moment. */
    fun close() {
        synchronized(lock) {
            running = false
            try { session?.close() } catch (_: Exception) {}
            session = null
        }
        integrator.shutdown()
        // Whatever is still queued gets written first, then the recording is closed.
        try {
            writer.execute {
                try { recorder?.close() } catch (_: Exception) {}
                recorder = null
            }
        } catch (_: Exception) {
            // Already shut down by an earlier close.
        }
        writer.shutdown()
    }

    /** Throws away an unfinished scan. */
    fun discard() {
        close()
        try { writer.awaitTermination(3, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        folder.deleteRecursively()
    }

    private companion object {
        /** Turning faster than this (degrees per second) blurs the picture and spoils the depth. */
        const val MAX_TURN_RATE = 30f
        /** Walking faster than this (metres per second) does the same. */
        const val MAX_SPEED = 0.6f
        /** Turning at least this fast (degrees per second) while travelling less than [PIVOT_SPEED] is turning on the spot. */
        const val PIVOT_TURN_RATE = 12f
        const val PIVOT_SPEED = 0.08f
        /** Depth pixels the phone is less sure of than this (0..255) are left out. */
        const val MIN_CONFIDENCE = 80
        /** After this long without a new depth image the person is told how to get one. */
        const val DEPTH_WAIT_MS = 2500L
        /** Loose pieces of the model smaller than this are depth noise. */
        const val MIN_PIECE_TRIANGLES = 150
        const val UNKNOWN_COLOUR = 0x808080
    }
}
