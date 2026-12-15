package com.zektopic.cctvapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamWatchdogTest {

    @Test
    fun `cold start timeout enters backoff and schedules restart`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(nowMs = 1_000L)
        assertEquals(StreamWatchdog.State.STARTING, wd.state)

        // Just before 25 s timeout: still starting.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(25_999L, isCameraStreaming = false))
        assertEquals(StreamWatchdog.State.STARTING, wd.state)

        // At 25 s: enters backoff.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(26_000L, isCameraStreaming = false))
        assertEquals(StreamWatchdog.State.BACKOFF, wd.state)
        assertTrue(wd.lastError.contains("Cold start"))

        // Backoff fires after initial 1 s delay.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(26_999L, isCameraStreaming = false))
        assertEquals(StreamWatchdog.Action.RESTART_STREAM, wd.tick(27_000L, isCameraStreaming = false))
        assertEquals(1, wd.restartCount)
        assertEquals(StreamWatchdog.State.STARTING, wd.state)
    }

    @Test
    fun `mid stream stall triggers recovery when viewer traffic stops`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(0L)
        wd.onStreamStarted(500L)
        wd.onMediaActivity(1_000L)
        assertEquals(StreamWatchdog.State.STREAMING, wd.state)

        // Activity keeps stream healthy.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(8_999L, isCameraStreaming = true))
        assertEquals(StreamWatchdog.State.STREAMING, wd.state)

        // 8 s with no media activity -> stall detected.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(9_000L, isCameraStreaming = true))
        assertEquals(StreamWatchdog.State.BACKOFF, wd.state)
        assertTrue(wd.lastError.contains("stalled"))
    }

    @Test
    fun `idle stream with zero viewers does not falsely trigger stall timeout`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(0L)
        wd.onStreamStarted(500L)
        // Even after a viewer connects and then disconnects cleanly:
        wd.onMediaActivity(1_000L)
        wd.onViewerDisconnected(2_000L)

        // Long idle stretch with camera streaming stays healthy.
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(60_000L, isCameraStreaming = true))
        assertEquals(StreamWatchdog.State.STREAMING, wd.state)
        assertEquals(0, wd.restartCount)
    }

    @Test
    fun `exponential backoff doubles up to 30s cap and resets after sustained streaming`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(0L)

        val expectedDelays = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        var now = 1_000L
        for (delay in expectedDelays) {
            wd.onError("encoder error", now)
            assertEquals(StreamWatchdog.State.BACKOFF, wd.state)
            assertEquals(StreamWatchdog.Action.NONE, wd.tick(now + delay - 1, isCameraStreaming = false))
            assertEquals(StreamWatchdog.Action.RESTART_STREAM, wd.tick(now + delay, isCameraStreaming = false))
            now += delay + 100L
        }

        // Stay healthy for >= 15 s, then verify backoff resets to 1 s.
        wd.onStreamStarted(now)
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(now + 16_000L, isCameraStreaming = true))
        val failAt = now + 20_000L
        wd.onError("transient drop", failAt)
        assertEquals(StreamWatchdog.Action.RESTART_STREAM, wd.tick(failAt + 1_000L, isCameraStreaming = false))
    }

    @Test
    fun `camera available cuts backoff short for immediate retry`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(0L)
        wd.onError("camera busy", 1_000L) // 1s backoff
        wd.tick(2_000L, isCameraStreaming = false) // restart #1
        wd.onError("camera busy", 2_500L) // 2s backoff (until 4500)
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(3_000L, isCameraStreaming = false))

        // Another app releases the camera at t=3100.
        wd.onCameraAvailable(3_100L)
        assertEquals(StreamWatchdog.Action.RESTART_STREAM, wd.tick(3_100L, isCameraStreaming = false))
    }

    @Test
    fun `explicit user stop suppresses all restarts and errors`() {
        val wd = StreamWatchdog()
        wd.onStartRequested(0L)
        wd.onStreamStarted(100L)
        wd.onUserStop()
        assertEquals(StreamWatchdog.State.IDLE, wd.state)

        wd.onError("disconnect during stop", 200L)
        wd.onCameraAvailable(300L)
        assertEquals(StreamWatchdog.Action.NONE, wd.tick(100_000L, isCameraStreaming = false))
        assertEquals(StreamWatchdog.State.IDLE, wd.state)
        assertEquals(0, wd.restartCount)
    }
}
