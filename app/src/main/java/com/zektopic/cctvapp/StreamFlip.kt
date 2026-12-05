package com.zektopic.cctvapp

/**
 * Turns the user's flip choice into RootEncoder's camera flip.
 *
 * The user means the picture as viewers see it: "horizontal" swaps left and right.
 * RootEncoder's camera flip (`OpenGlView.setCameraFlip`) works on the camera image
 * instead, before the library rotates it and before the filters run. That order is why
 * it's used: the timestamp overlay is a filter, so its text is never mirrored.
 *
 * The cost is that the flip axes belong to the camera image, not the picture. The
 * camera render applies the flip first and its rotation second, and a quarter turn
 * swaps the two axes. So when the library turns the image by 90° or 270°, the picture's
 * horizontal axis is the camera's vertical one.
 */
object StreamFlip {

    /** Returns (horizontal, vertical) to pass to `OpenGlView.setCameraFlip`. */
    fun cameraFlip(rotation: Int, horizontal: Boolean, vertical: Boolean): Pair<Boolean, Boolean> =
        if (sourceRotation(rotation) % 180 != 0) Pair(vertical, horizontal)
        else Pair(horizontal, vertical)

    /**
     * How far the camera render turns the image for a given rotation setting.
     * Mirrors RootEncoder 2.7.2 `Camera2Base.prepareGlView`, which calls
     * `setRotation(if (rotation == 0) 270 else rotation - 90)`. Re-check this when
     * upgrading RootEncoder.
     */
    fun sourceRotation(rotation: Int): Int = if (rotation == 0) 270 else rotation - 90
}
