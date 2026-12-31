package com.sana.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.Image
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.util.Log
import android.view.*
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity(), CameraEngine.Listener, CompatCamera.Listener,
    TextureView.SurfaceTextureListener {

    private lateinit var ui: Panel
    private lateinit var engine: CameraEngine
    private lateinit var backup: CompatCamera
    private lateinit var orientation: OrientationEventListener
    private lateinit var watcher: MomentWatcher
    private var magic = true
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { selected ->
        if (selected != null) openStudio(selected)
    }
    private val prefs by lazy { getSharedPreferences("controls", MODE_PRIVATE) }
    private val photos = Executors.newSingleThreadExecutor()
    private var resumed = false
    private var running = false
    private var ready = false
    private var front = false
    private var useX = false
    private var requested = "Auto"
    private var modeX = "JPEG"
    private var natural = true
    private var merge = false
    private var canFlip = false
    private var deviceDegrees = -1
    private var displayDegrees = 0
    private var info: CameraEngine.Info? = null
    private var uri: Uri? = null
    private var stats = ""
    private var count = 0
    private var maxPss = 0L
    private val times = mutableListOf<Long>()
    private data class Capture(val time:Long, val angle:Int, val natural:Boolean)
    @Volatile private var shot: Capture? = null
    // Main thread only. One packed job can overlap one incoming camera request.
    private var saving: Capture? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else needPermission()
    }
    private val permitted get() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui = Panel(this)
        magic = prefs.getBoolean("magic4",true)
        watcher = MomentWatcher(this, { hint ->
            ui.smartButtons(magic,watcher.active)
            if(hint.isEmpty()) {
                ui.badge.animate().cancel()
                ui.badge.visibility=View.GONE
            } else message(hint)
        }, { takePhoto() })
        ui.smartButtons(magic,false)
        engine = CameraEngine(applicationContext,this)
        backup = CompatCamera(this,ui.compat,this)
        orientation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(value:Int) {
                if (value == ORIENTATION_UNKNOWN) return
                val next = ((value + 45) / 90 * 90) % 360
                if (abs(value-next) < 35 || abs(value-next) > 325) deviceDegrees = next
            }
        }
        natural = prefs.getBoolean("natural",true)
        merge = prefs.getBoolean("merge",false)
        requested = prefs.getString("driver","Auto") ?: "Auto"
        front = savedInstanceState?.getBoolean("front") ?: false
        photos.execute { GalleryStore.cleanupPending(applicationContext) }
        setContentView(ui)
        bindButtons()
        ui.texture.surfaceTextureListener = this
        if (!permitted && !prefs.getBoolean("asked",false)) requestCamera()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("front",front)
        super.onSaveInstanceState(outState)
    }
    private fun requestCamera() {
        prefs.edit().putBoolean("asked",true).apply()
        permission.launch(Manifest.permission.CAMERA)
    }
    private fun needPermission() {
        ui.busy(false,false)
        ui.showNotice("Camera access is needed to take photos.\nTap here to allow access") {
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) requestCamera()
            else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))
        }
    }
    override fun onResume() {
        super.onResume()
        resumed = true
        if (orientation.canDetectOrientation()) orientation.enable()
        if (permitted) startCamera() else needPermission()
        photos.execute {
            val saved = GalleryStore.last(applicationContext)
            val picture = saved?.let { GalleryStore.thumbnail(applicationContext,it) }
            runOnUiThread { if (!isDestroyed) showPhoto(saved,picture) }
        }
        ui.post(tick)
    }
    override fun onPause() {
        resumed = false
        ui.removeCallbacks(tick)
        orientation.disable()
        stopCamera()
        super.onPause()
    }
    override fun onDestroy() {
        watcher.close()
        photos.shutdown()
        super.onDestroy()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (ready && !useX && ui.finder.levels && shot==null)
                runCatching { ui.finder.sample(ui.texture) }
            ui.postDelayed(this,550)
        }
    }
    private fun startCamera() {
        if (!resumed || running || !permitted) return
        useX = requested == "CameraX"
        ui.texture.visibility = if (useX) View.GONE else View.VISIBLE
        ui.compat.visibility = if (useX) View.VISIBLE else View.GONE
        ui.finder.levels = !useX && ui.levels.active
        ui.levels.isEnabled = !useX
        ui.levels.alpha = if (useX) .32f else 1f
        ui.busy(false,false)
        ui.lock.active = false
        ui.exposure.isEnabled = false
        ui.notice.isClickable = false
        ui.showNotice("Opening camera…")
        ui.modes.removeAllViews()
        displayDegrees = (ui.display?.rotation ?: 0) * 90
        if (useX) {
            running = true
            ui.aspect(.75,0)
            backup.start(front,modeX)
        } else {
            val texture = ui.texture.surfaceTexture ?: return
            running = true
            engine.start(texture,front,displayDegrees,requested == "JPEG",merge && requested=="Auto", requested=="RAW")
        }
    }
    private fun stopCamera() {
        watcher.stop()
        running = false
        ready = false
        info = null
        shot = null
        saving = null
        engine.stop()
        backup.stop()
        ui.busy(false,false)
    }
    private fun restart() {
        stopCamera()
        startCamera()
    }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture,w:Int,h:Int) {
        if (!useX) startCamera()
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture,w:Int,h:Int) {
        if (!useX && ready && (ui.display?.rotation ?: 0)*90 != displayDegrees) restart()
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (!useX) stopCamera()
        return true
    }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun opened(isFront:Boolean, flip:Boolean) {
        front = isFront
        canFlip = flip
        ready = true
        ui.notice.visibility = View.GONE
        ui.busy(shot==null,canFlip)
    }
    override fun onReady(info: CameraEngine.Info) {
        if (useX || !resumed) return
        this.info = info
        if (requested=="RAW" && !info.raw) {
            requested="Auto"
            merge = false
            prefs.edit().putString("driver","Auto").apply()
            toast("RAW unavailable on this lens. Using automatic capture")
        }
        opened(info.isFront,info.canSwitch)
        val previewRatio = info.preview.width.toDouble()/info.preview.height
        ui.aspect(if (info.rotation % 180 == 0) previewRatio else 1/previewRatio,displayDegrees)
        ui.evRow.visibility = if (info.minEv < info.maxEv || info.canLock) View.VISIBLE else View.GONE
        ui.exposure.min = info.minEv
        ui.exposure.max = info.maxEv
        ui.exposure.progress = 0
        ui.exposure.isEnabled = info.minEv < info.maxEv
        ui.lock.isEnabled = info.canLock
        ui.lock.alpha = if (info.canLock) 1f else .32f
        updateEv(0)
        showStyles()
        if (!info.yuv && requested=="Auto") message("Using JPEG fallback")
    }
    private fun showStyles() {
        if (info?.yuv != true) {
            val label = if (info?.raw==true) "RAW · DNG" else "JPEG"
            ui.choices(listOf(label),label) {}
            return
        }
        ui.choices(listOf("Natural","Merge","Neutral"),if (merge) "Merge" else if (natural) "Natural" else "Neutral") {
            if (shot == null && saving == null) {
                val previous = merge
                merge = it=="Merge"
                natural = it!="Neutral"
                prefs.edit().putBoolean("natural",natural).putBoolean("merge",merge).apply()
                if (previous != merge) restart() else showStyles()
            }
        }
    }
    override fun onReady(front:Boolean,canFlip:Boolean,modes:List<String>,selected:String) {
        if (!useX || !resumed) return
        modeX = selected
        opened(front,canFlip)
        ui.evRow.visibility = View.GONE
        ui.choices(modes,selected) {
            if (shot == null) { modeX = it; restart() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindButtons() {
        ui.importPhoto.setOnClickListener {
            if (shot == null && saving == null) {
                watcher.stop()
                pickPhoto.launch("image/*")
            }
        }
        ui.magic.setOnClickListener {
            if (shot!=null || saving!=null) return@setOnClickListener
            magic=!magic
            prefs.edit().putBoolean("magic4",magic).apply()
            ui.smartButtons(magic,watcher.active)
            message(if(magic) "3 looks after capture"
                else "Save directly")
        }
        ui.moment.setOnClickListener {
            if(watcher.active) { watcher.stop(); return@setOnClickListener }
            if(!ready || shot!=null || saving!=null) return@setOnClickListener
            watcher.start {
                if(!resumed || !ready) null
                else if(useX) ui.compat.bitmap?.let { frame ->
                    val w=frame.width.coerceAtMost(420)
                    val scaled=Bitmap.createScaledBitmap(frame,w,(w*frame.height/frame.width).coerceAtLeast(1),true)
                    if(scaled!==frame) frame.recycle()
                    scaled
                } else if(ui.texture.isAvailable && ui.texture.width>0)
                    ui.texture.getBitmap(420,(420*ui.texture.height/ui.texture.width).coerceIn(160,800))
                else null
            }
            ui.smartButtons(magic,watcher.active)
        }
        ui.grid.active = prefs.getBoolean("grid",false)
        ui.finder.grid = ui.grid.active
        ui.grid.setOnClickListener {
            ui.grid.active = !ui.grid.active
            ui.finder.grid = ui.grid.active
            prefs.edit().putBoolean("grid",ui.grid.active).apply()
        }
        ui.levels.active = prefs.getBoolean("levels",false)
        ui.levels.setOnClickListener {
            ui.levels.active = !ui.levels.active
            ui.finder.levels = ui.levels.active
            prefs.edit().putBoolean("levels",ui.levels.active).apply()
        }
        ui.flip.setOnClickListener {
            if (shot == null && ready && canFlip) { front = !front; restart() }
        }
        ui.last.setOnClickListener {
            if (shot!=null || saving!=null) return@setOnClickListener
            val latest=uri
            if(latest==null) pickPhoto.launch("image/*") else openStudio(latest)
        }
        ui.last.setOnLongClickListener { openPhoto(); true }
        ui.settings.setOnClickListener { if (shot == null) { watcher.stop(); settings() } }
        ui.shutter.setOnClickListener { takePhoto() }
        ui.lock.setOnClickListener {
            if (info?.canLock == true) {
                ui.lock.active = !ui.lock.active
                engine.setLock(ui.lock.active)
                ui.exposure.isEnabled = !ui.lock.active && ui.exposure.min < ui.exposure.max
                message(if (ui.lock.active) "Exposure locked" else "Auto exposure")
            }
        }
        ui.ev.setOnClickListener { if (ui.exposure.isEnabled) { ui.exposure.progress = 0; engine.setExposure(0) } }
        ui.exposure.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar:SeekBar,value:Int,user:Boolean) {
                updateEv(value)
                if (user) engine.setExposure(value)
            }
            override fun onStartTrackingTouch(bar:SeekBar) = Unit
            override fun onStopTrackingTouch(bar:SeekBar) = Unit
        })
        ui.finder.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP && ready && shot==null) {
                val x = event.x
                val y = event.y
                if (useX) {
                    backup.focus(x,y)
                    ui.finder.focusAt(x,y)
                } else info?.let { lens ->
                    if (lens.canFocus) {
                        val point = Geometry.sensorPoint(x/view.width,y/view.height,lens.rotation,lens.isFront)
                        engine.focus(point.first,point.second)
                        ui.finder.focusAt(x,y)
                    } else message("Tap focus unavailable on this lens")
                }
                view.performClick()
            }
            true
        }
    }
    override fun onFocus(locked: Boolean) { ui.finder.focused(locked) }
    override fun onRaw(image: Image, characteristics: android.hardware.camera2.CameraCharacteristics,
                       result: android.hardware.camera2.TotalCaptureResult, rotation: Int, stats: String) {
        val pending = shot
        if (pending == null) { image.close(); engine.frameClosed(image); return }
        photos.execute {
            val saved = try {
                runCatching { RawPreview.save(applicationContext,image,characteristics,result,pending.angle) }
            } finally { image.close(); engine.frameClosed(image) }
            saved.fold({ output ->
                val kind = if (output.jpeg) "DNG + JPEG" else "DNG"
                finishSave(pending,output.uri,"$stats · $kind")
            }, { failure ->
                Log.e("Sana","DNG export failed",failure)
                runOnUiThread { if (shot===pending) onError("DNG export failed",false) }
            })
        }
    }
    private fun updateEv(index: Int) {
        val value = (info?.evStep ?: 0f)*index
        ui.ev.text = if (index==0) "0.0 EV" else String.format(Locale.US,"%+.1f EV",value)
    }
    private fun takePhoto() {
        if (!ready || shot!=null) return
        if(watcher.active) watcher.stop()
        ui.smartButtons(magic,false)
        val angle = info?.let { Geometry.photoAngle(it.rotation,displayDegrees,deviceDegrees,front) } ?: 0
        shot = Capture(SystemClock.elapsedRealtime(),angle,natural)
        ui.busy(false,false)
        ui.shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        ui.blink()
        if (useX) backup.capture(if (deviceDegrees < 0) displayDegrees/90 else ((360-deviceDegrees)%360)/90)
        else {
            val burst = merge && info?.yuv == true && canMerge()
            if (merge && info?.yuv == true && !burst)
                message("Single frame to reduce load")
            engine.capture(burst)
        }
    }
    private fun canMerge(): Boolean {
        val mem = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java)?.getMemoryInfo(mem) ?: return false
        val heat = getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0
        val runtime = Runtime.getRuntime()
        val room = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
        val size = info?.still ?: return false
        return !mem.lowMemory && mem.availMem > mem.threshold + 96L*1024*1024 &&
            room > 64L*1024*1024 && heat < PowerManager.THERMAL_STATUS_SEVERE &&
            size.width.toLong()*size.height <= 6_000_000L
    }
    override fun onFrame(images: List<Image>, rotation:Int, stats:String) {
        val pending = shot
        var released = false
        fun release() {
            if (released) return
            released = true
            images.forEach { it.close(); engine.frameClosed(it) }
        }
        if (pending == null) { release(); return }
        photos.execute {
            var path = ""
            val result = try {
                runCatching { GalleryStore.save(applicationContext) { stream ->
                    path = FrameProcessor.encode(images,pending.angle,pending.natural,stream) {
                        release()
                        if (images.size == 3 && !magic) runOnUiThread {
                            if (ready && shot === pending && saving == null && canMerge()) {
                                saving = pending
                                shot = null
                                ui.shutter.isEnabled = true
                            }
                        }
                    }
                } }
            } finally {
                release()
            }
            result.fold({ saved -> finishSave(pending,saved,"$stats · $path") },{ error ->
                Log.e("Sana","Encoding or saving failed",error)
                runOnUiThread {
                    if (saving === pending) {
                        saving = null
                        ui.busy(ready && shot==null,canFlip)
                        toast("Previous photo could not be saved")
                    } else if (shot===pending) {
                        shot = null
                        if (info?.yuv==true && error !is java.io.IOException) {
                            requested = "JPEG"
                            restart()
                            toast("Photo not saved. Retry with JPEG")
                        } else onError("Failed to save photo",false)
                    }
                }
            })
        }
    }
    override fun onSaved(uri:Uri) {
        val pending = shot ?: return
        val description = "CameraX · $modeX"
        photos.execute { finishSave(pending,uri,description) }
    }
    private var statsKey = ""
    private fun finishSave(pending:Capture, saved:Uri, description:String) {
        val ms = SystemClock.elapsedRealtime()-pending.time
        val pss = Debug.getPss()
        val photo = GalleryStore.thumbnail(applicationContext,saved)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            showPhoto(saved,photo)
            if (saving === pending) saving = null
            else if (shot === pending) shot = null
            else return@runOnUiThread
            val key = "${info?.id ?: front} · " + when {
                description.contains("· ref ") -> "Merge ×3"
                description.contains("DNG") -> "RAW"
                useX -> "CameraX $modeX"
                info?.yuv==true -> if (pending.natural) "Natural" else "Neutral"
                else -> "JPEG"
            }
            if (statsKey != key) {
                count = 0
                maxPss = 0
                times.clear()
                statsKey = key
            }
            count++
            maxPss = maxOf(maxPss,pss)
            if (times.size==50) times.removeAt(0)
            times.add(ms)
            stats = "$description\nSave $ms ms"
            Log.i("Sana","Saved #$count · $description · $ms ms · PSS $pss KiB")
            ui.busy(ready && shot == null,canFlip)
            val label = when {
                description.endsWith("DNG + JPEG") -> "Saved DNG + JPEG"
                description.endsWith("DNG") -> "Saved DNG only"
                description.contains("· ref ") -> "Merged 3 frames"
                merge && info?.yuv == true -> "Saved 1 frame"
                else -> "Saved"
            }
            message("$label  ·  $ms ms")
            if (magic && resumed && shot==null && !description.endsWith("DNG")) openStudio(saved)
        }
    }
    private fun openStudio(photo: Uri) {
        watcher.stop()
        if (runCatching { contentResolver.getType(photo) }.getOrNull()?.contains("dng")==true) {
            toast("Choose a JPEG preview for editing")
            return
        }
        startActivity(Intent(this,StudioActivity::class.java).setData(photo)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private fun showPhoto(saved:Uri?, photo:Bitmap?) {
        uri = saved
        ui.thumbnail.setImageBitmap(photo)
        ui.thumbnail.visibility = if (photo==null) View.GONE else View.VISIBLE
    }
    private fun openPhoto() {
        val last = uri ?: return message("No photos yet")
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(last,contentResolver.getType(last) ?: "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("Find the photo in Pictures/Sana")
        }
    }

    override fun onFailure(message:String,fatal:Boolean) = onError(message,fatal)
    override fun onError(message:String,fatal:Boolean) {
        if (!resumed) return
        Log.w("Sana",message)
        shot = null
        if (requested=="RAW" && permitted) {
            requested="Auto"
            prefs.edit().putString("driver",requested).apply()
            restart()
            toast("RAW failed. Retake using automatic capture")
            return
        }
        if (!fatal) {
            ui.busy(ready,canFlip)
            if (!useX && info?.yuv == true && !message.contains("save")) {
                requested="JPEG"; restart()
                toast("Capture failed. Retry with JPEG")
            } else toast(message)
            return
        }
        if (!useX && permitted) {
            requested = "CameraX"
            restart()
            toast("Using compatibility mode")
        } else {
            stopCamera()
            ui.showNotice("$message\nTap to retry") { restart() }
            ui.settings.isEnabled = true
        }
    }
    private fun message(value:String) {
        ui.badge.apply {
            animate().cancel()
            text = value
            alpha = 1f
            visibility = View.VISIBLE
            animate().alpha(0f).setStartDelay(1300).setDuration(240).start()
        }
    }
    private fun toast(value:String) = Toast.makeText(this,value,Toast.LENGTH_SHORT).show()
    private fun settings() {
        val keys = listOf("Auto","JPEG","CameraX","RAW")
        val labels = arrayOf("Automatic  ·  YUV / JPEG",
            "Direct JPEG  ·  Camera2",
            "Compatibility  ·  CameraX",
            if (info?.canRaw==false) "RAW unavailable on this lens"
            else "RAW  ·  Save DNG")
        AlertDialog.Builder(this).setTitle("Capture path")
            .setSingleChoiceItems(labels,keys.indexOf(requested)) { dialog,i ->
                if (keys[i]=="RAW" && info?.canRaw==false) {
                    dialog.dismiss()
                    toast("Try a different lens with RAW support")
                    return@setSingleChoiceItems
                }
                requested = keys[i]
                prefs.edit().putString("driver",requested).apply()
                modeX = "JPEG"
                dialog.dismiss()
                restart()
            }
            .setNeutralButton("Device report") { _,_ -> report() }
            .setPositiveButton("Close",null).show()
    }
    private fun report() {
        val mem = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java)?.getMemoryInfo(mem)
        val thermal = getSystemService(PowerManager::class.java)?.currentThermalStatus
        val body = buildString {
            appendLine("${Build.MANUFACTURER} ${Build.MODEL} · API ${Build.VERSION.SDK_INT}")
            appendLine("RAM ${mem.totalMem/1048576} MiB · thermal $thermal")
            appendLine(info?.report ?: if (ready) "CameraX · $modeX" else "—")
            if (count>0) {
                appendLine()
                appendLine("Last photo")
                appendLine(statsKey)
                appendLine(stats)
                val sorted = times.sorted()
                val p95 = sorted[(sorted.size*95+99)/100-1]
                appendLine("$count saved · p95 $p95 ms (n=${times.size})")
                appendLine("Max sampled PSS ${maxPss/1024} MiB")
            }
            append("\nPictures/Sana")
        }
        AlertDialog.Builder(this).setTitle("Device report").setMessage(body)
            .setNeutralButton("Copy") { _,_ ->
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Sana",body))
            }.setPositiveButton("Close",null).show()
    }
}
