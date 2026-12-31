package com.sana.camera

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*
import androidx.camera.view.PreviewView
import kotlin.math.*

/** The viewfinder is letterboxed to the actual stream, leaving controls outside the photograph. */
internal class Panel(private val ctx: Context) : LinearLayout(ctx) {
    private val max = ViewGroup.LayoutParams.MATCH_PARENT
    private val fit = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun d(n:Int) = ctx.dp(n)
    private fun row() = LinearLayout(ctx).apply { gravity = Gravity.CENTER }
    private fun label(value: String, sp: Float, color: Int = PAPER) = TextView(ctx).apply {
        text = value
        textSize = sp
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL)
        gravity = Gravity.CENTER
        isSingleLine = true
    }
    private fun button(icon: Icon, description: String) = Tool(ctx,icon).apply {
        contentDescription = description
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    val grid = button(Icon.GRID, "Grid")
    val importPhoto = button(Icon.PHOTO, "Edit a photo")
    val magic = label("✦  Magic Shot",13f)
    val moment = label("Perfect Moment",13f)
    fun smartButtons(enabled:Boolean,waiting:Boolean) {
        fun chip(v:TextView, on:Boolean) {
            v.isSelected=on
            v.background=ctx.pill(if(on) ACCENT else 0xd3191c21.toInt())
            v.setTextColor(if(on) INK else PAPER)
            v.isFocusable=true
        }
        chip(magic,enabled)
        chip(moment,waiting)
        moment.text=if(waiting) "Cancel timer"
            else "Perfect Moment"
    }
    val levels = button(Icon.LEVELS, "Histogram")
    val settings = button(Icon.SETTINGS, "Settings and camera report")
    val flip = button(Icon.FLIP, "Flip camera")
    val shutter = button(Icon.SHUTTER, "Take photo")
    val lock = button(Icon.LOCK, "Exposure lock")
    val texture = TextureView(ctx)
    val compat = PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
        visibility = GONE
    }
    val finder = Finder(ctx)
    val overlay = View(ctx).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
    val badge = label("",12f).apply {
        background = ctx.pill(0xb5111315.toInt(),9)
        setPadding(d(11),d(6),d(11),d(6))
        visibility = GONE
    }
    val notice = TextView(ctx).apply {
        background = ctx.pill(0xee23262a.toInt(),18)
        setTextColor(PAPER)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(d(20),d(16),d(20),d(16))
        maxWidth = d(290)
        visibility = GONE
    }
    private val stage = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }
    val finderFrame = FrameLayout(ctx)
    val exposure = SeekBar(ctx).apply { contentDescription = "Exposure compensation" }
    val ev = label("0.0 EV",13f,ACCENT).apply { typeface=Typeface.MONOSPACE }
    val evRow = row()
    val modes = row()
    val thumbnail = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = ctx.pill(0xff202327.toInt(),27)
        clipToOutline = true
        visibility = GONE
    }
    val last = FrameLayout(ctx).apply {
        contentDescription = "Last photo"
        isFocusable = true
        addView(Tool(ctx,Icon.PHOTO), FrameLayout.LayoutParams(max,max))
        addView(thumbnail, FrameLayout.LayoutParams(d(50),d(50),Gravity.CENTER))
    }
    private var ratio = .75
    private var degrees = 0
    private val head = row()
    private val footer = row()
    init {
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        setBackgroundColor(INK)
        val brand = label("SANA",19f).apply {
            letterSpacing = .21f
            typeface = Typeface.create("sans-serif",Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }
        head.setPadding(d(17),0,d(10),0)
        head.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_sana) },d(36),d(36))
        head.addView(brand, LayoutParams(0,max,1f).apply { leftMargin = d(4) })
        for (v in listOf(importPhoto,grid,levels,settings)) head.addView(v,d(44),d(48))
        addView(head,max,d(58))
        finderFrame.addView(texture,FrameLayout.LayoutParams(max,max))
        finderFrame.addView(compat,FrameLayout.LayoutParams(max,max))
        finderFrame.addView(finder,FrameLayout.LayoutParams(max,max))
        finderFrame.addView(overlay,FrameLayout.LayoutParams(max,max))
        val smart = row().apply {
            for (v in listOf(magic,moment)) addView(v,LayoutParams(0,d(38),1f).apply {
                leftMargin=d(4);rightMargin=d(4)
            })
        }
        finderFrame.addView(smart,FrameLayout.LayoutParams(max,d(46),Gravity.BOTTOM).apply {
            leftMargin=d(14);rightMargin=d(14);bottomMargin=d(9)
        })
        finderFrame.addView(badge,FrameLayout.LayoutParams(fit,fit,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = d(60)
        })
        stage.addView(finderFrame,FrameLayout.LayoutParams(max,max,Gravity.CENTER))
        stage.addView(notice,FrameLayout.LayoutParams(fit,fit,Gravity.CENTER))
        stage.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> resize() }
        addView(stage,LayoutParams(max,0,1f))
        evRow.setPadding(d(13),0,d(14),0)
        evRow.addView(lock,d(46),d(46))
        evRow.addView(exposure,LayoutParams(0,max,1f))
        evRow.addView(ev,d(81),max)
        addView(evRow,max,d(48))
        addView(modes,max,d(44))
        fun slot(v:View, size:Int) = FrameLayout(ctx).apply {
            addView(v,FrameLayout.LayoutParams(d(size),d(size),Gravity.CENTER))
        }
        footer.addView(slot(last,56), LayoutParams(0,max,1f))
        footer.addView(slot(shutter,82),LayoutParams(0,max,1.1f))
        footer.addView(slot(flip,56),LayoutParams(0,max,1f))
        addView(footer,max,d(104))
        setOnApplyWindowInsetsListener { _, win ->
            val bars = if (android.os.Build.VERSION.SDK_INT >= 30)
                win.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            else @Suppress("DEPRECATION") win.systemWindowInsets
            setPadding(bars.left,bars.top,bars.right,bars.bottom)
            win
        }
    }

    fun aspect(value: Double, displayDegrees:Int) {
        ratio = value
        degrees = displayDegrees
        resize()
    }
    private fun resize() {
        if (stage.width <= 0 || stage.height <= 0) return
        val w = min(stage.width,(stage.height*ratio).roundToInt()).coerceAtLeast(1)
        val h = (w/ratio).roundToInt().coerceAtLeast(1)
        val current = finderFrame.layoutParams
        if (current.width!=w || current.height!=h)
            finderFrame.layoutParams = FrameLayout.LayoutParams(w,h,Gravity.CENTER)
        // TextureView accounts for SENSOR_ORIENTATION. Compensate for the display separately.
        val matrix = Matrix()
        if (degrees % 180 != 0) matrix.setScale(h.toFloat()/w,w.toFloat()/h,w/2f,h/2f)
        matrix.postRotate(-degrees.toFloat(),w/2f,h/2f)
        texture.setTransform(matrix)
    }
    fun choices(labels: List<String>, selected:String, choose:(String)->Unit) {
        modes.removeAllViews()
        for (key in labels) {
            val active = key == selected
            val item = label(if (key == "Merge") "Merge ×3" else key,14f,if(active) ACCENT else MUTED).apply {
                if(active) background = ctx.pill(0xff30281c.toInt())
                isSelected = active
                isFocusable = true
                setOnClickListener { if (!active) choose(key) }
            }
            modes.addView(item,LayoutParams(d(89),d(36)).apply { leftMargin = d(2); rightMargin = d(2) })
        }
    }
    fun showNotice(message: String, action:(()->Unit)? = null) {
        notice.text = message
        notice.visibility = VISIBLE
        notice.setOnClickListener(if (action != null) OnClickListener { action() } else null)
    }
    fun busy(ready: Boolean, canFlip: Boolean) {
        magic.isEnabled=ready
        moment.isEnabled=ready
        shutter.isEnabled = ready
        flip.isEnabled = ready && canFlip
        flip.alpha = if (flip.isEnabled) 1f else .35f
        settings.isEnabled = ready || notice.isClickable
    }
    fun blink() {
        overlay.animate().cancel()
        overlay.alpha = .65f
        overlay.animate().alpha(0f).setDuration(150).start()
    }
}
