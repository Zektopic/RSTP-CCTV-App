package com.zektopic.cctvapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamFlipTest {

    // 2x2 integer matrices, row-major [a, b, c, d], enough for quarter turns and mirrors.
    private fun times(m: IntArray, n: IntArray) = intArrayOf(
        m[0] * n[0] + m[1] * n[2], m[0] * n[1] + m[1] * n[3],
        m[2] * n[0] + m[3] * n[2], m[2] * n[1] + m[3] * n[3]
    )

    private fun rotation(degrees: Int): IntArray {
        val quarterTurns = Math.floorMod(degrees, 360) / 90
        val cos = intArrayOf(1, 0, -1, 0)[quarterTurns]
        val sin = intArrayOf(0, 1, 0, -1)[quarterTurns]
        return intArrayOf(cos, -sin, sin, cos)
    }

    private fun mirror(horizontal: Boolean, vertical: Boolean) =
        intArrayOf(if (horizontal) -1 else 1, 0, 0, if (vertical) -1 else 1)

    /**
     * The camera render draws with MVP = rotation x flip, so the flip acts on the camera
     * image first. For every setting, that must equal the requested mirror applied to
     * the rotated picture: rotation x cameraFlip == requested x rotation.
     */
    @Test
    fun cameraFlipProducesTheRequestedPictureFlip() {
        for (setting in AppPreferences.CAMERA_ROTATIONS) {
            val turn = rotation(StreamFlip.sourceRotation(setting))
            for (horizontal in listOf(false, true)) for (vertical in listOf(false, true)) {
                val (camH, camV) = StreamFlip.cameraFlip(setting, horizontal, vertical)
                assertArrayEquals(
                    "rotation=$setting horizontal=$horizontal vertical=$vertical",
                    times(mirror(horizontal, vertical), turn),
                    times(turn, mirror(camH, camV))
                )
            }
        }
    }

    @Test
    fun sourceRotationMatchesRootEncoder() {
        assertEquals(270, StreamFlip.sourceRotation(0))
        assertEquals(0, StreamFlip.sourceRotation(90))
        assertEquals(90, StreamFlip.sourceRotation(180))
        assertEquals(180, StreamFlip.sourceRotation(270))
    }

    @Test
    fun axesSwapOnlyWhenTheCameraImageIsTurnedAQuarter() {
        // Default 0° setting: the library turns the image 270°, so horizontal is the
        // camera's vertical axis.
        assertEquals(Pair(false, true), StreamFlip.cameraFlip(0, horizontal = true, vertical = false))
        assertEquals(Pair(true, false), StreamFlip.cameraFlip(180, horizontal = false, vertical = true))
        assertEquals(Pair(true, false), StreamFlip.cameraFlip(90, horizontal = true, vertical = false))
        assertEquals(Pair(false, true), StreamFlip.cameraFlip(270, horizontal = false, vertical = true))
        assertEquals(Pair(false, false), StreamFlip.cameraFlip(0, horizontal = false, vertical = false))
        assertEquals(Pair(true, true), StreamFlip.cameraFlip(90, horizontal = true, vertical = true))
    }
}
