package com.zektopic.cctvapp

import com.zektopic.cctvapp.ResolutionLadder.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolutionLadderTest {

    private val typicalCameraSizes = listOf(
        Size(4000, 3000),
        Size(3264, 2448),
        Size(2304, 1728),
        Size(1920, 1080),
        Size(1280, 720),
        Size(720, 480),
        Size(640, 480)
    )

    @Test
    fun `max mode respects encoder cap and skips oversized sensor sizes`() {
        val cap = Size(1920, 1088)
        val candidates = ResolutionLadder.candidatesFor(
            availableSizes = typicalCameraSizes,
            requested = null,
            encoderCap = cap
        )
        assertEquals(Size(1920, 1080), candidates.first())
        assertTrue(candidates.none { it.width > 1920 || it.height > 1088 })
    }

    @Test
    fun `aspect matching keeps at least a quarter of requested area instead of collapsing to 480p`() {
        // 3264x2448 (4:3, ~8 MP) capped to 1080p: 640x480 (0.3 MP) is 4:3 too, but is < 25%
        // of area, so 1920x1080 (2.07 MP) must rank ahead of 640x480.
        val candidates = ResolutionLadder.candidatesFor(
            availableSizes = typicalCameraSizes,
            requested = Size(3264, 2448),
            encoderCap = Size(1920, 1088)
        )
        assertEquals(Size(1920, 1080), candidates.first())
        assertTrue(candidates.indexOf(Size(1920, 1080)) < candidates.indexOf(Size(640, 480)))
    }

    @Test
    fun `requested size stays first when within encoder cap`() {
        val candidates = ResolutionLadder.candidatesFor(
            availableSizes = typicalCameraSizes,
            requested = Size(1280, 720),
            encoderCap = Size(1920, 1088)
        )
        assertEquals(Size(1280, 720), candidates.first())
        assertTrue(candidates.contains(Size(640, 480)))
        assertFalse(candidates.contains(Size(1920, 1080)))
    }

    @Test
    fun `empty camera size list still yields standard fallback ladder`() {
        val candidates = ResolutionLadder.candidatesFor(
            availableSizes = emptyList(),
            requested = Size(1920, 1080),
            encoderCap = null
        )
        assertEquals(
            listOf(Size(1920, 1080), Size(1280, 720), Size(640, 480)),
            candidates
        )
    }

    @Test
    fun `isAboveCap checks width and height independently`() {
        val cap = Size(1920, 1088)
        assertFalse(ResolutionLadder.isAboveCap(Size(1920, 1080), cap))
        assertTrue(ResolutionLadder.isAboveCap(Size(2304, 1080), cap))
        assertTrue(ResolutionLadder.isAboveCap(Size(1920, 1200), cap))
        assertFalse(ResolutionLadder.isAboveCap(Size(3840, 2160), null))
    }
}
