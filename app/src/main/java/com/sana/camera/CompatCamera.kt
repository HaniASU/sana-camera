package com.sana.camera

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Observer
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** Standalone CameraX session. Never bind it while the Camera2 session is active. */
class CompatCamera(
    private val activity: ComponentActivity,
    private val preview: PreviewView,
    private val listener: Listener
) {
    interface Listener {
        fun onReady(front: Boolean, canFlip: Boolean, modes: List<String>, selected: String)
        fun onSaved(uri: Uri)
        fun onFailure(message: String, fatal: Boolean)
    }

    private val app = activity.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var camera: Camera? = null
    private var shot: ImageCapture? = null
    private var release: (() -> Unit)? = null
    private var busy = false
    private var front = false
    private var mode = JPEG

    fun stop() {
        generation++
        main.removeCallbacksAndMessages(null)
        camera = null
        shot = null
        busy = false
        release?.invoke()
        release = null
    }

    private fun fail(message: String) {
        stop()
        listener.onFailure(message, true)
    }

    fun start(front: Boolean, mode: String) {
        stop()
        val token = generation
        this.mode = JPEG
        main.postDelayed({
            if (token != generation) return@postDelayed
            if (this.mode != JPEG) start(front, JPEG) else fail("CameraX startup timed out")
        }, 12_000L)
        val future = try {
            ProcessCameraProvider.getInstance(app)
        } catch (error: Exception) {
            return fail(error.message ?: "CameraX unavailable")
        }
        future.addListener({
            if (token != generation) return@addListener
            val provider = try {
                future.get()
            } catch (error: Exception) {
                return@addListener fail(error.message ?: "CameraX unavailable")
            }
            val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
            val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
            if (!hasFront && !hasBack) return@addListener fail("No available camera")
            this.front = hasFront && (front || !hasBack)
            val base = if (this.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            var resolved = false
            fun resolve(manager: ExtensionsManager?) {
                if (token != generation || resolved) return
                resolved = true
                val options = linkedMapOf(JPEG to base)
                if (manager != null) {
                    for ((label, id) in listOf("HDR" to ExtensionMode.HDR, "Night" to ExtensionMode.NIGHT)) {
                        runCatching {
                            if (manager.isExtensionAvailable(base, id)) {
                                options[label] = manager.getExtensionEnabledCameraSelector(base, id)
                            }
                        }
                    }
                }
                bind(provider, options, mode, hasBack && hasFront)
            }
            // A broken vendor extension must never block standard JPEG capture.
            main.postDelayed({ resolve(null) }, 2_000L)
            try {
                val extensions = ExtensionsManager.getInstanceAsync(app, provider)
                extensions.addListener({ resolve(runCatching { extensions.get() }.getOrNull()) }, app.mainExecutor)
            } catch (_: Exception) {
                resolve(null)
            } catch (_: LinkageError) {
                resolve(null)
            }
        }, app.mainExecutor)
    }

    private fun bind(
        provider: ProcessCameraProvider,
        options: Map<String, CameraSelector>,
        requested: String,
        canFlip: Boolean
    ) {
        val token = generation
        mode = requested.takeIf { it in options } ?: JPEG
        val live = Preview.Builder().build()
        val capture = ImageCapture.Builder().setJpegQuality(95).build()
        val bound = try {
            live.setSurfaceProvider(preview.surfaceProvider)
            provider.bindToLifecycle(activity, options.getValue(mode), live, capture)
        } catch (error: Exception) {
            runCatching { provider.unbind(live, capture) }
            if (mode != JPEG) {
                bind(provider, options - mode, JPEG, canFlip)
            } else {
                fail(error.message ?: "Cannot bind camera")
            }
            return
        }
        val state = bound.cameraInfo.cameraState
        var opened = false
        val observer = Observer<CameraState> { current ->
            if (generation != token) return@Observer
            if (current.error?.type == CameraState.ErrorType.CRITICAL) {
                if (mode != JPEG) start(front, JPEG) else fail("CameraX error ${current.error?.code}")
            } else if (current.type == CameraState.Type.OPEN && !opened) {
                opened = true
                main.removeCallbacksAndMessages(null)
                camera = bound
                shot = capture
                listener.onReady(front, canFlip, options.keys.toList(), mode)
            }
        }
        release = {
            state.removeObserver(observer)
            runCatching { provider.unbind(live, capture) }
        }
        state.observe(activity, observer)
    }

    /** Coordinates are pixels relative to the PreviewView. */
    fun focus(x: Float, y: Float) {
        val bound = camera ?: return
        val point = preview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point).build()
        if (bound.cameraInfo.isFocusMeteringSupported(action)) {
            bound.cameraControl.startFocusAndMetering(action)
        }
    }

    fun capture(rotation: Int) {
        val active = shot ?: return listener.onFailure("Camera not ready", false)
        if (busy) return
        busy = true
        val token = generation
        val file = File(app.cacheDir, "sana-${UUID.randomUUID()}.jpg")
        fun finish(uri: Uri?, message: String?, retryStandard: Boolean) {
            file.delete()
            main.post {
                if (generation != token) return@post
                busy = false
                if (uri != null) {
                    listener.onSaved(uri)
                } else {
                    listener.onFailure(message ?: "Capture failed", false)
                    if (retryStandard && mode != JPEG && generation == token) start(front, JPEG)
                }
            }
        }
        try {
            active.targetRotation = rotation
            val options = ImageCapture.OutputFileOptions.Builder(file).build()
            active.takePicture(options, io, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    try {
                        // Keep the camera's JPEG and EXIF intact, even if the view has since stopped.
                        val uri = GalleryStore.save(app) { out ->
                            file.inputStream().use { it.copyTo(out, 64 * 1024) }
                        }
                        finish(uri, null, false)
                    } catch (error: Exception) {
                        finish(null, error.message, false)
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    finish(null, exception.message, true)
                }
            })
        } catch (error: Exception) {
            finish(null, error.message, true)
        }
    }

    private companion object {
        const val JPEG = "JPEG"
        val io = Executors.newSingleThreadExecutor()
    }
}
