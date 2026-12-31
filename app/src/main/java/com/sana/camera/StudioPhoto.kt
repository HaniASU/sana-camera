package com.sana.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class Look(val style:Int,val strength:Float,val sunX:Float,val sunY:Float)
internal data class OutputCrop(val format:SocialFormat,val x:Float,val y:Float)

/** Read an upright sRGB photo. Never decode a 50MP original at native size in the editor. */
internal object StudioPhoto {
    private fun decode(ctx:Context, uri:Uri, cap:Int, edge:Int): Bitmap {
        val source=ImageDecoder.createSource(ctx.contentResolver,uri)
        val photo=ImageDecoder.decodeBitmap(source) { decoder,info,_ ->
            val w=info.size.width
            val h=info.size.height
            val scale=minOf(1.0,edge.toDouble()/maxOf(w,h),sqrt(cap.toDouble()/w/h))
            decoder.setTargetSize((w*scale).roundToInt().coerceAtLeast(1),(h*scale).roundToInt().coerceAtLeast(1))
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        return if(photo.config==Bitmap.Config.ARGB_8888) photo else {
            val converted=checkNotNull(photo.copy(Bitmap.Config.ARGB_8888,false))
            photo.recycle()
            converted
        }
    }
    fun preview(ctx:Context, uri:Uri)=decode(ctx,uri,790_000,1080)

    /** Keep only the small working mask. Upsample it just before rendering the export. */
    fun portrait(image:Bitmap): Matte? = runCatching {
        val options=SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build()
        val network=Segmentation.getClient(options)
        try {
            val result=Tasks.await(network.process(InputImage.fromBitmap(image,0)),15,TimeUnit.SECONDS)
            val mask=FloatArray(result.width*result.height)
            result.buffer.apply { rewind() }.order(ByteOrder.nativeOrder()).asFloatBuffer().get(mask)
            Matte.from(mask,result.width,result.height)
        } finally { network.close() }
    }.onFailure { Log.w("Sana","Portrait mask unavailable",it) }.getOrNull()

    fun render(image:Bitmap, look:Look, mask:FloatArray?):Bitmap =
        if(look.style==0 || look.strength==0f) image
        else StudioRender.render(image,look.style,look.strength,look.sunX,look.sunY,mask)

    fun export(ctx:Context,uri:Uri,subject:Matte?,crop:OutputCrop,look:Look):Uri {
        val runtime=Runtime.getRuntime()
        val spare=runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()
        val cap=min(8_000_000L,((spare-20_000_000L)/24).coerceAtLeast(1_800_000L)).toInt()
        val full=decode(ctx,uri,cap,4096)
        try {
            val mask=if(look.style>=2) subject?.resize(full.width,full.height) else null
            val processed=render(full,look,mask)
            try {
                val picture=SocialExport.crop(processed,crop.format,crop.x,crop.y)
                try {
                    return GalleryStore.save(ctx) { check(picture.compress(Bitmap.CompressFormat.JPEG,96,it)) }
                } finally { if(picture!==processed) picture.recycle() }
            } finally { if(processed!==full) processed.recycle() }
        } finally { full.recycle() }
    }
}

internal class Matte private constructor(val confidence:FloatArray,val width:Int,val height:Int,
                                         val centerX:Float,val centerY:Float) {
    companion object {
        fun from(data:FloatArray,w:Int,h:Int):Matte? {
            require(w>0 && h>0 && data.size.toLong()==w.toLong()*h)
            var count=0
            var x=0.0
            var y=0.0
            for(i in data.indices) {
                if(!data[i].isFinite()) return null
                if(data[i]>.78f) {
                    x+=i%w
                    y+=i/w
                    count++
                }
            }
            // A tiny speck or an all-foreground result cannot support a useful cutout.
            if(count<1 || count<data.size*.018 || count>data.size*.985) return null
            return Matte(data,w,h,((x/count+.5)/w).toFloat(),((y/count+.5)/h).toFloat())
        }
    }
    fun resize(w:Int,h:Int):FloatArray {
        if(w==width && h==height) return confidence
        val output=FloatArray(w*h)
        val locations=FloatArray(w){ ((it+.5f)*width/w-.5f).coerceIn(0f,width-1f) }
        for(y in 0 until h) {
            val loc=((y+.5f)*height/h-.5f).coerceIn(0f,height-1f)
            val y0=loc.toInt()
            val y1=min(y0+1,height-1)
            val fy=loc-y0
            for(x in 0 until w) {
                val p=locations[x]
                val x0=p.toInt()
                val x1=min(x0+1,width-1)
                val fx=p-x0
                val a=confidence[y0*width+x0]*(1-fx)+confidence[y0*width+x1]*fx
                val b=confidence[y1*width+x0]*(1-fx)+confidence[y1*width+x1]*fx
                output[y*w+x]=a*(1-fy)+b*fy
            }
        }
        return output
    }
}
