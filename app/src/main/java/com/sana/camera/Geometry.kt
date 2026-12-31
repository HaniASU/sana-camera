package com.sana.camera

internal object Geometry {
    /** Invert the viewfinder's horizontal mirror, then its clockwise sensor rotation. */
    fun sensorPoint(x: Float, y: Float, rotation: Int, front: Boolean): Pair<Float, Float> {
        val u = if (front) 1f - x else x
        return when (Math.floorMod(rotation, 360)) {
            0 -> u to y
            90 -> y to (1f - u)
            180 -> (1f - u) to (1f - y)
            270 -> (1f - y) to u
            else -> throw IllegalArgumentException("Expected a quarter-turn rotation")
        }
    }

    /** Device orientation and display rotation use opposite conventions. Photos stay unmirrored. */
    fun photoAngle(rotation: Int, displayDegrees: Int, deviceDegrees: Int, front: Boolean): Int {
        if (deviceDegrees == -1) return rotation
        val sign = if (front) -1 else 1
        val sensor = rotation + sign * displayDegrees
        return Math.floorMod(sensor + sign * deviceDegrees, 360)
    }
}
