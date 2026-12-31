package com.sana.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.DngCreator
import android.media.Image
import android.net.Uri
import android.util.Log
import java.nio.ByteBuffer

internal object RawPreview {
    private external fun render(raw: ByteBuffer, rowStride: Int, width: Int, height: Int,
                                cfa: Int, black: FloatArray, white: Float, gains: FloatArray,
                                matrix: FloatArray, pixels: IntArray): Boolean

    data class Output(val uri: Uri, val jpeg: Boolean)

    /** The original always commits first. A missing transform cannot invalidate a DNG. */
    fun save(ctx: Context, image: Image, chars: C, result: R, angle: Int): Output {
        val dng = GalleryStore.saveDng(ctx) { stream ->
            DngCreator(chars,result).use { creator ->
                creator.setOrientation(when(angle) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 })
                creator.writeImage(stream,image)
            }
        }
        val preview = runCatching {
            val plane = image.planes.single()
            val w = image.width
            val h = image.height
            require(w % 2 == 0 && h % 2 == 0 && w.toLong()*h <= 12_600_000 && plane.pixelStride == 2)
            val runtime = Runtime.getRuntime()
            require(runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory() > w.toLong()*h*4 + 16_777_216L)
            val cfa = requireNotNull(chars[C.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT])
            require(cfa in 0..3)
            val black = result[R.SENSOR_DYNAMIC_BLACK_LEVEL] ?: run {
                val pattern = requireNotNull(chars[C.SENSOR_BLACK_LEVEL_PATTERN])
                FloatArray(4) { pattern.getOffsetForIndex(it%2,it/2).toFloat() }
            }
            val white = requireNotNull(result[R.SENSOR_DYNAMIC_WHITE_LEVEL] ?: chars[C.SENSOR_INFO_WHITE_LEVEL]).toFloat()
            val balance = requireNotNull(result[R.COLOR_CORRECTION_GAINS])
            val gains = FloatArray(4) { site ->
                when(site) {
                    cfa -> balance.red
                    3-cfa -> balance.blue
                    else -> if (site < 2) balance.greenEven else balance.greenOdd
                }
            }
            val colors = requireNotNull(result[R.COLOR_CORRECTION_TRANSFORM])
            val matrix = FloatArray(9) { colors.getElement(it%3,it/3).toFloat() }
            require(black.size == 4 && black.all { it.isFinite() && it >= 0 && it < white })
            require(gains.all { it > 0 && it.isFinite() } && matrix.all { it.isFinite() })
            System.loadLibrary("sana_frame")
            val pixels = IntArray(w/2 * (h/2))
            check(render(plane.buffer.duplicate().apply { rewind() }.slice(),plane.rowStride,
                w,h,cfa,black,white,gains,matrix,pixels))
            val base = Bitmap.createBitmap(pixels,w/2,h/2,Bitmap.Config.ARGB_8888)
            try {
                val upright = if (angle==0) base else Bitmap.createBitmap(base,0,0,w/2,h/2,
                    Matrix().apply { setRotate(angle.toFloat()) },false)
                try { GalleryStore.save(ctx) { check(upright.compress(Bitmap.CompressFormat.JPEG,95,it)) } }
                finally { if (upright !== base) upright.recycle() }
            } finally { base.recycle() }
        }.onFailure { Log.w("Sana","DNG saved without JPEG preview",it) }.getOrNull()
        return Output(preview ?: dng,preview != null)
    }
}
