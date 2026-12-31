package com.sana.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import java.util.IdentityHashMap
import java.util.concurrent.Executor
import kotlin.math.abs

class CameraEngine(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onReady(info: Info)
        /** On the camera thread. Close each image and call frameClosed for each in finally. */
        fun onFrame(images: List<Image>, rotation: Int, stats: String)
        fun onRaw(image: Image, characteristics: C, result: TotalCaptureResult, rotation: Int, stats: String)
        fun onError(message: String, fatal: Boolean)
        fun onFocus(locked: Boolean)
    }

    data class Info(
        val id: String, val isFront: Boolean, val preview: Size, val still: Size,
        val rotation: Int, val yuv: Boolean, val minEv: Int, val maxEv: Int,
        val evStep: Float, val report: String, val canFocus: Boolean, val canLock: Boolean,
        val canSwitch: Boolean, val raw: Boolean, val canRaw: Boolean
    )

    private val main = Handler(Looper.getMainLooper())
    private var worker: Handler? = null
    @Volatile private var current: Run? = null

    // ImageReader.close() also invalidates images already acquired by a processing thread.
    // Retire the reader on stop/switch and defer close until the last owner returns its image.
    private class Output(val reader: ImageReader) {
        var retired = false
        var inUse = 0
    }
    private val held = IdentityHashMap<Image, Output>()

    fun frameClosed(image: Image) {
        val release = synchronized(held) {
            val out = held.remove(image) ?: return
            out.inUse--
            out.reader.takeIf { out.retired && out.inUse == 0 }
        }
        release?.close()
    }

    fun start(texture: SurfaceTexture, front: Boolean, displayDegrees: Int, forceJpeg: Boolean, burst: Boolean = false, raw: Boolean = false) {
        stop()
        val handler = worker ?: Handler(HandlerThread("SanaCamera").apply { start() }.looper)
            .also { worker = it }
        val run = Run(handler, texture, front, displayDegrees, forceJpeg, burst, raw)
        current = run
        handler.post { if (current === run) run.open() }
    }

    fun stop() {
        val run = current ?: return
        current = null
        run.handler.post {
            run.close()
            main.post {
                if (current == null && worker === run.handler) {
                    worker = null
                    run.handler.looper.quitSafely()
                }
            }
        }
    }

    private fun dispatch(action: Run.() -> Unit) {
        val run = current ?: return
        run.handler.post { if (run.live) run.action() }
    }

    fun capture(burst: Boolean = false) = dispatch { shoot(burst) }
    fun setExposure(index: Int) = dispatch { exposure(index) }
    fun focus(x: Float, y: Float) = dispatch { tap(x, y) }
    fun setLock(enabled: Boolean) = dispatch { lock(enabled) }

    private class Shot(val count: Int, val started: Long = SystemClock.elapsedRealtime()) {
        val images = mutableListOf<Image>()
        val results = mutableListOf<TotalCaptureResult>()
    }

    private inner class Run(
        val handler: Handler, val texture: SurfaceTexture, val front: Boolean,
        val display: Int, val forceJpeg: Boolean, val burstMode: Boolean, val rawRequested: Boolean
    ) {
        private lateinit var chars: C
        private lateinit var streams: StreamConfigurationMap
        private lateinit var id: String
        private lateinit var info: Info
        private var switchable = false
        private var rawRejected = false
        private val rawSize: Size? by lazy {
            runCatching {
                require(C.REQUEST_AVAILABLE_CAPABILITIES_RAW in (chars[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()))
                require((chars[C.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: -1) in 0..3)
                val white = requireNotNull(chars[C.SENSOR_INFO_WHITE_LEVEL])
                val black = requireNotNull(chars[C.SENSOR_BLACK_LEVEL_PATTERN])
                require(white in 1..65535 && (0..3).all { black.getOffsetForIndex(it % 2, it / 2) in 0 until white })
                require(chars[C.SENSOR_COLOR_TRANSFORM1] != null && chars[C.SENSOR_REFERENCE_ILLUMINANT1] != null)
                val sizes = streams.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty().filter {
                    it.width > 0 && it.height > 0 && it.area <= 12_600_000L
                }
                pickStill(sizes, false, false)
            }.getOrNull()
        }
        private var closed = false
        val live get() = current === this && !closed
        private var device: CameraDevice? = null
        private var session: CameraCaptureSession? = null
        private var preview: Surface? = null
        private var output: Output? = null
        private var ready = false
        private var failures = 0
        private var ev = 0
        private var locked = false
        private var focusRegion: MeteringRectangle? = null
        private var focusStart = Long.MAX_VALUE
        private var shot: Shot? = null
        private var edge: Int? = null
        private var nr: Int? = null
        private var afMode: Int? = null
        private val openTimeout = Runnable { if (live) error("Camera opening timed out.") }
        private val setupTimeout = Runnable { if (live) retryConfig("Preview timed out.") }
        private val captureTimeout = Runnable {
            if (live && shot != null) {
                failedShot("Capture timed out.", retryControls = false)
            }
        }

        private fun ui(action: () -> Unit) {
            main.post { if (current === this) action() }
        }

        private fun error(message: String, fatal: Boolean = true) {
            if (!live) return
            if (fatal) close()
            ui {
                if (fatal) stop()
                listener.onError(message, fatal)
            }
        }

        @SuppressLint("MissingPermission")
        fun open() {
            try {
                val manager = requireNotNull(context.getSystemService(CameraManager::class.java))
                val cameras = manager.cameraIdList.mapNotNull { name ->
                    runCatching { name to manager.getCameraCharacteristics(name) }.getOrNull()
                }.filter {
                    val caps = it.second[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()
                    C.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in caps &&
                        it.second[C.SCALER_STREAM_CONFIGURATION_MAP] != null
                }
                val facing = if (front) C.LENS_FACING_FRONT else C.LENS_FACING_BACK
                val choice = cameras.firstOrNull { it.second[C.LENS_FACING] == facing }
                    ?: cameras.firstOrNull() ?: return error("No usable camera found.")
                id = choice.first
                chars = choice.second
                switchable = cameras.any { it.second[C.LENS_FACING] == C.LENS_FACING_BACK } &&
                    cameras.any { it.second[C.LENS_FACING] == C.LENS_FACING_FRONT }
                streams = requireNotNull(chars[C.SCALER_STREAM_CONFIGURATION_MAP])
                val af = chars[C.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()
                afMode = listOf(Q.CONTROL_AF_MODE_CONTINUOUS_PICTURE, Q.CONTROL_AF_MODE_AUTO)
                    .firstOrNull { it in af }
                val keys = chars.availableCaptureRequestKeys
                if (Q.EDGE_MODE in keys) {
                    val modes = chars[C.EDGE_AVAILABLE_EDGE_MODES] ?: intArrayOf()
                    edge = listOf(Q.EDGE_MODE_OFF, Q.EDGE_MODE_FAST).firstOrNull { it in modes }
                }
                if (Q.NOISE_REDUCTION_MODE in keys) {
                    val modes = chars[C.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES] ?: intArrayOf()
                    nr = listOf(Q.NOISE_REDUCTION_MODE_MINIMAL, Q.NOISE_REDUCTION_MODE_OFF,
                        Q.NOISE_REDUCTION_MODE_FAST).firstOrNull { it in modes }
                }
                handler.postDelayed(openTimeout, 8000)
                // A late onOpened still needs to close its device if the worker has already quit.
                val executor = Executor { task -> if (!handler.post(task)) task.run() }
                manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        handler.removeCallbacks(openTimeout)
                        if (!live) return camera.close()
                        device = camera
                        configure(!forceJpeg)
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        error("Camera disconnected.")
                    }
                    override fun onError(camera: CameraDevice, code: Int) {
                        camera.close()
                        error("Camera unavailable (code $code).")
                    }
                })
            } catch (_: SecurityException) {
                error("Camera permission required.")
            } catch (_: CameraAccessException) {
                error("Camera is busy or unavailable.")
            } catch (_: RuntimeException) {
                error("Could not open camera.")
            }
        }

        private fun profile(yuv: Boolean): Info {
            val canRaw = rawSize != null && !rawRejected
            val raw = rawRequested && canRaw && yuv
            val format = if (raw) ImageFormat.RAW_SENSOR else if (yuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
            val still = if (raw) requireNotNull(rawSize)
                else pickStill(streams.getOutputSizes(format).orEmpty().toList(), yuv, burstMode)
            val preview = pickPreview(streams.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList(), still)
            val isFront = chars[C.LENS_FACING] == C.LENS_FACING_FRONT
            val rotation = ((chars[C.SENSOR_ORIENTATION] ?: 0) + (if (isFront) display else -display) + 360) % 360
            val evRange = chars[C.CONTROL_AE_COMPENSATION_RANGE]
            val caps = chars[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()
            val level = when (chars[C.INFO_SUPPORTED_HARDWARE_LEVEL]) {
                C.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                C.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                C.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                C.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                else -> "External / unknown"
            }
            val burst = C.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in caps
            val manual = C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
            val reprocess = C.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING in caps
            val lock = chars[C.CONTROL_AE_LOCK_AVAILABLE] == true
            val focus = (chars[C.CONTROL_MAX_REGIONS_AF] ?: 0) > 0 &&
                Q.CONTROL_AF_MODE_AUTO in (chars[C.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()) &&
                chars[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE] != null
            val path = if (raw) "RAW_SENSOR" else if (yuv) "YUV" else "JPEG"
            val minFrame = runCatching { streams.getOutputMinFrameDuration(format, still) }.getOrNull()
            val stall = runCatching { streams.getOutputStallDuration(format, still) }.getOrNull()
            val report = buildString {
                appendLine("Camera $id · $level · $path $still · preview $preview")
                appendLine("RAW eligible $canRaw · burst $burst · manual sensor $manual")
                if (rawRequested && !raw) appendLine("RAW unavailable · using $path")
                appendLine("PRIVATE reprocess $reprocess · tap AF $focus · AE lock $lock")
                appendLine("Advertised min frame ${ms(minFrame?.takeIf { it > 0 })} · stall ${ms(stall)}")
                if (raw) append("Single-frame sensor DNG")
                else if (yuv) append("Requested EDGE ${mode(edge)} · NR ${mode(nr, true)}")
                else append("JPEG 97 · device processing")
            }
            return Info(id, isFront, preview, still, rotation, yuv && !raw, evRange?.lower ?: 0,
                evRange?.upper ?: 0, chars[C.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f,
                report, focus, lock, switchable, raw, canRaw)
        }

        @Suppress("DEPRECATION")
        private fun configure(yuv: Boolean) {
            releaseSession()
            try {
                info = profile(yuv)
                texture.setDefaultBufferSize(info.preview.width, info.preview.height)
                val screen = Surface(texture).also { preview = it }
                val format = if (info.raw) ImageFormat.RAW_SENSOR else if (yuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
                val capacity = if (burstMode && info.yuv && info.still.area <= 6_000_000L) 4 else 2
                val reader = ImageReader.newInstance(info.still.width, info.still.height, format, capacity)
                output = Output(reader)
                reader.setOnImageAvailableListener({ source -> receive(source) }, handler)
                handler.postDelayed(setupTimeout, 6000)
                requireNotNull(device).createCaptureSession(listOf(screen, reader.surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (!live || output?.reader !== reader) return s.close()
                            session = s
                            repeatPreview()
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            s.close()
                            if (live && output?.reader === reader) retryConfig("Unsupported camera session.")
                        }
                    }, handler)
            } catch (_: Exception) {
                if (yuv && rawRequested && !rawRejected && rawSize != null) {
                    rawRejected = true
                    configure(true)
                } else if (yuv) configure(false) else error("No compatible output format.")
            }
        }

        private fun retryConfig(message: String) {
            if (info.raw && !ready) {
                rawRejected = true
                configure(true)
            } else if (info.yuv && !ready) configure(false) else error(message)
        }

        private fun request(still: Boolean, trigger: Int? = null): Q {
            val template = if (still) CameraDevice.TEMPLATE_STILL_CAPTURE else CameraDevice.TEMPLATE_PREVIEW
            return requireNotNull(device).createCaptureRequest(template).apply {
                addTarget(if (still) requireNotNull(output).reader.surface else requireNotNull(preview))
                if (info.minEv != info.maxEv) set(Q.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
                val freeze = still && shot?.count == 3
                if (info.canLock) set(Q.CONTROL_AE_LOCK, locked || freeze)
                if (freeze && chars[C.CONTROL_AWB_LOCK_AVAILABLE] == true) set(Q.CONTROL_AWB_LOCK, true)
                afMode?.let { set(Q.CONTROL_AF_MODE, it) }
                focusRegion?.let {
                    set(Q.CONTROL_AF_MODE, Q.CONTROL_AF_MODE_AUTO)
                    set(Q.CONTROL_AF_REGIONS, arrayOf(it))
                    if ((chars[C.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) set(Q.CONTROL_AE_REGIONS, arrayOf(it))
                }
                trigger?.let { set(Q.CONTROL_AF_TRIGGER, it) }
                if (still && info.yuv) {
                    edge?.let { set(Q.EDGE_MODE, it) }
                    nr?.let { set(Q.NOISE_REDUCTION_MODE, it) }
                } else if (still && !info.raw) {
                    set(Q.JPEG_ORIENTATION, 0)
                    set(Q.JPEG_QUALITY, 97.toByte())
                }
            }.build()
        }

        private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: Q, result: TotalCaptureResult) {
                if (!live || session !== s) return
                failures = 0
                if (!ready) {
                    ready = true
                    handler.removeCallbacks(setupTimeout)
                    val profile = info
                    ui { listener.onReady(profile) }
                }
                if (result.frameNumber < focusStart) return
                when (result[R.CONTROL_AF_STATE]) {
                    R.CONTROL_AF_STATE_FOCUSED_LOCKED -> focusDone(true)
                    R.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> focusDone(false)
                }
            }

            override fun onCaptureFailed(s: CameraCaptureSession, request: Q, failure: CaptureFailure) {
                if (live && session === s && ++failures >= 4) retryConfig("Preview failed.")
            }
        }

        private fun repeatPreview() {
            try {
                session?.setRepeatingRequest(request(false), previewCallback, handler)
            } catch (_: Exception) {
                retryConfig("Preview unavailable.")
            }
        }

        fun exposure(index: Int) {
            if (!ready) return
            ev = index.coerceIn(info.minEv, info.maxEv)
            repeatPreview()
        }

        fun lock(enabled: Boolean) {
            if (!ready || !info.canLock) return
            locked = enabled
            repeatPreview()
        }

        private val focusTimeout = Runnable { if (live) focusDone(false) }
        private val resetFocus = Runnable {
            if (live && ready) {
                runCatching { session?.capture(request(false, Q.CONTROL_AF_TRIGGER_CANCEL), null, handler) }
                focusRegion = null
                repeatPreview()
            }
        }

        private fun focusDone(success: Boolean) {
            handler.removeCallbacks(focusTimeout)
            focusStart = Long.MAX_VALUE
            ui { listener.onFocus(success) }
            handler.postDelayed(resetFocus, if (success) 3000 else 300)
        }

        fun tap(x: Float, y: Float) {
            if (!ready || !info.canFocus || !x.isFinite() || !y.isFinite()) return
            val rect = chars[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return
            val side = (minOf(rect.width(), rect.height()) / 8).coerceAtLeast(1)
            val left = (rect.left + rect.width() * x - side / 2).toInt().coerceIn(rect.left, rect.right - side)
            val top = (rect.top + rect.height() * y - side / 2).toInt().coerceIn(rect.top, rect.bottom - side)
            handler.removeCallbacks(resetFocus)
            handler.removeCallbacks(focusTimeout)
            focusStart = Long.MAX_VALUE
            val region = MeteringRectangle(Rect(left, top, left + side, top + side), 1000)
            focusRegion = region
            try {
                session?.capture(request(false, Q.CONTROL_AF_TRIGGER_CANCEL), null, handler)
                repeatPreview()
                if (!live) return
                session?.capture(request(false, Q.CONTROL_AF_TRIGGER_START),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureStarted(s: CameraCaptureSession, r: Q, timestamp: Long, frame: Long) {
                            if (live && session === s && focusRegion === region) focusStart = frame
                        }
                    }, handler)
                handler.postDelayed(focusTimeout, 2500)
            } catch (_: Exception) {
                focusDone(false)
            }
        }

        fun shoot(burst: Boolean = false) {
            val out = output
            val count = if (burst && burstMode && out?.reader?.maxImages == 4) 3 else 1
            if (!ready || shot != null || out == null || synchronized(held) { out.inUse + count > out.reader.maxImages }) {
                return error("Camera is busy.", false)
            }
            val job = Shot(count)
            shot = job
            handler.postDelayed(captureTimeout, if (count == 3) 3500L else 6500L)
            try {
                val callback = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, request: Q, result: TotalCaptureResult) {
                        if (!live || shot !== job) return
                        job.results.add(result)
                        deliver(job)
                    }
                    override fun onCaptureFailed(s: CameraCaptureSession, request: Q, failure: CaptureFailure) {
                        if (live && shot === job) failedShot("Camera rejected capture.")
                    }
                    override fun onCaptureSequenceAborted(s: CameraCaptureSession, sequenceId: Int) {
                        if (live && shot === job) failedShot("Capture aborted.")
                    }
                }
                val active = requireNotNull(session)
                if (count == 3) active.captureBurst(List(count) { request(true) }, callback, handler)
                else active.capture(request(true), callback, handler)
            } catch (_: Exception) {
                failedShot("Could not capture photo.")
            }
        }

        private fun failedShot(message: String, retryControls: Boolean = true) {
            val job = shot ?: return
            if (job.count == 3) {
                deliver(job, partial = true)
                if (shot !== job) return
                clearShot()
                shoot(false)
                return
            }
            clearShot()
            if (retryControls && info.yuv && (edge != null || nr != null)) {
                // Some HALs advertise controls they cannot apply to a full-resolution capture.
                edge = null
                nr = null
                shoot()
            } else {
                error(message, false)
            }
        }

        private fun receive(reader: ImageReader) {
            if (!live || output?.reader !== reader) return
            val image = try {
                reader.acquireNextImage() ?: return
            } catch (_: RuntimeException) {
                if (shot != null) failedShot("Camera buffer unavailable.")
                return
            }
            val job = shot ?: return image.close()
            job.images.add(image)
            deliver(job)
        }

        private fun deliver(job: Shot, partial: Boolean = false) {
            val out = output ?: return
            // ImageReader and metadata arrive independently. Never mix frames from different shots.
            val remaining = job.images.toMutableList()
            val pairs = job.results.sortedBy { it.frameNumber }.mapNotNull { result ->
                val stamp = result[R.SENSOR_TIMESTAMP] ?: 0L
                val image = remaining.firstOrNull { stamp == it.timestamp }
                    ?: remaining.firstOrNull { stamp <= 0L || it.timestamp <= 0L }
                    ?: return@mapNotNull null
                remaining.remove(image)
                image to result
            }
            if (job.results.size >= job.count) {
                remaining.forEach { job.images.remove(it); it.close() }
            }
            val needed = if (partial) 1 else job.count
            if (pairs.size < needed) return
            val images = pairs.take(needed).map { it.first }
            val result = pairs.first().second
            val elapsed = SystemClock.elapsedRealtime() - job.started
            val stats = buildString {
                append("${if (info.raw) "RAW" else if (info.yuv) "YUV" else "JPEG"} ${info.still} · $elapsed ms")
                if (images.size > 1) append(" · span ${ms(images.last().timestamp - images.first().timestamp)}")
                append(" · ISO ${result[R.SENSOR_SENSITIVITY] ?: "?"} · ${ms(result[R.SENSOR_EXPOSURE_TIME])}")
                append(" · EDGE ${mode(result[R.EDGE_MODE])} · NR ${mode(result[R.NOISE_REDUCTION_MODE], true)}")
            }
            job.images.removeAll(images)
            clearShot()
            synchronized(held) {
                out.inUse += images.size
                images.forEach { held[it] = out }
            }
            try {
                if (info.raw) listener.onRaw(images.single(), chars, result, info.rotation, stats)
                else listener.onFrame(images, info.rotation, stats)
            } catch (_: Exception) {
                images.forEach { it.close(); frameClosed(it) }
                error("Could not queue photo.", false)
            }
        }

        private fun clearShot() {
            handler.removeCallbacks(captureTimeout)
            shot?.images?.forEach { it.close() }
            shot = null
        }

        private fun releaseSession() {
            handler.removeCallbacks(setupTimeout)
            handler.removeCallbacks(focusTimeout)
            handler.removeCallbacks(resetFocus)
            ready = false
            failures = 0
            clearShot()
            runCatching { session?.close() }
            session = null
            preview?.release()
            preview = null
            output?.let { out ->
                out.reader.setOnImageAvailableListener(null, null)
                if (synchronized(held) { out.retired = true; out.inUse == 0 }) out.reader.close()
            }
            output = null
        }

        fun close() {
            if (closed) return
            closed = true
            handler.removeCallbacks(openTimeout)
            releaseSession()
            runCatching { device?.close() }
            device = null
        }
    }

    private fun ms(ns: Long?) = if (ns == null) "?" else "${ns / 100_000 / 10.0} ms"
    private fun mode(value: Int?, noise: Boolean = false): String = when (value) {
        0 -> "OFF"
        1 -> "FAST"
        2 -> "HQ"
        3 -> if (noise) "MINIMAL" else "ZSL"
        4 -> "ZSL"
        else -> "—"
    }
    private val Size.area get() = width.toLong() * height
    private val Size.aspect get() = width.toDouble() / height

    private fun pickStill(sizes: List<Size>, yuv: Boolean, burstMode: Boolean): Size {
        val all = sizes.filter { it.area <= 12_600_000L }
        val bounded = if (yuv && burstMode) all.filter { it.area <= 6_000_000L }.ifEmpty { all } else all
        // An oversized YUV-only configuration would also need a full CPU packing buffer.
        require(!yuv || bounded.isNotEmpty())
        if (bounded.isEmpty()) return sizes.minBy { it.area }
        val largest = bounded.maxBy { it.area }
        return bounded.filter { abs(it.aspect - 4.0 / 3) < 0.03 && it.area >= largest.area * 0.6 }
            .maxByOrNull { it.area } ?: largest
    }

    private fun pickPreview(sizes: List<Size>, still: Size): Size {
        val bounded = sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes }
        return bounded.minBy { abs(it.aspect - still.aspect) * 10_000 + abs(it.height - 1080) }
    }
}
