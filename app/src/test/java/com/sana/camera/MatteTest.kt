package com.sana.camera

import org.junit.Test
import org.junit.Assert.*

class MatteTest {
    @Test fun emptyAndUnreliableMasksDoNotTriggerBackgroundBlur() {
        assertNull(Matte.from(FloatArray(100),10,10))
        assertNull(Matte.from(FloatArray(100){1f},10,10))
        assertNull(Matte.from(floatArrayOf(Float.NaN,1f,0f,0f),2,2))
    }
    @Test fun subjectIsCenteredAndEdgesAreInterpolated() {
        val matte=Matte.from(floatArrayOf(1f,0f,1f,0f),2,2)!!
        assertEquals(.25f,matte.centerX,1e-5f)
        assertEquals(.5f,matte.centerY,1e-5f)
        assertArrayEquals(floatArrayOf(1f,.75f,.25f,0f),matte.resize(4,1),1e-5f)
    }
}
