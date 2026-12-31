package com.sana.camera

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import android.view.TextureView
import android.graphics.drawable.GradientDrawable
import kotlin.math.*

internal const val ACCENT = 0xffffca6b.toInt()
internal const val PAPER = 0xfffaf8f3.toInt()
internal const val MUTED = 0xffadb1b8.toInt()
internal const val INK = 0xff0c0e10.toInt()
internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun Context.pill(color: Int, radius: Int = 28) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

internal enum class Icon { GRID, LEVELS, SETTINGS, FLIP, SHUTTER, PHOTO, LOCK, SUN }

/** Geometry in a 24-unit square except for the shutter, which fills its entire target. */
internal class Tool(context: Context, val icon: Icon) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    var active = false
        set(value) { field = value; isSelected = value; invalidate() }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val s = min(width, height).toFloat()
        c.translate(width/2f, height/2f)
        p.style = Paint.Style.FILL
        if (icon == Icon.SHUTTER) {
            p.color = if (isEnabled) PAPER else 0xff636568.toInt()
            c.drawCircle(0f,0f,s * if (isPressed) .325f else .393f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = context.dp(3).toFloat()
            if (!isEnabled) p.color = ACCENT
            c.drawCircle(0f,0f,s * .466f,p)
            return
        }
        if (isPressed || active || icon == Icon.FLIP || icon == Icon.PHOTO) {
            p.color = if (active) 0x26ffca6b else 0xff222529.toInt()
            c.drawCircle(0f,0f,s * .455f,p)
        }
        val scale = context.dp(if (icon == Icon.FLIP) 27 else 23) / 24f
        c.scale(scale, scale)
        c.translate(-12f, -12f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.75f
        p.color = if (active) ACCENT else PAPER
        fun line(a: Int,b: Int,x: Int,y: Int) = c.drawLine(a.toFloat(),b.toFloat(),x.toFloat(),y.toFloat(),p)
        when (icon) {
            Icon.GRID -> for (i in listOf(8,16)) { line(i,2,i,22); line(2,i,22,i) }
            Icon.LEVELS -> {
                line(2,20,22,20); line(4,16,4,12); line(8,16,8,5); line(12,16,12,8)
                line(16,16,16,3); line(20,16,20,13)
            }
            Icon.SETTINGS -> for ((y,x) in listOf(5 to 15,12 to 8,19 to 16)) {
                line(2,y,x-3,y); line(x+3,y,22,y)
                c.drawCircle(x.toFloat(),y.toFloat(),2.4f,p)
            }
            Icon.FLIP -> {
                repeat(2) {
                    c.drawArc(3f,3f,21f,21f,198f,142f,false,p)
                    line(21,4,21,10); line(15,10,21,10)
                    c.rotate(180f,12f,12f)
                }
            }
            Icon.PHOTO -> {
                c.drawRoundRect(2.5f,3.5f,21.5f,20.5f,3f,3f,p)
                c.drawCircle(8f,9f,1.6f,p)
                line(3,17,8,13); line(8,13,11,16); line(11,16,16,11); line(16,11,21,16)
            }
            Icon.LOCK -> {
                c.drawRoundRect(5f,10f,19f,21f,2f,2f,p)
                path.reset()
                path.moveTo(8f,10f)
                path.lineTo(8f,7f)
                path.arcTo(8f,3f,16f,11f,180f,180f,false)
                if (active) path.lineTo(16f,10f)
                c.drawPath(path,p)
                line(12,14,12,17)
            }
            Icon.SUN -> {
                c.drawCircle(12f,12f,5f,p)
                repeat(8) { line(12,2,12,4); c.rotate(45f,12f,12f) }
            }
            else -> Unit
        }
    }
}

/** The histogram is an optional, low-frequency preview estimate, not a RAW exposure meter. */
internal class Finder(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sample = Bitmap.createBitmap(96,72,Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(96*72)
    private val bins = IntArray(64)
    private var peak = 1
    private var fx = 0f
    private var fy = 0f
    private var start = 0L
    private var focused: Boolean? = null
    var grid = false
        set(value) { field = value; invalidate() }
    var levels = false
        set(value) { field = value; invalidate() }

    fun sample(texture: TextureView) {
        if (!levels || !texture.isAvailable || texture.getBitmap(sample) == null) return
        sample.getPixels(pixels,0,96,0,0,96,72)
        bins.fill(0)
        for (color in pixels) {
            val lum = 54*Color.red(color) + 183*Color.green(color) + 19*Color.blue(color)
            bins[lum shr 10]++
        }
        peak = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
        invalidate()
    }
    fun focusAt(x: Float, y: Float) {
        fx = x; fy = y; start = SystemClock.uptimeMillis(); focused = null
        invalidate()
    }
    fun focused(success: Boolean) { focused = success; invalidate() }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        p.style = Paint.Style.STROKE
        if (grid) {
            for (pass in 0..1) {
                p.strokeWidth = d * if (pass == 0) 1.2f else .65f
                p.color = if (pass == 0) 0x35000000 else 0x99ffffff.toInt()
                for (i in 1..2) {
                    val x = width*i/3f
                    val y = height*i/3f
                    c.drawLine(x,0f,x,height.toFloat(),p)
                    c.drawLine(0f,y,width.toFloat(),y,p)
                }
            }
        }
        if (levels) {
            p.style = Paint.Style.FILL
            p.color = 0x88000000.toInt()
            c.drawRoundRect(14*d,14*d,122*d,67*d,7*d,7*d,p)
            p.color = 0xe6ffffff.toInt()
            for (i in bins.indices) {
                val x = (20+i*1.5f)*d
                val h = sqrt(bins[i].toFloat()/peak)
                c.drawRect(x,(61-h*41)*d,x+1.5f*d,61*d,p)
            }
        }
        val elapsed = SystemClock.uptimeMillis() - start
        if (start != 0L && elapsed < 1600) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.6f*d
            p.color = when (focused) { true -> ACCENT; false -> 0xffff816d.toInt(); null -> PAPER }
            val r = d*(28f+10f*(1f-elapsed/180f).coerceAtLeast(0f))
            c.drawRoundRect(fx-r,fy-r,fx+r,fy+r,6*d,6*d,p)
            if (elapsed < 190) postInvalidateOnAnimation() else postInvalidateDelayed(1601-elapsed)
        }
    }
}
