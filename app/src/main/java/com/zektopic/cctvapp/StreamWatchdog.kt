package com.zektopic.cctvapp

/**
 * Self-healing state machine for the camera/encoder pipeline.
 *
 * Detects cold-start hangs, mid-stream stalls while viewers are receiving media, and
 * camera/encoder errors, then schedules rebuild attempts with exponential backoff
 * (`1 s -> 30 s`). When another app releases the camera, [onCameraAvailable] cuts the
 * remaining backoff short so recovery is immediate.
 *
 * Pure Kotlin (no Android framework dependencies) so every transition is JVM-tested.
 */
class StreamWatchdog(
    private val coldStartTimeoutMs: Long = COLD_START_TIMEOUT_MS,
    private val stallTimeoutMs: Long = STREAM_STALL_TIMEOUT_MS,
    private val initialBackoffMs: Long = INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = MAX_BACKOFF_MS,
    private val healthyResetMs: Long = HEALTHY_RESET_MS
) {

    companion object {
        const val COLD_START_TIMEOUT_MS = 25_000L
        const val STREAM_STALL_TIMEOUT_MS = 8_000L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val HEALTHY_RESET_MS = 15_000L
    }

    enum class State(val wireName: String) {
        IDLE("idle"),
        STARTING("starting"),
        STREAMING("streaming"),
        BACKOFF("backoff")
    }

    enum class Action {
        NONE,
        RESTART_STREAM
    }

    @Volatile var state: State = State.IDLE
        private set

    @Volatile var restartCount: Int = 0
        private set

    @Volatile var lastError: String = ""
        private set

    private var stateEnteredAtMs: Long = 0L
    private var lastActivityAtMs: Long = 0L
    private var hasSeenViewerTraffic: Boolean = false
    private var currentBackoffMs: Long = initialBackoffMs
    private var nextRetryAtMs: Long = 0L

    /** Call when the service intends to start (or restart) streaming. */
    @Synchronized
    fun onStartRequested(nowMs: Long) {
        state = State.STARTING
        stateEnteredAtMs = nowMs
        lastActivityAtMs = nowMs
        hasSeenViewerTraffic = false
    }

    /** Call when the user explicitly stops the stream or the service is being destroyed. */
    @Synchronized
    fun onUserStop() {
        state = State.IDLE
        hasSeenViewerTraffic = false
        currentBackoffMs = initialBackoffMs
        nextRetryAtMs = 0L
        lastError = ""
    }

    /** Call once the encoder/camera pipeline reports that it is actively streaming. */
    @Synchronized
    fun onStreamStarted(nowMs: Long) {
        if (state == State.IDLE) return
        state = State.STREAMING
        stateEnteredAtMs = nowMs
        lastActivityAtMs = nowMs
        hasSeenViewerTraffic = false
    }

    /**
     * Call whenever the streaming pipeline delivers media (e.g. non-zero bitrate callback
     * or viewer connection event).
     */
    @Synchronized
    fun onMediaActivity(nowMs: Long) {
        if (state == State.IDLE) return
        if (state == State.STARTING) {
            state = State.STREAMING
            stateEnteredAtMs = nowMs
        }
        lastActivityAtMs = nowMs
        hasSeenViewerTraffic = true
        if (state == State.STREAMING && nowMs - stateEnteredAtMs >= healthyResetMs) {
            currentBackoffMs = initialBackoffMs
        }
    }

    /**
     * Call when the last viewer disconnects cleanly so an idle server with 0 viewers does
     * not misinterpret zero outbound bitrate as an encoder stall.
     */
    @Synchronized
    fun onViewerDisconnected(nowMs: Long) {
        if (state == State.STREAMING) {
            hasSeenViewerTraffic = false
            lastActivityAtMs = nowMs
        }
    }

    /** Call when prepareVideo, camera open, or the RTSP session fails unexpectedly. */
    @Synchronized
    fun onError(reason: String, nowMs: Long) {
        if (state == State.IDLE) return
        enterBackoff(reason, nowMs)
    }

    /**
     * Call when Android reports a camera became available again (e.g. after another app
     * finished using it). If the watchdog is waiting in [State.BACKOFF], the next retry
     * becomes immediately eligible.
     */
    @Synchronized
    fun onCameraAvailable(nowMs: Long) {
        if (state == State.BACKOFF) {
            nextRetryAtMs = nowMs
        }
    }

    /**
     * Periodic tick (typically once per second).
     *
     * @param isCameraStreaming actual `rtspServerCamera.isStreaming` flag reported by the
     *        pipeline, used to detect unexpected silent teardown.
     */
    @Synchronized
    fun tick(nowMs: Long, isCameraStreaming: Boolean): Action {
        return when (state) {
            State.IDLE -> Action.NONE

            State.STARTING -> {
                if (isCameraStreaming) {
                    state = State.STREAMING
                    stateEnteredAtMs = nowMs
                    lastActivityAtMs = nowMs
                    Action.NONE
                } else if (nowMs - stateEnteredAtMs >= coldStartTimeoutMs) {
                    enterBackoff("Cold start timed out after ${coldStartTimeoutMs / 1000}s", nowMs)
                    Action.NONE
                } else {
                    Action.NONE
                }
            }

            State.STREAMING -> {
                if (!isCameraStreaming) {
                    enterBackoff("Stream stopped unexpectedly", nowMs)
                    return Action.NONE
                }
                if (nowMs - stateEnteredAtMs >= healthyResetMs) {
                    currentBackoffMs = initialBackoffMs
                }
                if (hasSeenViewerTraffic && nowMs - lastActivityAtMs >= stallTimeoutMs) {
                    enterBackoff("Media delivery stalled for ${stallTimeoutMs / 1000}s", nowMs)
                }
                Action.NONE
            }

            State.BACKOFF -> {
                if (nowMs >= nextRetryAtMs) {
                    restartCount += 1
                    state = State.STARTING
                    stateEnteredAtMs = nowMs
                    lastActivityAtMs = nowMs
                    hasSeenViewerTraffic = false
                    Action.RESTART_STREAM
                } else {
                    Action.NONE
                }
            }
        }
    }

    private fun enterBackoff(reason: String, nowMs: Long) {
        lastError = reason
        state = State.BACKOFF
        stateEnteredAtMs = nowMs
        hasSeenViewerTraffic = false
        nextRetryAtMs = nowMs + currentBackoffMs
        currentBackoffMs = (currentBackoffMs * 2L).coerceAtMost(maxBackoffMs)
    }
}
