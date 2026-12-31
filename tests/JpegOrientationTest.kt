package com.sana.camera

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

// Standalone JVM test. Compile with FrameProcessor.kt and android.jar on the classpath.
fun main() {
    fun rewrite(data: ByteArray, degrees: Int): ByteArray {
        val source = ByteBuffer.allocateDirect(data.size + 1)
        source.put(1).put(data).flip().position(1)
        val stream = ByteArrayOutputStream()
        writeCameraJpeg(source, degrees, stream)
        check(source.position() == 1)
        return stream.toByteArray()
    }
    val prefix = byteArrayOf(-1, -40, -1, -32, 0, 4, 1, 2)
    val scan = byteArrayOf(-1, -38, 0, 2, 1, -1, 0, -1, -39)
    val input = prefix + scan
    check(rewrite(input, 0).contentEquals(input))
    val big = rewrite(input, 90)
    check(big.size == input.size + 36 && big[37].toInt() == 6)
    check(big.take(prefix.size) == prefix.toList() && big.takeLast(scan.size) == scan.toList())
    val flipped = rewrite(big, 180)
    check(flipped.contentEquals(big.clone().apply { this[37] = 3 }))
    val exif = byteArrayOf(-1,-31,0,34,69,120,105,102,0,0)
    val little = byteArrayOf(73,73,42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,1,0,0,0,0,0,0,0)
    val le = prefix + exif + little + scan
    check(rewrite(le, 270).contentEquals(le.clone().apply { this[36] = 8 }))
    val withoutTag = le.clone().apply { this[28] = 0 }
    val appended = rewrite(withoutTag, 90)
    check(appended.size == le.size + 30 && appended[66].toInt() == 6)
    check(rewrite(appended, 90).contentEquals(appended))
    check(runCatching { rewrite(prefix + byteArrayOf(-1,-31,127,127), 90) }.isFailure)
    println("JPEG orientation tests passed")
}
