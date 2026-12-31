package com.sana.camera

import android.graphics.Bitmap

/** All operations run synchronously on the caller's worker thread. No shared scratch state. */
internal object StudioRender {
    init { System.loadLibrary("sana_frame") }

    fun render(
        input: Bitmap, style: Int, strength: Float, sunX: Float, sunY: Float, mask: FloatArray?
    ): Bitmap {
        require(!input.isRecycled && input.config == Bitmap.Config.ARGB_8888)
        require(style in 0..3 && strength.isFinite() && sunX.isFinite() && sunY.isFinite())
        val amount = strength.coerceIn(0f, 1f)
        if (style == 0 || amount == 0f) return checkNotNull(input.copy(Bitmap.Config.ARGB_8888, true))
        val matte = mask?.takeIf { style >= 2 && it.size.toLong() == input.width.toLong() * input.height }
        val result = Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888)
        try {
            result.density = input.density
            result.setHasAlpha(input.hasAlpha())
            check(process(input, result, style, amount, sunX.coerceIn(0f, 1f), sunY.coerceIn(0f, 1f), matte)) {
                "Image rendering failed"
            }
            return result
        } catch (failure: Throwable) {
            result.recycle()
            throw failure
        }
    }

    fun recommend(input: Bitmap, hasPerson: Boolean): Int {
        require(!input.isRecycled && input.config == Bitmap.Config.ARGB_8888)
        return choose(input, hasPerson)
    }

    private external fun process(input: Bitmap, result: Bitmap, style: Int, strength: Float,
                                 sunX: Float, sunY: Float, mask: FloatArray?): Boolean
    private external fun choose(input: Bitmap, hasPerson: Boolean): Int
}
