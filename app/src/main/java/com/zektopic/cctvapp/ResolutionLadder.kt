package com.zektopic.cctvapp

import kotlin.math.abs

/**
 * Computes ordered resolution step-down candidates when preparing a video encoder.
 *
 * Camera sensors frequently advertise still/preview resolutions larger than the hardware
 * video encoder accepts (for example 4000x3000 or 2304x1728 on a 1080p-capped SoC).
 * Stepping down sizes for the requested codec before falling back to H.264 preserves
 * H.265/AV1 instead of silently discarding the codec choice on a single refused size.
 *
 * Pure Kotlin (no Android imports) so size selection is unit-tested on the JVM.
 */
object ResolutionLadder {

    const val DEFAULT_MAX_PIXELS: Long = 3840L * 2160L

    /** Minimum fraction of requested area an aspect-matched fallback must keep. */
    const val MIN_ASPECT_AREA_RATIO: Double = 0.25

    /** Relative aspect-ratio tolerance used when preferring aspect-matched step-downs. */
    const val ASPECT_TOLERANCE: Double = 0.05

    data class Size(val width: Int, val height: Int) {
        val area: Long get() = width.toLong() * height.toLong()
        fun label(): String = "${width}x${height}"
    }

    val DEFAULT_FALLBACK_SIZES: List<Size> = listOf(
        Size(1920, 1080),
        Size(1280, 720),
        Size(640, 480)
    )

    fun isAboveCap(size: Size, cap: Size?): Boolean {
        if (cap == null || cap.width <= 0 || cap.height <= 0) return false
        return size.width > cap.width || size.height > cap.height
    }

    /**
     * Builds a deduplicated, descending list of sizes to try with `prepareVideo`.
     *
     * @param availableSizes camera-reported output sizes (may be empty if unavailable).
     * @param requested explicit size requested by the user, or `null` for "Max" (`0x0`).
     * @param encoderCap previously discovered or reported encoder ceiling, or `null`.
     */
    fun candidatesFor(
        availableSizes: List<Size>,
        requested: Size?,
        encoderCap: Size? = null,
        maxPixels: Long = DEFAULT_MAX_PIXELS
    ): List<Size> {
        val pool = (availableSizes + DEFAULT_FALLBACK_SIZES)
            .filter { it.width > 0 && it.height > 0 && it.area <= maxPixels }
            .filter { !isAboveCap(it, encoderCap) }
            .distinct()

        if (requested == null || requested.width <= 0 || requested.height <= 0) {
            val ordered = pool.sortedByDescending { it.area }
            return if (ordered.isNotEmpty()) ordered else listOf(Size(640, 480))
        }

        val result = LinkedHashSet<Size>()
        if (!isAboveCap(requested, encoderCap) && requested.area <= maxPixels) {
            result.add(requested)
        }

        val requestedAspect = requested.width.toDouble() / requested.height.toDouble()
        val smallerOrEqual = pool
            .filter { it.area <= requested.area }
            .sortedByDescending { it.area }

        // First prefer sizes matching the requested aspect ratio that retain at least 25%
        // of the requested pixel area, avoiding a collapse to tiny low-res 4:3 sizes.
        val minAspectArea = (requested.area * MIN_ASPECT_AREA_RATIO).toLong()
        for (s in smallerOrEqual) {
            val aspect = s.width.toDouble() / s.height.toDouble()
            val relDiff = abs(aspect - requestedAspect) / requestedAspect
            if (relDiff <= ASPECT_TOLERANCE && s.area >= minAspectArea) {
                result.add(s)
            }
        }

        // Then fill in remaining smaller sizes in descending area order.
        for (s in smallerOrEqual) {
            result.add(s)
        }

        // If every size in the pool exceeded the cap, fall back to the smallest standard size.
        if (result.isEmpty()) {
            result.add(Size(640, 480))
        }
        return result.toList()
    }
}
