package com.sana.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.min

internal enum class SocialFormat(val outputWidth: Int, val outputHeight: Int) {
    ORIGINAL(0, 0), POST(1080, 1350), STORY(1080, 1920), SQUARE(1080, 1080), PROFILE(1080, 1080);

    fun label(): String = when (this) {
        ORIGINAL -> "Original"
        POST -> "Post"
        STORY -> "Story"
        SQUARE -> "Square"
        PROFILE -> "Profile"
    }

    /** Largest inscribed window in source-normalized coordinates. */
    fun window(width: Int, height: Int, x: Float, y: Float): SocialWindow {
        require(width > 0 && height > 0)
        val ratio = if (this == ORIGINAL) 1.0
            else outputWidth.toDouble() * height / (outputHeight.toDouble() * width)
        val w = min(1.0, ratio).toFloat()
        val h = min(1.0, 1.0 / ratio).toFloat()
        return SocialWindow(w, h, x.unit().coerceIn(w / 2, 1 - w / 2),
            y.unit().coerceIn(h / 2, 1 - h / 2))
    }
}

private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else .5f

internal data class SocialWindow(val w: Float, val h: Float, val cx: Float, val cy: Float) {
    // A single scale/translation for both renderers. The canvas clips the excess.
    fun project(frame: RectF, image: RectF) {
        val width = frame.width() / w
        val height = frame.height() / h
        val left = frame.centerX() - cx * width
        val top = frame.centerY() - cy * height
        image.set(left, top, left + width, top + height)
    }
}

internal object SocialExport {
    /** ORIGINAL aliases the caller's bitmap. All other results are new, unmasked images. */
    fun crop(image: Bitmap, format: SocialFormat, centerX: Float, centerY: Float): Bitmap {
        if (format == SocialFormat.ORIGINAL) return image
        val window = format.window(image.width, image.height, centerX, centerY)
        val target = RectF(0f, 0f, format.outputWidth.toFloat(), format.outputHeight.toFloat())
        val bounds = RectF()
        window.project(target, bounds)
        val result = Bitmap.createBitmap(format.outputWidth, format.outputHeight, Bitmap.Config.ARGB_8888)
        val source = if (image.config == Bitmap.Config.HARDWARE)
            checkNotNull(image.copy(Bitmap.Config.ARGB_8888, false)) else image
        try {
            Canvas(result).drawBitmap(source, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
        } finally {
            if (source !== image) source.recycle()
        }
        return result
    }
}

internal class SocialCrop(context: Context) : View(context) {
    private var photo: Bitmap? = null
    private var format = SocialFormat.ORIGINAL
    private var window = SocialWindow(1f, 1f, .5f, .5f)
    val centerX: Float get() = window.cx
    val centerY: Float get() = window.cy
    var onLight: ((Float, Float) -> Unit)? = null
        set(value) { field = value; invalidate() }
    var sunX = .5f
        set(value) { field = value.unit(); invalidate() }
    var sunY = .3f
        set(value) { field = value.unit(); invalidate() }

    private val frame = RectF()
    private val image = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mask = Path()
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var start = window
    private var panning = false
    private var lightGesture = false
    private var pointer = -1
    private var touchX = 0f
    private var touchY = 0f

    fun setPhoto(bitmap: Bitmap, format: SocialFormat, centerX: Float = .5f, centerY: Float = .5f) {
        endGesture()
        photo = bitmap
        this.format = format
        window = format.window(bitmap.width, bitmap.height, centerX, centerY)
        contentDescription = format.label()
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fit()

    private fun fit() {
        val src = photo ?: return
        val availableW = width - paddingLeft - paddingRight
        val availableH = height - paddingTop - paddingBottom
        if (availableW <= 0 || availableH <= 0) {
            frame.setEmpty()
            return
        }
        val w = src.width * window.w
        val h = src.height * window.h
        val scale = min(availableW / w, availableH / h)
        val left = paddingLeft + (availableW - w * scale) / 2
        val top = paddingTop + (availableH - h * scale) / 2
        frame.set(left, top, left + w * scale, top + h * scale)
        window.project(frame, image)
        if (format == SocialFormat.PROFILE) {
            mask.reset()
            mask.fillType = Path.FillType.EVEN_ODD
            mask.addRect(frame, Path.Direction.CW)
            mask.addOval(frame, Path.Direction.CW)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val src = photo ?: return
        if (frame.isEmpty || src.isRecycled) return
        canvas.save()
        canvas.clipRect(frame)
        canvas.drawBitmap(src, null, image, bitmapPaint)
        if (format == SocialFormat.PROFILE) {
            guide.style = Paint.Style.FILL
            guide.color = 0x90000000.toInt()
            canvas.drawPath(mask, guide)
            guide.style = Paint.Style.STROKE
            guide.strokeWidth = density
            guide.color = 0xbfffffff.toInt()
            canvas.drawOval(frame, guide)
        }
        if (onLight != null && !panning) {
            val x = if (lightGesture) touchX else image.left + sunX * image.width()
            val y = if (lightGesture) touchY else image.top + sunY * image.height()
            guide.style = Paint.Style.STROKE
            guide.strokeCap = Paint.Cap.ROUND
            canvas.translate(x, y)
            for (pass in 0..1) {
                guide.strokeWidth = density * if (pass == 0) 3f else 1.5f
                guide.color = if (pass == 0) 0x80000000.toInt() else ACCENT
                canvas.drawCircle(0f, 0f, 5 * density, guide)
                repeat(8) {
                    canvas.drawLine(0f, 8 * density, 0f, 10 * density, guide)
                    canvas.rotate(45f)
                }
            }
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val src = photo ?: return false
        if (!isEnabled || frame.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!frame.contains(event.x, event.y)) return false
                if (onLight == null && window.w == 1f && window.h == 1f) return false
                pointer = event.getPointerId(0)
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                start = window
                panning = false
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                endGesture()
                return true
            }
        }
        val i = event.findPointerIndex(pointer)
        if (i < 0) return true
        touchX = event.getX(i).coerceIn(frame.left, frame.right)
        touchY = event.getY(i).coerceIn(frame.top, frame.bottom)
        val dx = event.getX(i) - downX
        val dy = event.getY(i) - downY
        val distance2 = dx * dx + dy * dy
        val threshold = if (onLight == null) slop else context.dp(28).toFloat()
        if ((start.w < 1f || start.h < 1f) && distance2 > threshold * threshold) panning = true
        lightGesture = !panning && onLight != null
        if (panning) {
            window = format.window(src.width, src.height,
                start.cx - dx / image.width(), start.cy - dy / image.height())
            window.project(frame, image)
        }
        invalidate()
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val callback = if (lightGesture) onLight else null
            if (callback != null) {
                sunX = (touchX - image.left) / image.width()
                sunY = (touchY - image.top) / image.height()
            }
            endGesture()
            if (distance2 <= slop * slop) performClick()
            callback?.invoke(sunX, sunY)
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun endGesture() {
        if (pointer != -1) parent?.requestDisallowInterceptTouchEvent(false)
        pointer = -1
        panning = false
        lightGesture = false
        invalidate()
    }
}
