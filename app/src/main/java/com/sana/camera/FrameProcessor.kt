package com.sana.camera

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Release camera buffers through onPacked once the pixels are owned by the worker. */
object FrameProcessor {
    private val native by lazy { System.loadLibrary("sana_frame") }

    private data class Packed(val data:ByteArray, val width:Int, val height:Int)
    private external fun mergeBurst(a:ByteArray,b:ByteArray,c:ByteArray,width:Int,height:Int):Int

    fun encode(images: List<Image>, rotation: Int, natural: Boolean, output: OutputStream,
               onPacked: () -> Unit = {}): String {
        val image = images.first()
        val angle = Math.floorMod(rotation, 360)
        require(angle % 90 == 0) { "Rotation must be a multiple of 90 degrees" }
        if (image.format == ImageFormat.JPEG) {
            writeCameraJpeg(image.planes[0].buffer, angle, output)
            return "JPEG"
        }
        require(image.format == ImageFormat.YUV_420_888)
        val first = prepare(image,angle,natural)
        val w = first.width
        val h = first.height
        var frame = first
        var status = "1 frame"
        val extra = if (images.size == 3 && w.toLong()*h <= 6_000_000L) {
            runCatching {
                val second = prepare(images[1],angle,natural)
                val third = prepare(images[2],angle,natural)
                require(second.width==w && second.height==h && third.width==w && third.height==h)
                second to third
            }.getOrNull()
        } else null
        onPacked()
        if (extra != null) {
            val (second,third) = extra
            val result = runCatching {
                val index = mergeBurst(first.data,second.data,third.data,w,h)
                require(index in 0..2)
                frame = arrayOf(first,second,third)[index]
                "3 frames · ref ${index+1}"
            }
            status = result.getOrDefault("1 frame · fallback")
        }
        if (!YuvImage(frame.data,ImageFormat.NV21,w,h,null).compressToJpeg(Rect(0,0,w,h),95,output))
            throw IOException("JPEG encoding failed")
        return status
    }

    private fun prepare(image: Image, angle: Int, natural: Boolean): Packed {
        val crop = image.cropRect
        require(Rect(0, 0, image.width, image.height).contains(crop))
        // Move odd crop edges inward to keep every 2x2 chroma block intact.
        val left = (crop.left + 1) and -2
        val top = (crop.top + 1) and -2
        val w = (crop.right and -2) - left
        val h = (crop.bottom and -2) - top
        val count = w.toLong() * h * 3 / 2
        require(w in 2..65535 && h in 2..65535 && count <= Int.MAX_VALUE)
        val (y, u, v) = image.planes
        native
        val nv21 = ByteArray(count.toInt())
        val packed = packNv21(
            w, h, angle, natural,
            y.from(left, top), y.rowStride, y.pixelStride,
            u.from(left / 2, top / 2), u.rowStride, u.pixelStride,
            v.from(left / 2, top / 2), v.rowStride, v.pixelStride,
            nv21
        )
        require(packed) { "Invalid YUV plane layout" }
        val width = if (angle % 180 == 0) w else h
        val height = if (angle % 180 == 0) h else w
        return Packed(nv21,width,height)
    }

    private fun Image.Plane.from(x: Int, y: Int): ByteBuffer {
        val bytes = buffer.duplicate()
        val offset = y.toLong() * rowStride + x.toLong() * pixelStride
        require(bytes.isDirect && offset >= 0 && offset < bytes.remaining())
        bytes.position(bytes.position() + offset.toInt())
        return bytes.slice()
    }

    private external fun packNv21(
        width: Int, height: Int, rotation: Int, natural: Boolean,
        y: ByteBuffer, yRow: Int, yPixel: Int,
        u: ByteBuffer, uRow: Int, uPixel: Int,
        v: ByteBuffer, vRow: Int, vPixel: Int,
        destination: ByteArray
    ): Boolean
}

// The JPEG fallback is already rendered by the camera with JPEG_ORIENTATION=0.
// Transfer its compressed scan verbatim, changing only the EXIF orientation.
internal fun writeCameraJpeg(source: ByteBuffer, rotation: Int, output: OutputStream) {
    val jpeg = source.slice().order(ByteOrder.BIG_ENDIAN)
    val scratch = ByteArray(32768)
    fun transfer(end: Int) {
        while (jpeg.position() < end) {
            val n = minOf(scratch.size, end - jpeg.position())
            jpeg.get(scratch, 0, n)
            output.write(scratch, 0, n)
        }
    }
    require(jpeg.limit() >= 4 && jpeg.u16(0) == 0xffd8) { "Invalid JPEG" }
    val orientation = when (rotation) {
        0 -> return transfer(jpeg.limit())
        90 -> 6
        180 -> 3
        270 -> 8
        else -> throw IllegalArgumentException("Invalid rotation")
    }
    var pos = 2
    var insertAt = 2
    while (pos <= jpeg.limit() - 4 && jpeg[pos] == 0xff.toByte()) {
        val marker = jpeg.u16(pos)
        if (marker == 0xffff) { pos++; continue }
        if (marker == 0xffda || marker == 0xffd9) break
        val length = jpeg.u16(pos + 2)
        require(length >= 2 && length <= jpeg.limit() - pos - 2) { "Truncated JPEG segment" }
        val end = pos + 2 + length
        if (marker == 0xffe0 && pos == insertAt) insertAt = end
        if (marker == 0xffe1 && length >= 16 &&
            jpeg.getInt(pos + 4) == 0x45786966 && jpeg.u16(pos + 8) == 0) {
            val tiff = ByteArray(length - 8)
            jpeg.duplicate().apply { position(pos + 10); get(tiff) }
            val replacement = orientedTiff(tiff, orientation)
            if (replacement != null) {
                transfer(pos)
                output.writeExif(replacement)
                jpeg.position(end)
                return transfer(jpeg.limit())
            }
            break
        }
        pos = end
    }
    // No usable EXIF. Insert a minimal IFD before other metadata.
    transfer(insertAt)
    val data = ByteBuffer.allocate(26)
    data.putInt(0x4d4d002a).putInt(8).putShort(1)
    data.putOrientation(orientation)
    output.writeExif(data.array())
    transfer(jpeg.limit())
}

private fun OutputStream.writeExif(tiff: ByteArray) {
    val size = tiff.size + 8
    write(byteArrayOf(-1, -31, (size shr 8).toByte(), size.toByte(), 69, 120, 105, 102, 0, 0))
    write(tiff)
}

private fun ByteBuffer.u16(offset: Int) = getShort(offset).toInt() and 65535

private fun ByteBuffer.putOrientation(value: Int) {
    putShort(0x112).putShort(3).putInt(1).putShort(value.toShort()).putShort(0)
}

private fun orientedTiff(data: ByteArray, orientation: Int): ByteArray? {
    val tiff = ByteBuffer.wrap(data)
    when (tiff.u16(0)) {
        0x4949 -> tiff.order(ByteOrder.LITTLE_ENDIAN)
        0x4d4d -> tiff.order(ByteOrder.BIG_ENDIAN)
        else -> return null
    }
    if (tiff.u16(2) != 42) return null
    val start = tiff.getInt(4)
    if (start !in 8..data.size - 6) return null
    val count = tiff.u16(start)
    val entries = start + 2
    val end = entries + 12 * count
    if (end + 4 > data.size) return null
    var insert = end
    for (p in entries until end step 12) {
        val tag = tiff.u16(p)
        if (tag == 0x112) {
            tiff.position(p)
            tiff.putOrientation(orientation)
            return data
        }
        if (tag > 0x112 && insert == end) insert = p
    }
    // Append a new IFD0 so existing data offsets and thumbnail links remain valid.
    val offset = (data.size + 1) and -2
    val size = offset + 2 + 12 * (count + 1) + 4
    if (size + 8 > 65535) return null
    val result = ByteBuffer.wrap(data.copyOf(size)).order(tiff.order())
    result.putInt(4, offset)
    result.position(offset)
    result.putShort((count + 1).toShort()).put(data, entries, insert - entries)
    result.putOrientation(orientation)
    result.put(data, insert, end + 4 - insert)
    return result.array()
}
