package com.sana.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class GeometryTest {
    private val turns = intArrayOf(0, 90, 180, 270)

    @Test fun tapFollowsTheSameSensorPointAtEveryRotationAndMirror() {
        // The same off-centre subject as seen in each rotated, uncropped preview.
        val rear = listOf(0.25f to 0.125f, 0.875f to 0.25f, 0.75f to 0.875f, 0.125f to 0.75f)
        val front = listOf(0.75f to 0.125f, 0.125f to 0.25f, 0.25f to 0.875f, 0.875f to 0.75f)
        for ((i, angle) in turns.withIndex()) {
            for (mirrored in listOf(false, true)) {
                val (x, y) = if (mirrored) front[i] else rear[i]
                assertEquals(0.25f to 0.125f, Geometry.sensorPoint(x, y, angle, mirrored))
            }
        }
    }

    @Test fun previewEdgesRemainInBounds() {
        assertEquals(0f to 1f, Geometry.sensorPoint(0f, 0f, 90, false))
        assertEquals(1f to 0f, Geometry.sensorPoint(1f, 0f, 270, true))
    }

    @Test fun unknownOrientationKeepsPreviewRotation() {
        for (angle in turns) for (front in listOf(false, true)) {
            assertEquals(angle, Geometry.photoAngle(angle, 90, -1, front))
        }
    }

    @Test fun lockedPortraitDisplayStillProducesUprightLandscapePhotos() {
        val rearAngles = intArrayOf(90, 180, 270, 0)
        val frontAngles = intArrayOf(270, 180, 90, 0)
        for ((i, device) in turns.withIndex()) {
            assertEquals(rearAngles[i], Geometry.photoAngle(90, 0, device, false))
            assertEquals(frontAngles[i], Geometry.photoAngle(270, 0, device, true))
        }
    }

    @Test fun changingDisplayDoesNotChangePhotoAngleForTheSamePhysicalPose() {
        // Typical 90° back and 270° front sensors, respectively, with display rotation applied.
        val rearPreview = intArrayOf(90, 0, 270, 180)
        val frontPreview = intArrayOf(270, 0, 90, 180)
        for ((i, display) in turns.withIndex()) {
            assertEquals(180, Geometry.photoAngle(rearPreview[i], display, 90, false))
            assertEquals(180, Geometry.photoAngle(frontPreview[i], display, 90, true))
        }
    }
}
