package com.sana.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SocialWindowTest {
    @Test fun originalAndProfileGeometry() {
        assertEquals(SocialWindow(1f, 1f, .5f, .5f),
            SocialFormat.ORIGINAL.window(4000, 3000, 0f, 1f))
        assertEquals(SocialFormat.SQUARE.window(4000, 3000, 1f, .3f),
            SocialFormat.PROFILE.window(4000, 3000, 1f, .3f))
        assertEquals(SocialWindow(.75f, 1f, .625f, .5f),
            SocialFormat.PROFILE.window(4000, 3000, 1f, .3f))
    }

    @Test fun verticalAndHorizontalCropsRetainAspectAndStayInBounds() {
        for (f in SocialFormat.values().drop(1)) {
            for ((w, h) in listOf(4031 to 3025, 1080 to 2560, 1440 to 1440)) {
                for (point in listOf(-1f, .5f, 1.5f, Float.NaN)) {
                    val crop = f.window(w, h, point, point)
                    val ratio = crop.w * w / (crop.h * h)
                    assertEquals(f.outputWidth.toFloat() / f.outputHeight, ratio, .00001f)
                    assertTrue(crop.w == 1f || crop.h == 1f)
                    assertTrue(abs(crop.cx - .5f) + crop.w / 2 <= .50001f)
                    assertTrue(abs(crop.cy - .5f) + crop.h / 2 <= .50001f)
                    assertEquals(crop, f.window(w, h, crop.cx, crop.cy))
                }
            }
        }
    }

    @Test fun exportSizes() {
        assertEquals(listOf(0, 1080, 1080, 1080, 1080), SocialFormat.values().map { it.outputWidth })
        assertEquals(listOf(0, 1350, 1920, 1080, 1080), SocialFormat.values().map { it.outputHeight })
    }
}
