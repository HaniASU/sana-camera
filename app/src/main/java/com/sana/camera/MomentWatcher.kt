package com.sana.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlin.math.abs

/** Main-thread controller. The detector owns each preview snapshot until its task completes. */
internal class MomentWatcher(
    private val context: Context,
    private val hint: (String) -> Unit,
    private val trigger: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var detector: FaceDetector? = null
    private var source: (() -> Bitmap?)? = null
    val active: Boolean get() = source != null
    private var closed = false
    private var busy = false
    private var generation = 0L
    private var deadline = 0L
    private var anchor: Rect? = null
    private var subject: Int? = null
    private var previous = 0L
    private var hits = 0
    private val sample = Runnable { inspect() }

    fun start(frame: () -> Bitmap?) {
        if (closed) return
        stop()
        source = frame
        deadline = SystemClock.elapsedRealtime() + 22_000L
        main.postDelayed({ if (active) timeout() }, 22_000L)
        main.post(sample)
        reset("Look at the camera and smile")
    }

    fun stop() {
        generation++
        main.removeCallbacksAndMessages(null)
        source = null
        reset("")
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        detector?.close()
        detector = null
    }

    private fun reset(message: String) {
        anchor = null
        hits = 0
        hint(message)
    }

    private fun timeout() {
        stop()
        hint("Time’s up. No photo taken.")
    }

    private fun inspect() {
        val frame = source ?: return
        val at = SystemClock.elapsedRealtime()
        if (at >= deadline) return timeout()
        // A previous session may still be processing after stop() followed by start().
        if (busy) {
            main.postDelayed(sample, 150L)
            return
        }
        val token = generation
        val bitmap = try { frame() } catch (_: RuntimeException) { null }
        if (bitmap == null) {
            reset("Waiting for the camera")
            main.postDelayed(sample, 240L)
            return
        }
        val width = bitmap.width
        val height = bitmap.height
        busy = true
        try {
            val client = detector ?: FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)

                    .build()
            ).also { detector = it }
            client.process(InputImage.fromBitmap(bitmap, 0))
                .addOnCompleteListener(context.mainExecutor) { task ->
                    bitmap.recycle()
                    busy = false
                    if (generation != token || !active) return@addOnCompleteListener
                    val now = SystemClock.elapsedRealtime()
                    when {
                        now >= deadline -> timeout()
                        !task.isSuccessful -> unavailable()
                        now - at > 4500L -> reset("Hold steady")
                        else -> assess(task.result.orEmpty(), width, height, at)
                    }
                    if (generation == token && active) main.postDelayed(sample, 140L)
                }
        } catch (_: RuntimeException) {
            bitmap.recycle()
            busy = false
            unavailable()
        }
    }

    private fun unavailable() {
        stop()
        hint("Face detection unavailable")
    }

    private fun assess(faces: List<Face>, width: Int, height: Int, at: Long) {
        val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            ?: return reset("Bring your face into view")
        val box = face.boundingBox
        if (box.width() < 72 || box.height() < 72)
            return reset("Move a little closer")
        if (box.left < 0 || box.top < 0 || box.right > width || box.bottom > height ||
            abs(face.headEulerAngleY) > 18f || abs(face.headEulerAngleX) > 20f)
            return reset("Face the camera fully")
        if ((face.leftEyeOpenProbability ?: 0f) < 0.7f || (face.rightEyeOpenProbability ?: 0f) < 0.7f)
            return reset("Look at the camera with both eyes open")
        if ((face.smilingProbability ?: 0f) < 0.7f)
            return reset("Smile")

        val base = anchor
        if (base == null || subject != face.trackingId || at - previous > 5100L ||
            abs(box.centerX() - base.centerX()) > base.width() * 0.08f ||
            abs(box.centerY() - base.centerY()) > base.height() * 0.08f ||
            abs(box.width() - base.width()) > base.width() * 0.12f ||
            abs(box.height() - base.height()) > base.height() * 0.12f) {
            anchor = Rect(box)
            subject = face.trackingId
            hits = 0
        }
        previous = at
        if (++hits >= 3) {
            stop()
            trigger()
        } else {
            hint("Hold steady…")
        }
    }
}
