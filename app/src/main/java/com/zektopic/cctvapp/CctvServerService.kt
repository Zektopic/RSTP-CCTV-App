package com.zektopic.cctvapp

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.gl.render.filters.`object`.TextObjectFilterRender
import com.pedro.encoder.utils.CodecUtil
import com.pedro.library.view.OpenGlView
import com.pedro.rtspserver.RtspServerCamera2
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class CctvServerService : Service(), ConnectChecker, SurfaceHolder.Callback {

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "CctvServerChannel"
        const val ACTION_STOP_SERVER = "ACTION_STOP_SERVER"

        /** How often the thermal/battery policy is re-evaluated. */
        private const val ADAPTIVE_REEVALUATION_INTERVAL_MS = 60_000L

        /** How often the stream stall/recovery watchdog ticks. */
        private const val WATCHDOG_TICK_INTERVAL_MS = 1_000L

        /** How long after the last /shot.jpg we keep treating a viewer as present. */
        private const val VIEWER_IDLE_TIMEOUT_MS = 10_000L

        /** COCO labels treated as an "animal" event. */
        private val ANIMAL_LABELS = setOf("cat", "dog", "bird", "horse", "sheep", "cow")
    }

    private lateinit var rtspServerCamera: RtspServerCamera2
    private lateinit var openGlView: OpenGlView
    private lateinit var webServer: WebServer
    private lateinit var windowManager: WindowManager
    private var isSurfaceCreated = false

    private val streamWatchdog = StreamWatchdog()
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val streaming = ::rtspServerCamera.isInitialized && rtspServerCamera.isStreaming
            if (streamWatchdog.tick(android.os.SystemClock.elapsedRealtime(), streaming)
                == StreamWatchdog.Action.RESTART_STREAM
            ) {
                android.util.Log.w(
                    "CctvServerService",
                    "Watchdog rebuilding stream (attempt #${streamWatchdog.restartCount}, lastError=${streamWatchdog.lastError})"
                )
                rebuildStreamForWatchdog()
            }
            watchdogHandler.postDelayed(this, WATCHDOG_TICK_INTERVAL_MS)
        }
    }
    private var cameraAvailabilityCallback: CameraManager.AvailabilityCallback? = null

    // These are read and written from both the main thread and NanoHTTPD worker
    // threads, so every one of them has to be @Volatile.
    @Volatile private var videoWidth = 640
    @Volatile private var videoHeight = 480
    @Volatile private var videoCodec = "H264"
    /** Clockwise rotation applied to the encoded stream (0, 90, 180 or 270). */
    @Volatile private var cameraRotation = 0
    /** Mirror the picture left-right / top-bottom, as viewers see it. See [applyFlip]. */
    @Volatile private var flipHorizontal = false
    @Volatile private var flipVertical = false
    /**
     * The codec actually negotiated with the encoder, which differs from [videoCodec] when
     * the requested one could not be prepared. Surfaced in /status so the dashboard can
     * show the truth without destroying the user's stored preference.
     */
    @Volatile private var activeCodec = "H264"
    @Volatile private var encoderImplementation = EncoderImplementation.DEFAULT
    /**
     * What this device can actually encode.
     *
     * Probed once when the service starts rather than per request: enumerating
     * MediaCodecList is not free and the answer cannot change while the app is running.
     */
    @Volatile private var codecSupport: Map<String, CodecSupport> = emptyMap()
    /** Hand-pinned bitrate in kbit/s, or [AppPreferences.BITRATE_AUTO]. */
    @Volatile private var bitrateKbps = AppPreferences.BITRATE_AUTO
    @Volatile private var videoFps = EncoderProfile.DEFAULT_FPS
    @Volatile private var keyframeIntervalSeconds = EncoderProfile.DEFAULT_KEYFRAME_INTERVAL_SECONDS
    /** The bitrate the encoder was last prepared with, for /status. */
    @Volatile private var activeBitrateKbps = 0
    @Volatile private var adaptiveQualityEnabled = false
    // Capture pipeline tuning. These were private constants; the values below are the
    // constants' own values, so nothing changes until a user changes it.
    @Volatile private var activeSnapshotIntervalMs = CaptureProfile.DEFAULT_ACTIVE_INTERVAL_MS
    @Volatile private var idleSnapshotIntervalMs = CaptureProfile.DEFAULT_IDLE_INTERVAL_MS
    @Volatile private var analysisWidth = CaptureProfile.DEFAULT_ANALYSIS_WIDTH
    @Volatile private var snapshotJpegQuality = CaptureProfile.DEFAULT_JPEG_QUALITY
    /** The most recent thermal reading; always NONE below API 29, which has no API. */
    @Volatile private var thermalStatus = AdaptiveQuality.THERMAL_NONE
    /** What the adaptive policy last decided, surfaced in /status so the UI can say why. */
    @Volatile private var qualityPlan = AdaptiveQuality.UNRESTRICTED
    private var powerManager: PowerManager? = null
    /**
     * What was actually asked of the encoder, which differs from
     * [encoderImplementation] when the device has no encoder of the requested kind.
     */
    @Volatile private var activeEncoderImplementation = EncoderImplementation.DEFAULT
    @Volatile private var showPreview = false
    @Volatile private var authEnabled = false
    @Volatile private var authUsername = ""
    @Volatile private var authPassword = ""
    @Volatile private var webAuthEnabled = true
    @Volatile private var audioEnabled = false
    @Volatile private var showTimestamp = false
    @Volatile private var showDate = false
    @Volatile private var timestampPosition = "Top Left"
    @Volatile private var timestampSize = "Medium"
    @Volatile private var flashlightEnabled = false
    @Volatile private var nightModeEnabled = false
    @Volatile private var detectionEnabled = false
    @Volatile private var motionDetectionEnabled = true
    @Volatile private var objectDetectionEnabled = true
    private var isLanternOn = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Runs [block] on the main thread.
     *
     * Every WebServer callback arrives on a NanoHTTPD worker thread, but touching the
     * camera or the overlay view off the main thread throws (`updateViewLayout` raises
     * CalledFromWrongThreadException). Only the *side effects* are posted -- the state
     * fields themselves are assigned synchronously by the caller, so a request that
     * changes a setting still reflects the new value by the time it responds.
     */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var textFilter: TextObjectFilterRender? = null
    private lateinit var eventStore: EventStore
    private val retentionHandler = Handler(Looper.getMainLooper())
    private val retentionRunnable = object : Runnable {
        override fun run() {
            try {
                eventStore.cleanupExpired()
            } catch (e: Exception) {
                android.util.Log.e("CctvServerService", "Retention cleanup failed", e)
            }
            retentionHandler.postDelayed(this, 60 * 60 * 1000L)
        }
    }
    private val timestampHandler = Handler(Looper.getMainLooper())
    private val timestampRunnable = object : Runnable {
        override fun run() {
            updateTimestampText()
            timestampHandler.postDelayed(this, 1000)
        }
    }
    private val adaptiveHandler = Handler(Looper.getMainLooper())

    /**
     * Re-checks the adaptive policy periodically.
     *
     * Thermal changes arrive by callback, but battery level does not, and polling it on
     * the snapshot tick would mean a BatteryManager read twice a second forever. Once a
     * minute is far more often than a battery percentage meaningfully moves.
     */
    private val adaptiveRunnable = object : Runnable {
        override fun run() {
            applyAdaptiveQuality()
            adaptiveHandler.postDelayed(this, ADAPTIVE_REEVALUATION_INTERVAL_MS)
        }
    }

    private val currentSnapshot = AtomicReference<ByteArray>(null)
    private val detectionExecutor = Executors.newSingleThreadExecutor()
    /** Separate from [detectionExecutor]: captioning is slow and must not stall detection. */
    private val captionExecutor = Executors.newSingleThreadExecutor()
    private val motionDetector = MotionDetector()
    private lateinit var liteRtObjectDetector: LiteRtObjectDetector
    private var eventCaptioner: EventCaptioner? = null
    private val lastEventMsByType = mutableMapOf<String, Long>()
    private val snapshotHandler = Handler(Looper.getMainLooper())

    /** When a dashboard client last asked for /shot.jpg, for idle throttling. */
    @Volatile private var lastSnapshotRequestMs = 0L

    private val snapshotRunnable = object : Runnable {
        override fun run() {
            val streaming = ::rtspServerCamera.isInitialized &&
                rtspServerCamera.isStreaming && isSurfaceCreated

            // Capturing + JPEG-encoding twice a second around the clock is the single
            // biggest battery cost in the app, and most of the time nothing consumes the
            // result. Only run at full rate when detection needs frames or somebody is
            // watching the dashboard; otherwise idle at a slow heartbeat.
            val viewerActive =
                System.currentTimeMillis() - lastSnapshotRequestMs < VIEWER_IDLE_TIMEOUT_MS
            // Under real thermal or battery pressure, drop to the idle cadence even
            // when something wants frames. This loop is the comment above's "single
            // biggest battery cost", so it is the first thing worth giving up.
            val throttled = qualityPlan.throttleCapture
            val wanted = streaming && (detectionEnabled || viewerActive)

            if (wanted) takeSnapshot()

            val interval = when {
                !wanted -> idleSnapshotIntervalMs
                throttled -> idleSnapshotIntervalMs
                else -> activeSnapshotIntervalMs
            }
            snapshotHandler.postDelayed(this, interval.toLong())
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        eventStore = EventStore.forContext(this)
        eventStore.cleanupExpired()

        // Load saved settings as defaults
        videoCodec = AppPreferences.getVideoCodec(this)
        videoWidth = AppPreferences.getVideoWidth(this)
        videoHeight = AppPreferences.getVideoHeight(this)
        cameraRotation = AppPreferences.getCameraRotation(this)
        flipHorizontal = AppPreferences.getFlipHorizontal(this)
        flipVertical = AppPreferences.getFlipVertical(this)
        encoderImplementation = AppPreferences.getEncoderImplementation(this)
        adaptiveQualityEnabled = AppPreferences.getAdaptiveQualityEnabled(this)
        loadCaptureProfile()
        startThermalMonitoring()
        codecSupport = CodecCapabilities.probe()
        android.util.Log.d("CctvServerService", "Encoder support: $codecSupport")
        bitrateKbps = AppPreferences.getBitrateKbps(this)
        videoFps = AppPreferences.getVideoFps(this)
        keyframeIntervalSeconds = AppPreferences.getKeyframeIntervalSeconds(this)
        showPreview = AppPreferences.getShowPreview(this)
        authEnabled = AppPreferences.getAuthEnabled(this)
        authUsername = AppPreferences.getUsername(this)
        authPassword = AppPreferences.getPassword(this)
        showTimestamp = AppPreferences.getShowTimestamp(this)
        showDate = AppPreferences.getShowDate(this)
        timestampPosition = AppPreferences.getTimestampPosition(this)
        timestampSize = AppPreferences.getTimestampSize(this)
        flashlightEnabled = AppPreferences.getFlashlightEnabled(this)
        nightModeEnabled = AppPreferences.getNightModeEnabled(this)
        detectionEnabled = AppPreferences.getDetectionEnabled(this)
        motionDetectionEnabled = AppPreferences.getMotionDetectionEnabled(this)
        objectDetectionEnabled = AppPreferences.getObjectDetectionEnabled(this)
        webAuthEnabled = AppPreferences.getWebAuthEnabled(this)
        audioEnabled = AppPreferences.getAudioEnabled(this)
        motionDetector.updateSensitivity(AppPreferences.getMotionSensitivity(this))
        liteRtObjectDetector = LiteRtObjectDetector(this)
        eventCaptioner = EventCaptioner(this)

        // Setup light sensor for night mode
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
        
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        openGlView = OpenGlView(applicationContext)
        
        @Suppress("DEPRECATION")
        val layoutParams = WindowManager.LayoutParams(
            1, 1,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        layoutParams.gravity = Gravity.TOP or Gravity.START
        try {
            windowManager.addView(openGlView, layoutParams)
        } catch (e: Exception) {
            android.util.Log.e("CctvServerService", "Failed to add view. Permission issue?", e)
            e.printStackTrace()
        }
        openGlView.holder.addCallback(this)
        openGlView.holder.setFixedSize(640, 480)

        webServer = WebServer(this, getIpAddress(),
            imageProvider = {
                // Record the demand so the capture loop keeps running while somebody is
                // actually watching, and kick it immediately -- otherwise the first frame
                // after an idle period comes back as "Camera not ready".
                lastSnapshotRequestMs = System.currentTimeMillis()
                if (currentSnapshot.get() == null) {
                    onMain { takeSnapshot() }
                }
                currentSnapshot.get()
            },
            onSwitchCamera = {
                onMain {
                    if (::rtspServerCamera.isInitialized) {
                        try {
                            rtspServerCamera.switchCamera()
                        } catch (e: Exception) {
                            android.util.Log.e("CctvServerService", "switchCamera failed", e)
                        }
                    }
                }
            },
            onStartStream = {
                onMain {
                    if (isSurfaceCreated && (!::rtspServerCamera.isInitialized || !rtspServerCamera.isStreaming)) {
                        startStream()
                    }
                }
            },
            onStopStream = {
                onMain {
                    streamWatchdog.onUserStop()
                    if (::rtspServerCamera.isInitialized && rtspServerCamera.isStreaming) {
                        rtspServerCamera.stopStream()
                    }
                }
            },
            isStreaming = {
                if (::rtspServerCamera.isInitialized) rtspServerCamera.isStreaming else false
            },
            onCodecUpdate = { newCodec ->
                if (videoCodec != newCodec) {
                    videoCodec = newCodec
                    AppPreferences.setVideoCodec(this, newCodec)
                    onMain { restartStreamIfRunning() }
                }
            },
            getCurrentCodec = { videoCodec },
            getActiveCodec = { activeCodec },
            onResolutionUpdate = { w, h ->
                if (videoWidth != w || videoHeight != h) {
                    videoWidth = w
                    videoHeight = h
                    AppPreferences.setResolution(this, w, h)
                    onMain { restartStreamIfRunning() }
                }
            },
            getCurrentResolution = { 
                if (videoWidth == 0 && videoHeight == 0) "0x0" else "${videoWidth}x${videoHeight}"
            },
            getCameraRotation = { cameraRotation },
            getFlipHorizontal = { flipHorizontal },
            getFlipVertical = { flipVertical },
            getAuthEnabled = { authEnabled },
            // Read straight from preferences rather than the cached fields. The service
            // caches these at onCreate, but MainActivity seeds the generated password
            // afterwards on first run -- so the cached copy stayed empty, and an empty
            // expected password makes isAuthorized() fall open to avoid locking the
            // owner out. Net effect: a brand-new install served the dashboard
            // unauthenticated while telling the user it was protected.
            getUsername = { AppPreferences.getUsername(this) },
            getPassword = { AppPreferences.getPassword(this) },
            onSettingUpdate = { key, value -> applySetting(key, value) },
            getShowTimestamp = { showTimestamp },
            getShowDate = { showDate },
            getTimestampPosition = { timestampPosition },
            getTimestampSize = { timestampSize },
            getFlashlightEnabled = { flashlightEnabled },
            getNightModeEnabled = { nightModeEnabled },
            getForceSoftware = { encoderImplementation == EncoderImplementation.SOFTWARE },
            getEncoderImplementation = { encoderImplementation.storedValue },
            getActiveEncoderImplementation = { activeEncoderImplementation.storedValue },
            getCodecSupportJson = { CodecCapabilities.toJson(codecSupport) },
            getAdaptiveQualityEnabled = { adaptiveQualityEnabled },
            getThermalStatus = { thermalStatus },
            getQualityScalePercent = { qualityPlan.bitrateScalePercent },
            getQualityTrigger = { qualityPlan.trigger.name },
            getActiveSnapshotIntervalMs = { activeSnapshotIntervalMs },
            getIdleSnapshotIntervalMs = { idleSnapshotIntervalMs },
            getAnalysisWidth = { analysisWidth },
            getSnapshotJpegQuality = { snapshotJpegQuality },
            getBitrateKbps = { bitrateKbps },
            getActiveBitrateKbps = { activeBitrateKbps },
            getVideoFps = { videoFps },
            getKeyframeIntervalSeconds = { keyframeIntervalSeconds },
            getShowPreview = { showPreview },
            getDetectionEnabled = { detectionEnabled },
            getMotionDetectionEnabled = { motionDetectionEnabled },
            getObjectDetectionEnabled = { objectDetectionEnabled },
            getObjectDetectorReady = { liteRtObjectDetector.isReady() },
            onAuthUpdate = { enabled, username, password ->
                authEnabled = enabled
                authUsername = username
                authPassword = password
                AppPreferences.setAuthEnabled(this, enabled)
                AppPreferences.setUsername(this, username)
                AppPreferences.setPassword(this, password)
                onMain {
                    if (::rtspServerCamera.isInitialized && rtspServerCamera.isStreaming) {
                        if (enabled && username.isNotEmpty() && password.isNotEmpty()) {
                            rtspServerCamera.getStreamClient().setAuthorization(username, password)
                        } else {
                            rtspServerCamera.getStreamClient().setAuthorization("", "")
                        }
                    }
                }
            },
            listEventsJson = { sinceMs, limit -> eventStore.listEventsAsJson(sinceMs, limit) },
            getEventJson = { id -> eventStore.getEventAsJson(id) },
            getEventSnapshotFile = { id -> eventStore.getEventSnapshotFile(id) },
            getEventClipFile = { id -> eventStore.getEventClipFile(id) },
            onCreateTestEvent = {
                val event = eventStore.createTestEvent(currentSnapshot.get())
                event.toJsonObject().toString()
            },
            getBatteryLevel = { getBatteryLevel() },
            getWifiStrength = { getWifiStrength() },
            getWebAuthEnabled = { AppPreferences.getWebAuthEnabled(this) },
            getPipelineState = { streamWatchdog.state.wireName },
            getWatchdogRestarts = { streamWatchdog.restartCount },
            getLastPipelineError = { streamWatchdog.lastError }
        )
        webServer.start()
        registerCameraAvailabilityCallback()
        watchdogHandler.postDelayed(watchdogRunnable, WATCHDOG_TICK_INTERVAL_MS)
        snapshotHandler.post(snapshotRunnable)
        retentionHandler.post(retentionRunnable)
        adaptiveHandler.post(adaptiveRunnable)
    }

    private fun loadCaptureProfile() {
        activeSnapshotIntervalMs = AppPreferences.getActiveSnapshotIntervalMs(this)
        idleSnapshotIntervalMs = AppPreferences.getIdleSnapshotIntervalMs(this)
        analysisWidth = AppPreferences.getAnalysisWidth(this)
        snapshotJpegQuality = AppPreferences.getSnapshotJpegQuality(this)
    }

    /**
     * Applies one setting by key, from the dashboard's `/action/set-setting` or the app's
     * `ACTION_SET_SETTING`. Both share this so a key cannot work from one and not the other.
     *
     * Each branch assigns and persists synchronously on the calling thread, then posts
     * only the camera/view work. That ordering matters: the dashboard polls /status
     * immediately after a change, and an async assignment would make the toggle snap
     * back to its old value. On the main thread (the Intent path) [onMain] runs inline.
     */
    private fun applySetting(key: String, value: String) {
        when (key) {
            "camera_rotation" -> {
                val requested = value.toIntOrNull() ?: 0
                AppPreferences.setCameraRotation(this, requested)
                val sanitized = AppPreferences.getCameraRotation(this)
                if (cameraRotation != sanitized) {
                    cameraRotation = sanitized
                    onMain { restartStreamIfRunning() }
                }
            }
            // A flip changes only the camera render's matrix, so it applies to the
            // next frame without restarting the stream.
            "flip_horizontal" -> {
                flipHorizontal = value.toBoolean()
                AppPreferences.setFlipHorizontal(this, flipHorizontal)
                onMain { applyFlip() }
            }
            "flip_vertical" -> {
                flipVertical = value.toBoolean()
                AppPreferences.setFlipVertical(this, flipVertical)
                onMain { applyFlip() }
            }
            "show_timestamp" -> {
                showTimestamp = value.toBoolean()
                AppPreferences.setShowTimestamp(this, showTimestamp)
                onMain { applyTimestampOverlay() }
            }
            "show_date" -> {
                showDate = value.toBoolean()
                AppPreferences.setShowDate(this, showDate)
                onMain { applyTimestampOverlay() }
            }
            "timestamp_position" -> {
                timestampPosition = value
                AppPreferences.setTimestampPosition(this, timestampPosition)
                onMain { applyTimestampOverlay() }
            }
            "timestamp_size" -> {
                timestampSize = value
                AppPreferences.setTimestampSize(this, timestampSize)
                onMain { applyTimestampOverlay() }
            }
            "flashlight_enabled" -> {
                flashlightEnabled = value.toBoolean()
                AppPreferences.setFlashlightEnabled(this, flashlightEnabled)
                onMain { applyFlashlight() }
            }
            "night_mode_enabled" -> {
                nightModeEnabled = value.toBoolean()
                AppPreferences.setNightModeEnabled(this, nightModeEnabled)
                onMain { updateNightModeSensor() }
            }
            // Legacy key. Still accepted because NVR setups and scripts built
            // against the old dashboard send it, and silently ignoring it would
            // break them with no error to go on.
            "force_software" -> {
                AppPreferences.setForceSoftware(this, value.toBoolean())
                encoderImplementation = AppPreferences.getEncoderImplementation(this)
                onMain { restartStreamIfRunning() }
            }
            // Capture pipeline. None of these touch the encoder, so none of
            // them restart the stream -- the next tick simply uses the new value.
            "active_snapshot_interval_ms" -> {
                AppPreferences.setActiveSnapshotIntervalMs(
                    this, value.toIntOrNull() ?: CaptureProfile.DEFAULT_ACTIVE_INTERVAL_MS
                )
                loadCaptureProfile()
            }
            "idle_snapshot_interval_ms" -> {
                AppPreferences.setIdleSnapshotIntervalMs(
                    this, value.toIntOrNull() ?: CaptureProfile.DEFAULT_IDLE_INTERVAL_MS
                )
                loadCaptureProfile()
            }
            "analysis_width" -> {
                AppPreferences.setAnalysisWidth(
                    this, value.toIntOrNull() ?: CaptureProfile.DEFAULT_ANALYSIS_WIDTH
                )
                loadCaptureProfile()
            }
            "snapshot_jpeg_quality" -> {
                AppPreferences.setSnapshotJpegQuality(
                    this, value.toIntOrNull() ?: CaptureProfile.DEFAULT_JPEG_QUALITY
                )
                loadCaptureProfile()
            }
            "adaptive_quality_enabled" -> {
                adaptiveQualityEnabled = value.toBoolean()
                AppPreferences.setAdaptiveQualityEnabled(this, adaptiveQualityEnabled)
                // Takes effect without a restart: the bitrate is adjusted on the
                // fly, so turning this off simply restores the configured value.
                onMain { applyAdaptiveQuality() }
            }
            "encoder_implementation" -> {
                AppPreferences.setEncoderImplementation(
                    this,
                    EncoderImplementation.fromStored(value)
                )
                encoderImplementation = AppPreferences.getEncoderImplementation(this)
                onMain { restartStreamIfRunning() }
            }
            // Encoder tuning. Each of these can only take effect by preparing
            // the encoder again, so they all restart an in-flight stream.
            "bitrate_kbps" -> {
                val requested = value.toIntOrNull() ?: AppPreferences.BITRATE_AUTO
                AppPreferences.setBitrateKbps(this, requested)
                bitrateKbps = AppPreferences.getBitrateKbps(this)
                onMain { restartStreamIfRunning() }
            }
            "video_fps" -> {
                val requested = value.toIntOrNull() ?: EncoderProfile.DEFAULT_FPS
                AppPreferences.setVideoFps(this, requested)
                videoFps = AppPreferences.getVideoFps(this)
                onMain { restartStreamIfRunning() }
            }
            "keyframe_interval_seconds" -> {
                val requested = value.toIntOrNull()
                    ?: EncoderProfile.DEFAULT_KEYFRAME_INTERVAL_SECONDS
                AppPreferences.setKeyframeIntervalSeconds(this, requested)
                keyframeIntervalSeconds = AppPreferences.getKeyframeIntervalSeconds(this)
                onMain { restartStreamIfRunning() }
            }
            "show_preview" -> {
                showPreview = value.toBoolean()
                AppPreferences.setShowPreview(this, showPreview)
                onMain { updateOverlaySize() }
            }
            "audio_enabled" -> {
                audioEnabled = value.toBoolean()
                AppPreferences.setAudioEnabled(this, audioEnabled)
                // Re-declare the type BEFORE the stream comes back with audio:
                // the restart would otherwise open the microphone while the
                // service is still declared camera-only, which is the very
                // SecurityException the type is there to prevent.
                onMain {
                    applyForegroundServiceType()
                    restartStreamIfRunning()
                }
            }
            "web_auth_enabled" -> {
                webAuthEnabled = value.toBoolean()
                AppPreferences.setWebAuthEnabled(this, webAuthEnabled)
            }
            "detection_enabled" -> {
                detectionEnabled = value.toBoolean()
                AppPreferences.setDetectionEnabled(this, detectionEnabled)
            }
            "motion_detection_enabled" -> {
                motionDetectionEnabled = value.toBoolean()
                AppPreferences.setMotionDetectionEnabled(this, motionDetectionEnabled)
            }
            "object_detection_enabled" -> {
                objectDetectionEnabled = value.toBoolean()
                AppPreferences.setObjectDetectionEnabled(this, objectDetectionEnabled)
            }
            "motion_sensitivity" -> {
                value.toIntOrNull()?.let { sensitivity ->
                    AppPreferences.setMotionSensitivity(this, sensitivity)
                    motionDetector.updateSensitivity(sensitivity)
                }
            }
            "detection_cooldown_seconds" -> {
                value.toIntOrNull()?.let { seconds ->
                    AppPreferences.setDetectionCooldownSeconds(this, seconds)
                }
            }
            else -> android.util.Log.w("CctvServerService", "Ignoring unknown setting: $key")
        }
    }

    /**
     * Starts listening for thermal changes, where the platform supports it.
     *
     * `addThermalStatusListener` is API 29+ and minSdk here is 24, so on older devices
     * this is a documented no-op: [thermalStatus] stays NONE and only the battery half
     * of [AdaptiveQuality] ever fires. That is why the two conditions are evaluated
     * independently rather than as one combined score.
     */
    private fun startThermalMonitoring() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val manager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        powerManager = manager
        try {
            thermalStatus = manager.currentThermalStatus
            manager.addThermalStatusListener(thermalListener)
        } catch (e: Exception) {
            // Some vendor builds throw here rather than reporting NONE. A camera server
            // must not fail to start because it could not subscribe to a thermal feed.
            android.util.Log.w("CctvServerService", "Thermal monitoring unavailable", e)
        }
    }

    /** Callbacks arrive on the main thread, which is where the encoder must be touched. */
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        thermalStatus = status
        android.util.Log.d("CctvServerService", "Thermal status: $status")
        applyAdaptiveQuality()
    }

    private fun stopThermalMonitoring() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            powerManager?.removeThermalStatusListener(thermalListener)
        } catch (e: Exception) {
            android.util.Log.w("CctvServerService", "Could not remove thermal listener", e)
        }
        powerManager = null
    }

    /**
     * Re-evaluates the adaptive policy and applies it to a running stream.
     *
     * Uses `setVideoBitrateOnFly` rather than re-preparing the encoder. A restart would
     * drop every connected RTSP client, which is the opposite of what a viewer wants at
     * the moment the device is struggling.
     */
    private fun applyAdaptiveQuality() {
        val plan = if (adaptiveQualityEnabled) {
            AdaptiveQuality.plan(
                thermalStatus = thermalStatus,
                batteryPercent = getBatteryLevel(),
                charging = isCharging()
            )
        } else {
            AdaptiveQuality.UNRESTRICTED
        }

        val previous = qualityPlan
        qualityPlan = plan
        if (plan == previous) return

        if (!::rtspServerCamera.isInitialized || !rtspServerCamera.isStreaming) return
        if (activeBitrateKbps <= 0) return

        // activeBitrateKbps is what the encoder was prepared with, i.e. the unscaled
        // configured value, so successive plans scale from the same base rather than
        // compounding on each other.
        val target = AdaptiveQuality.scaleBitrateKbps(activeBitrateKbps, plan)
        try {
            rtspServerCamera.setVideoBitrateOnFly(EncoderProfile.kbpsToBps(target))
            android.util.Log.d(
                "CctvServerService",
                "Adaptive quality: ${plan.trigger} ${plan.bitrateScalePercent}% -> $target kbit/s"
            )
        } catch (e: Exception) {
            android.util.Log.w("CctvServerService", "Could not adjust bitrate on the fly", e)
        }
    }

    /**
     * Re-applies the current plan to a freshly started stream.
     *
     * [applyAdaptiveQuality] short-circuits when the plan has not changed, which is
     * exactly the case here -- the plan is the same, but the encoder underneath it is
     * new and back at its configured bitrate. Clearing the remembered plan first forces
     * the scale to be pushed again.
     */
    private fun reapplyAdaptiveQualityAfterStart() {
        qualityPlan = AdaptiveQuality.UNRESTRICTED
        applyAdaptiveQuality()
    }

    /**
     * Whether the device is on power.
     *
     * A permanently plugged-in phone is the normal deployment for this app, so a low
     * battery reading taken while it charges must not degrade the stream.
     */
    private fun isCharging(): Boolean {
        val batteryManager = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            ?: return false
        return batteryManager.isCharging
    }

    /**
     * Maps to RootEncoder's enum.
     *
     * The `when` is exhaustive over [EncoderImplementation], so adding a value there is
     * a compile error here rather than a silent fall-through to FIRST_COMPATIBLE_FOUND.
     */
    private fun codecTypeFor(implementation: EncoderImplementation): CodecUtil.CodecType =
        when (implementation) {
            EncoderImplementation.AUTO -> CodecUtil.CodecType.FIRST_COMPATIBLE_FOUND
            EncoderImplementation.HARDWARE -> CodecUtil.CodecType.HARDWARE
            EncoderImplementation.SOFTWARE -> CodecUtil.CodecType.SOFTWARE
            EncoderImplementation.CBR_PRIORITY -> CodecUtil.CodecType.CBR_PRIORITY
        }

    /** Restarts an in-flight stream so a changed encoder setting takes effect. Main thread only. */
    private fun restartStreamIfRunning() {
        if (::rtspServerCamera.isInitialized && rtspServerCamera.isStreaming) {
            rtspServerCamera.stopStream()
            startStream()
        }
    }

    private fun rebuildStreamForWatchdog() {
        if (!isSurfaceCreated) return
        if (::rtspServerCamera.isInitialized) {
            try {
                if (rtspServerCamera.isStreaming) {
                    rtspServerCamera.stopStream()
                }
            } catch (e: Exception) {
                android.util.Log.w("CctvServerService", "Error stopping stalled stream during watchdog rebuild", e)
            }
        }
        startStream()
    }

    private fun registerCameraAvailabilityCallback() {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val callback = object : CameraManager.AvailabilityCallback() {
                override fun onCameraAvailable(cameraId: String) {
                    streamWatchdog.onCameraAvailable(android.os.SystemClock.elapsedRealtime())
                }
            }
            cameraManager.registerAvailabilityCallback(callback, watchdogHandler)
            cameraAvailabilityCallback = callback
        } catch (e: Exception) {
            android.util.Log.w("CctvServerService", "Could not register camera availability callback", e)
        }
    }

    private fun unregisterCameraAvailabilityCallback() {
        val callback = cameraAvailabilityCallback ?: return
        cameraAvailabilityCallback = null
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            cameraManager?.unregisterAvailabilityCallback(callback)
        } catch (e: Exception) {
            android.util.Log.w("CctvServerService", "Could not unregister camera availability callback", e)
        }
    }

    private fun hasPermission(permission: String): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(this, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Battery percentage, or -1 if unavailable.
     *
     * Uses BatteryManager directly rather than a sticky-broadcast registration: /status
     * is polled every few seconds by every connected dashboard, and registering a
     * receiver per request is needless work.
     */
    private fun getBatteryLevel(): Int {
        val batteryManager = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return -1
        val capacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (capacity in 0..100) capacity else -1
    }

    /**
     * Wi-Fi signal as a percentage, or -1 when it cannot be determined.
     *
     * `WifiManager.connectionInfo` is deprecated and, on modern Android, returns a
     * placeholder RSSI to apps without location permission. Reporting -1 (rendered as
     * a dash) is honest; reporting a number derived from -127 is not.
     */
    @Suppress("DEPRECATION")
    private fun getWifiStrength(): Int {
        return try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return -1
            val rssi = wifiManager.connectionInfo?.rssi ?: return -1
            if (rssi == Int.MIN_VALUE || rssi <= -127) return -1
            WifiManager.calculateSignalLevel(rssi, 100).coerceIn(0, 100)
        } catch (e: Exception) {
            android.util.Log.w("CctvServerService", "Wi-Fi strength unavailable", e)
            -1
        }
    }

    private fun getIpAddress(): String {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = connectivityManager.activeNetwork
        val linkProperties = connectivityManager.getLinkProperties(activeNetwork)
        val ipv4Address = linkProperties?.linkAddresses?.firstOrNull { 
            it.address is Inet4Address && !it.address.isLoopbackAddress 
        }?.address?.hostAddress
        return ipv4Address ?: "0.0.0.0"
    }

    private fun takeSnapshot() {
        if (!isSurfaceCreated || !::openGlView.isInitialized || !openGlView.holder.surface.isValid) return
        try {
            openGlView.takePhoto { bitmap -> 
                val stream = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, snapshotJpegQuality, stream)
                val jpeg = stream.toByteArray()
                currentSnapshot.set(jpeg)
                runDetectionPipelineIfEnabled(jpeg)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Decodes a snapshot down to roughly [ANALYSIS_TARGET_WIDTH] for analysis.
     *
     * The frames arriving here are full stream resolution -- 1920x1080 in the default
     * setup -- and were previously decoded at full size twice a second, forever, while
     * detection was on. Nothing downstream needs that: the object detector resizes to its
     * own small input tensor anyway, and the motion detector scales down before
     * differencing. inSampleSize is a power of two, so this is a cheap decode-time
     * reduction rather than an extra scaling pass, and it cuts both decode cost and peak
     * bitmap memory by roughly the square of the factor.
     */
    private fun decodeForAnalysis(jpeg: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)

        val options = BitmapFactory.Options().apply {
            inSampleSize = CaptureProfile.sampleSizeFor(bounds.outWidth, analysisWidth)
        }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    }

    private fun runDetectionPipelineIfEnabled(snapshotJpeg: ByteArray) {
        if (!detectionEnabled || (!motionDetectionEnabled && !objectDetectionEnabled)) return

        detectionExecutor.execute {
            var bitmap: Bitmap? = null
            try {
                bitmap = decodeForAnalysis(snapshotJpeg) ?: return@execute

                if (motionDetectionEnabled) {
                    val motion = motionDetector.isMotionDetected(bitmap)
                    if (motion.first) {
                        maybeCreateDetectionEvent("motion", motion.second, snapshotJpeg)
                    }
                }

                if (objectDetectionEnabled) {
                    val detections = liteRtObjectDetector.detect(bitmap)

                    detections.filter { it.label == "person" }.maxByOrNull { it.score }?.let {
                        maybeCreateDetectionEvent("person", it.score.toDouble(), snapshotJpeg)
                    }

                    detections
                        .filter { it.label in ANIMAL_LABELS }
                        .maxByOrNull { it.score }
                        ?.let { maybeCreateDetectionEvent("animal", it.score.toDouble(), snapshotJpeg) }
                }
            } catch (e: Exception) {
                android.util.Log.e("CctvServerService", "Detection pipeline failed", e)
            } finally {
                // Decoded once per frame at up to 2 FPS -- without this the GC churn is
                // significant and shows up as dropped frames on low-end devices.
                bitmap?.recycle()
            }
        }
    }

    private fun maybeCreateDetectionEvent(type: String, score: Double, snapshotJpeg: ByteArray) {
        val now = System.currentTimeMillis()
        val lastAt = lastEventMsByType[type] ?: 0L
        val cooldownMs = AppPreferences.getDetectionCooldownSeconds(this) * 1000L
        if (now - lastAt < cooldownMs) return

        lastEventMsByType[type] = now
        val event = eventStore.createDetectionEvent(type, score, snapshotJpeg)
        captionEventInBackground(event.id, snapshotJpeg)
    }

    /**
     * Adds a Gemini Nano description to an event after the fact.
     *
     * Deliberately on its own single-thread executor rather than [detectionExecutor]:
     * inference can take seconds, and detection runs at up to 2 FPS. Sharing the executor
     * would stall the pipeline and drop events. Nothing here can fail the event -- it is
     * already stored by the time this runs.
     */
    private fun captionEventInBackground(eventId: String, snapshotJpeg: ByteArray) {
        val captioner = eventCaptioner ?: return
        if (!captioner.isPossiblySupported()) return

        captionExecutor.execute {
            var bitmap: Bitmap? = null
            try {
                bitmap = decodeForAnalysis(snapshotJpeg) ?: return@execute
                val caption = captioner.caption(bitmap) ?: return@execute
                eventStore.setCaption(eventId, caption)
            } catch (t: Throwable) {
                android.util.Log.w("CctvServerService", "Event captioning failed", t)
            } finally {
                bitmap?.recycle()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVER) {
            streamWatchdog.onUserStop()
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == "ACTION_SET_SETTING") {
            val key = intent.getStringExtra("setting_key")
            val value = intent.getStringExtra("setting_value")
            // Same handler as the dashboard. This used to honour web_auth_enabled only, so
            // every other key the app sends here (adaptive quality and the capture
            // pipeline) was saved but not applied until the service was next created.
            if (key != null && value != null) applySetting(key, value)
            return START_STICKY
        }

        if (intent?.action == "ACTION_SWITCH_CAMERA") {
            if (::rtspServerCamera.isInitialized) {
                try {
                    rtspServerCamera.switchCamera()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            return START_STICKY
        }

        if (intent?.action == "ACTION_TOGGLE_PREVIEW") {
            val show = intent.getBooleanExtra("show_preview", false)
            if (showPreview != show) {
                showPreview = show
                updateOverlaySize()
            }
            return START_STICKY
        }

        if (intent?.action == "ACTION_TOGGLE_FLASHLIGHT") {
            flashlightEnabled = intent.getBooleanExtra("flashlight_enabled", false)
            AppPreferences.setFlashlightEnabled(this, flashlightEnabled)
            applyFlashlight()
            return START_STICKY
        }

        if (intent?.action == "ACTION_TOGGLE_NIGHT_MODE") {
            nightModeEnabled = intent.getBooleanExtra("night_mode_enabled", false)
            AppPreferences.setNightModeEnabled(this, nightModeEnabled)
            updateNightModeSensor()
            return START_STICKY
        }

        val newVideoCodec = intent?.getStringExtra("video_codec") ?: AppPreferences.getVideoCodec(this)
        val newShowPreview = intent?.getBooleanExtra("show_preview", AppPreferences.getShowPreview(this)) ?: false
        val newWidth = intent?.getIntExtra("width", AppPreferences.getVideoWidth(this)) ?: 640
        val newHeight = intent?.getIntExtra("height", AppPreferences.getVideoHeight(this)) ?: 480
        val newCameraRotation = intent?.getIntExtra("camera_rotation", AppPreferences.getCameraRotation(this))
            ?: AppPreferences.getCameraRotation(this)
        // Read from preferences, not the Intent: the app persists the choice before
        // asking for a restart, and the four-way setting no longer fits a boolean extra.
        val newEncoderImplementation = AppPreferences.getEncoderImplementation(this)
        val newAuthEnabled = intent?.getBooleanExtra("auth_enabled", AppPreferences.getAuthEnabled(this)) ?: false
        val newAuthUsername = intent?.getStringExtra("auth_username") ?: AppPreferences.getUsername(this)
        val newAuthPassword = intent?.getStringExtra("auth_password") ?: AppPreferences.getPassword(this)
        val newShowTimestamp = intent?.getBooleanExtra("show_timestamp", AppPreferences.getShowTimestamp(this)) ?: false
        val newShowDate = intent?.getBooleanExtra("show_date", AppPreferences.getShowDate(this)) ?: false
        val newTimestampPosition = intent?.getStringExtra("timestamp_position") ?: AppPreferences.getTimestampPosition(this)
        val newTimestampSize = intent?.getStringExtra("timestamp_size") ?: AppPreferences.getTimestampSize(this)
        val newDetectionEnabled = intent?.getBooleanExtra("detection_enabled", AppPreferences.getDetectionEnabled(this)) ?: false
        val newMotionDetectionEnabled = intent?.getBooleanExtra("motion_detection_enabled", AppPreferences.getMotionDetectionEnabled(this)) ?: true
        val newObjectDetectionEnabled = intent?.getBooleanExtra("object_detection_enabled", AppPreferences.getObjectDetectionEnabled(this)) ?: true
        audioEnabled = intent?.getBooleanExtra("audio_enabled", AppPreferences.getAudioEnabled(this))
            ?: AppPreferences.getAudioEnabled(this)
        AppPreferences.setAudioEnabled(this, audioEnabled)
        motionDetector.updateSensitivity(AppPreferences.getMotionSensitivity(this))

        // The live-applied advanced settings, re-read for the same reason as the encoder
        // tuning below. "Reset advanced settings" in the app rewrites them all and then
        // sends a start Intent, and without this the service kept the old capture
        // cadence and adaptive policy until it was next created.
        loadCaptureProfile()
        flipHorizontal = AppPreferences.getFlipHorizontal(this)
        flipVertical = AppPreferences.getFlipVertical(this)
        val newAdaptiveQualityEnabled = AppPreferences.getAdaptiveQualityEnabled(this)
        if (adaptiveQualityEnabled != newAdaptiveQualityEnabled) {
            adaptiveQualityEnabled = newAdaptiveQualityEnabled
            applyAdaptiveQuality()
        }

        applyForegroundServiceType()

        // Encoder tuning is read straight from preferences rather than from Intent
        // extras. Both writers -- the app's advanced section and the dashboard's
        // /action/set-setting -- persist before asking for a restart, so preferences are
        // the single source, and adding three more extras to every start Intent would
        // only give the two paths a chance to disagree.
        val newBitrateKbps = AppPreferences.getBitrateKbps(this)
        val newVideoFps = AppPreferences.getVideoFps(this)
        val newKeyframeIntervalSeconds = AppPreferences.getKeyframeIntervalSeconds(this)

        // Initialize wrapper if needed
        if (!::rtspServerCamera.isInitialized) {
             rtspServerCamera = RtspServerCamera2(openGlView, this, 8554)
        }

        // If already streaming, check if we need to restart due to config change
        if (rtspServerCamera.isStreaming) {
            val encoderChanged = videoCodec != newVideoCodec ||
                videoWidth != newWidth ||
                videoHeight != newHeight ||
                cameraRotation != newCameraRotation ||
                encoderImplementation != newEncoderImplementation ||
                bitrateKbps != newBitrateKbps ||
                videoFps != newVideoFps ||
                keyframeIntervalSeconds != newKeyframeIntervalSeconds
            if (encoderChanged) {
                rtspServerCamera.stopStream()
            } else {
                if (showPreview != newShowPreview) {
                     showPreview = newShowPreview
                     updateOverlaySize()
                }
                // Update overlay settings even without full restart
                showTimestamp = newShowTimestamp
                showDate = newShowDate
                timestampPosition = newTimestampPosition
                timestampSize = newTimestampSize
                AppPreferences.setShowTimestamp(this, showTimestamp)
                AppPreferences.setShowDate(this, showDate)
                AppPreferences.setTimestampPosition(this, timestampPosition)
                AppPreferences.setTimestampSize(this, timestampSize)
                detectionEnabled = newDetectionEnabled
                motionDetectionEnabled = newMotionDetectionEnabled
                objectDetectionEnabled = newObjectDetectionEnabled
                AppPreferences.setDetectionEnabled(this, detectionEnabled)
                AppPreferences.setMotionDetectionEnabled(this, motionDetectionEnabled)
                AppPreferences.setObjectDetectionEnabled(this, objectDetectionEnabled)
                applyTimestampOverlay()
                return START_STICKY
            }
        }
        
        videoCodec = newVideoCodec
        videoWidth = newWidth
        videoHeight = newHeight
        cameraRotation = newCameraRotation
        encoderImplementation = newEncoderImplementation
        bitrateKbps = newBitrateKbps
        videoFps = newVideoFps
        keyframeIntervalSeconds = newKeyframeIntervalSeconds
        
        // Persist the settings
        AppPreferences.setVideoCodec(this, videoCodec)
        AppPreferences.setResolution(this, videoWidth, videoHeight)
        AppPreferences.setCameraRotation(this, cameraRotation)

        // Update auth settings
        authEnabled = newAuthEnabled
        authUsername = newAuthUsername
        authPassword = newAuthPassword
        AppPreferences.setAuthEnabled(this, authEnabled)
        AppPreferences.setUsername(this, authUsername)
        AppPreferences.setPassword(this, authPassword)

        // Update overlay settings
        showTimestamp = newShowTimestamp
        showDate = newShowDate
        timestampPosition = newTimestampPosition
        timestampSize = newTimestampSize
        AppPreferences.setShowTimestamp(this, showTimestamp)
        AppPreferences.setShowDate(this, showDate)
        AppPreferences.setTimestampPosition(this, timestampPosition)
        AppPreferences.setTimestampSize(this, timestampSize)

        detectionEnabled = newDetectionEnabled
        motionDetectionEnabled = newMotionDetectionEnabled
        objectDetectionEnabled = newObjectDetectionEnabled
        AppPreferences.setDetectionEnabled(this, detectionEnabled)
        AppPreferences.setMotionDetectionEnabled(this, motionDetectionEnabled)
        AppPreferences.setObjectDetectionEnabled(this, objectDetectionEnabled)

        // Update flashlight & night mode settings
        val newFlashlightEnabled = intent?.getBooleanExtra("flashlight_enabled", AppPreferences.getFlashlightEnabled(this)) ?: false
        val newNightModeEnabled = intent?.getBooleanExtra("night_mode_enabled", AppPreferences.getNightModeEnabled(this)) ?: false
        flashlightEnabled = newFlashlightEnabled
        nightModeEnabled = newNightModeEnabled
        AppPreferences.setFlashlightEnabled(this, flashlightEnabled)
        AppPreferences.setNightModeEnabled(this, nightModeEnabled)

        if (showPreview != newShowPreview) {
             showPreview = newShowPreview
             AppPreferences.setShowPreview(this, showPreview)
             updateOverlaySize()
        }

        if (isSurfaceCreated) {
            startStream()
        }

        // Apply flashlight and night mode after stream starts
        Handler(Looper.getMainLooper()).postDelayed({
            applyFlashlight()
            updateNightModeSensor()
        }, 1000)

        return START_STICKY
    }

    private fun startStream() {
        if (!isSurfaceCreated || !openGlView.holder.surface.isValid) return
        streamWatchdog.onStartRequested(android.os.SystemClock.elapsedRealtime())
        
        try {
            if (!::rtspServerCamera.isInitialized) {
                rtspServerCamera = RtspServerCamera2(openGlView, this, 8554)
            }
            
            if (!rtspServerCamera.isStreaming) {
                // Resolve max resolution if needed
                if (videoWidth == 0 || videoHeight == 0) {
                    val maxRes = getMaxCameraResolution()
                    videoWidth = maxRes.first
                    videoHeight = maxRes.second
                    android.util.Log.d("CctvServerService", "Max resolution detected: ${videoWidth}x${videoHeight}")
                }

                // Bitrate, frame rate and keyframe interval all live in EncoderProfile
                // so the arithmetic is unit tested rather than inlined here. Passing
                // videoCodec in matters: H.265 and AV1 reach the same picture at a
                // noticeably lower bitrate than H.264.
                val resolvedKbps = EncoderProfile.resolveBitrateKbps(
                    width = videoWidth,
                    height = videoHeight,
                    fps = videoFps,
                    codec = videoCodec,
                    manualKbps = bitrateKbps.takeIf { it != AppPreferences.BITRATE_AUTO }
                )
                val bitrate = EncoderProfile.kbpsToBps(resolvedKbps)

                // Audio is opt-in. Recording it forces the microphone foreground-service
                // type and the RECORD_AUDIO grant; a camera-only stream needs neither.
                if (audioEnabled && hasPermission(android.Manifest.permission.RECORD_AUDIO)) {
                    rtspServerCamera.prepareAudio(64 * 1024, 44100, true, false, false)
                } else {
                    rtspServerCamera.disableAudio()
                }

                // Check and set Codec
                val selectedCodec = when (videoCodec) {
                    "H265" -> VideoCodec.H265
                    "AV1" -> VideoCodec.AV1
                    // "VP9" was offered in both UIs but silently fell back to H.264.
                    // It is gone from the pickers; this branch only catches stale prefs.
                    else -> VideoCodec.H264
                }
                
                rtspServerCamera.setVideoCodec(selectedCodec)
                android.util.Log.d("CctvServerService", "Selected codec: $selectedCodec ($videoCodec)")

                // The user's choice is only honoured if the device has that kind of
                // encoder for this codec. Asking for HARDWARE on a device with only a
                // software AV1 encoder would fail prepareVideo and drop the stream all
                // the way to H.264, losing the codec as well as the implementation.
                // Falling back to AUTO keeps the codec and gives up only the preference.
                val support = codecSupport[videoCodec.uppercase()] ?: CodecSupport.NONE
                val effectiveImplementation = when {
                    support.supports(encoderImplementation) -> encoderImplementation
                    support.available -> {
                        android.util.Log.w(
                            "CctvServerService",
                            "No $encoderImplementation encoder for $videoCodec; using AUTO"
                        )
                        EncoderImplementation.AUTO
                    }
                    // Nothing known about this codec -- either it is genuinely
                    // unsupported or the probe failed. Try the user's choice anyway
                    // rather than pre-emptively overriding it; prepareVideo is the
                    // authority and the existing fallback handles a refusal.
                    else -> encoderImplementation
                }

                val codecType = codecTypeFor(effectiveImplementation)
                rtspServerCamera.forceCodecType(codecType, codecType)
                activeEncoderImplementation = effectiveImplementation
                android.util.Log.d("CctvServerService", "Codec type: $codecType")

                // Set authentication
                if (authEnabled && authUsername.isNotEmpty() && authPassword.isNotEmpty()) {
                    rtspServerCamera.getStreamClient().setAuthorization(authUsername, authPassword)
                    android.util.Log.d("CctvServerService", "RTSP auth enabled for user: $authUsername")
                } else {
                    rtspServerCamera.getStreamClient().setAuthorization("", "")
                    android.util.Log.d("CctvServerService", "RTSP auth disabled")
                }

                // Before prepareVideo: which camera axis is the picture's horizontal
                // depends on the rotation, and a rotation change comes through here.
                applyFlip()

                // The five-argument overload is (w, h, fps, bitrate, rotation) and
                // hard-codes a 2 second keyframe interval internally. The six-argument
                // one takes the interval explicitly -- that extra argument is the whole
                // reason for switching overloads, so keep the rotation argument last.
                if (rtspServerCamera.prepareVideo(
                        videoWidth, videoHeight, videoFps, bitrate, keyframeIntervalSeconds, cameraRotation
                    )
                ) {
                    rtspServerCamera.startStream()
                    streamWatchdog.onStreamStarted(android.os.SystemClock.elapsedRealtime())
                    applyTimestampOverlay()
                    activeCodec = videoCodec
                    activeBitrateKbps = resolvedKbps
                    // prepareVideo resets the encoder to its configured bitrate, so a
                    // stream started while the device is already hot must be scaled
                    // straight away rather than waiting for the next thermal callback.
                    reapplyAdaptiveQualityAfterStart()
                } else {
                    android.util.Log.w("CctvServerService", "Codec $selectedCodec preparation failed, falling back to H264")
                    rtspServerCamera.setVideoCodec(VideoCodec.H264)
                    // Recompute for H.264: the requested codec may have been given a
                    // lower bitrate for its better efficiency, and carrying that number
                    // over would leave the fallback stream visibly starved.
                    val fallbackKbps = EncoderProfile.resolveBitrateKbps(
                        width = videoWidth,
                        height = videoHeight,
                        fps = videoFps,
                        codec = "H264",
                        manualKbps = bitrateKbps.takeIf { it != AppPreferences.BITRATE_AUTO }
                    )
                    if (rtspServerCamera.prepareVideo(
                            videoWidth, videoHeight, videoFps,
                            EncoderProfile.kbpsToBps(fallbackKbps), keyframeIntervalSeconds, cameraRotation
                        )
                    ) {
                         rtspServerCamera.startStream()
                         streamWatchdog.onStreamStarted(android.os.SystemClock.elapsedRealtime())
                         applyTimestampOverlay()
                         // Record that THIS session fell back, but do NOT overwrite the
                         // user's stored choice. prepareVideo can fail transiently -- a
                         // quick stop/start was enough to drop a working H.265 stream --
                         // and persisting H264 silently threw away a setting the device
                         // is perfectly capable of honouring on the next attempt.
                         activeCodec = "H264"
                         activeBitrateKbps = fallbackKbps
                         reapplyAdaptiveQualityAfterStart()
                    } else {
                         // Nothing is streaming, so stop reporting a bitrate as though
                         // something were. /status feeds the dashboard's "currently N
                         // kbit/s" line, and leaving the last successful value there
                         // describes a stream that no longer exists.
                         activeBitrateKbps = 0
                         streamWatchdog.onError("Encoder prepareVideo failed", android.os.SystemClock.elapsedRealtime())
                         android.util.Log.e("CctvServerService", "H264 fallback preparation also failed.")
                    }
                }
            }
        } catch (e: Exception) {
            streamWatchdog.onError(e.message ?: e.javaClass.simpleName, android.os.SystemClock.elapsedRealtime())
            e.printStackTrace()
        }
    }

    /**
     * Applies [flipHorizontal] and [flipVertical] to the stream, snapshots and preview.
     *
     * This flips at the camera source rather than with the stream flip
     * (`setIsStreamHorizontalFlip`). The stream flip is applied after the filters, so it
     * would mirror the timestamp overlay text as well.
     */
    private fun applyFlip() {
        if (!::openGlView.isInitialized) return
        val (horizontal, vertical) =
            StreamFlip.cameraFlip(cameraRotation, flipHorizontal, flipVertical)
        openGlView.setCameraFlip(horizontal, vertical)
    }

    private fun applyTimestampOverlay() {
        if (!showTimestamp && !showDate) {
            timestampHandler.removeCallbacks(timestampRunnable)
            textFilter = null
            return
        }

        try {
            val filter = TextObjectFilterRender()
            if (::rtspServerCamera.isInitialized) {
                rtspServerCamera.getGlInterface().setFilter(filter)
            }

            val fontSize = getOverlayFontSize()
            filter.setText(buildTimestampString(), fontSize, Color.WHITE)

            // Scale must be set before position.
            val (streamW, streamH) =
                TimestampOverlay.effectiveResolution(videoWidth, videoHeight, cameraRotation)
            val geometry = TimestampOverlay.geometryFor(timestampPosition, timestampSize, streamW, streamH)
            filter.setScale(geometry.scaleX, geometry.scaleY)
            filter.setPosition(geometry.posX, geometry.posY)

            textFilter = filter
            timestampHandler.removeCallbacks(timestampRunnable)
            timestampHandler.post(timestampRunnable)
            android.util.Log.d("CctvServerService", "Timestamp overlay applied at $timestampPosition, size=$timestampSize")
        } catch (e: Exception) {
            android.util.Log.e("CctvServerService", "Failed to apply timestamp overlay", e)
        }
    }

    private fun updateTimestampText() {
        val filter = textFilter ?: return
        if (!showTimestamp && !showDate) return
        try {
            filter.setText(buildTimestampString(), getOverlayFontSize(), Color.WHITE)
        } catch (e: Exception) {
            // Ignore - filter may not be ready
        }
    }

    private fun getOverlayFontSize(): Float {
        return when (timestampSize) {
            "Small" -> 16f
            "Large" -> 30f
            else -> 22f  // Medium
        }
    }

    private fun buildTimestampString(): String {
        val now = Date()
        val parts = mutableListOf<String>()
        if (showDate) {
            parts.add(SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now))
        }
        if (showTimestamp) {
            parts.add(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(now))
        }
        return parts.joinToString(" ")
    }

    private fun getMaxCameraResolution(): Pair<Int, Int> {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager

            // Prefer the back camera rather than whichever id happens to be first --
            // on many devices id 0 is not the sensor actually being streamed, so the
            // "Max" resolution could be resolved from the wrong camera entirely.
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.firstOrNull() ?: return Pair(1920, 1080)

            val characteristics = cameraManager.getCameraCharacteristics(cameraId)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            // Use SurfaceTexture sizes — these are video-encoder compatible
            val sizes = map?.getOutputSizes(android.graphics.SurfaceTexture::class.java)
                ?: return Pair(1920, 1080)
            // Cap at 4K (3840x2160) to avoid encoder failures
            val maxPixels = 3840 * 2160
            val validSizes = sizes.filter { it.width * it.height <= maxPixels }
            val maxSize = (if (validSizes.isNotEmpty()) validSizes else sizes.toList())
                .maxByOrNull { it.width * it.height } ?: return Pair(1920, 1080)
            android.util.Log.d("CctvServerService", "Camera max video size: ${maxSize.width}x${maxSize.height}")
            return Pair(maxSize.width, maxSize.height)
        } catch (e: Exception) {
            android.util.Log.e("CctvServerService", "Failed to get max resolution", e)
            return Pair(1920, 1080)
        }
    }

    private fun applyFlashlight() {
        if (!::rtspServerCamera.isInitialized || !rtspServerCamera.isStreaming) return
        try {
            if (flashlightEnabled && !isLanternOn) {
                rtspServerCamera.enableLantern()
                isLanternOn = true
                android.util.Log.d("CctvServerService", "Flashlight ON")
            } else if (!flashlightEnabled && isLanternOn) {
                rtspServerCamera.disableLantern()
                isLanternOn = false
                android.util.Log.d("CctvServerService", "Flashlight OFF")
            }
        } catch (e: Exception) {
            android.util.Log.e("CctvServerService", "Failed to toggle flashlight", e)
        }
    }

    private val lightSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (!nightModeEnabled) return
            val lux = event?.values?.get(0) ?: return
            val shouldEnableFlash = lux < 10f
            if (shouldEnableFlash != isLanternOn) {
                flashlightEnabled = shouldEnableFlash
                applyFlashlight()
                android.util.Log.d("CctvServerService", "Night mode: lux=$lux, flash=${if (shouldEnableFlash) "ON" else "OFF"}")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun updateNightModeSensor() {
        sensorManager?.unregisterListener(lightSensorListener)
        if (nightModeEnabled && lightSensor != null) {
            sensorManager?.registerListener(
                lightSensorListener,
                lightSensor,
                SensorManager.SENSOR_DELAY_NORMAL
            )
            android.util.Log.d("CctvServerService", "Night mode sensor registered")
        } else {
            android.util.Log.d("CctvServerService", "Night mode sensor unregistered")
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        isSurfaceCreated = true
        startStream()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (::rtspServerCamera.isInitialized && !rtspServerCamera.isStreaming) {
             startStream()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        isSurfaceCreated = false
        if (::rtspServerCamera.isInitialized && rtspServerCamera.isStreaming) {
            rtspServerCamera.stopStream()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        streamWatchdog.onUserStop()
        watchdogHandler.removeCallbacks(watchdogRunnable)
        unregisterCameraAvailabilityCallback()
        snapshotHandler.removeCallbacks(snapshotRunnable)
        retentionHandler.removeCallbacks(retentionRunnable)
        timestampHandler.removeCallbacks(timestampRunnable)
        // Adaptive-quality teardown. These two lines used to sit in
        // updateNightModeSensor(), which runs a second after every start Intent, so
        // the thermal listener and the periodic re-check were switched off almost as
        // soon as the service started -- and never removed when it was destroyed.
        adaptiveHandler.removeCallbacks(adaptiveRunnable)
        stopThermalMonitoring()
        detectionExecutor.shutdownNow()
        captionExecutor.shutdownNow()
        eventCaptioner?.close()
        if (::liteRtObjectDetector.isInitialized) liteRtObjectDetector.close()
        sensorManager?.unregisterListener(lightSensorListener)
        
        webServer.stop()
        
        if (::rtspServerCamera.isInitialized) { 
            try {
                if (rtspServerCamera.isStreaming) {
                    rtspServerCamera.stopStream()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        
        if (::openGlView.isInitialized) {
            try {
                windowManager.removeView(openGlView)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun updateOverlaySize() {
        if (!::openGlView.isInitialized) return
        
        val layoutParams = openGlView.layoutParams as WindowManager.LayoutParams
        if (showPreview) {
             layoutParams.width = 320
             layoutParams.height = 240
        } else {
             layoutParams.width = 1
             layoutParams.height = 1
        }
        windowManager.updateViewLayout(openGlView, layoutParams)
    }

    /**
     * The foreground-service notification. A small icon is mandatory -- without one the
     * notification renders blank or is dropped outright, which for a camera that is
     * recording is both a usability and a transparency problem.
     */
    /**
     * (Re-)declares which restricted resources this foreground service touches.
     *
     * The declared type must cover every one of them: recording audio under a
     * camera-only type throws SecurityException on Android 14+. Calling
     * startForeground again on an already-foreground service updates the type in
     * place, which is what lets the audio toggle take effect without a restart.
     */
    private fun applyForegroundServiceType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (audioEnabled) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, buildNotification(), serviceType)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): android.app.Notification {
        val contentIntent = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = android.app.PendingIntent.getService(
            this,
            1,
            Intent(this, CctvServerService::class.java).setAction(ACTION_STOP_SERVER),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cctv)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "CCTV Server Channel",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }

    // ConnectChecker methods
    override fun onConnectionStarted(url: String) {
        android.util.Log.d("CctvServerService", "Connection started: $url")
    }

    override fun onConnectionSuccess() {
        streamWatchdog.onMediaActivity(android.os.SystemClock.elapsedRealtime())
        android.util.Log.d("CctvServerService", "Connection success")
    }

    override fun onConnectionFailed(reason: String) {
        streamWatchdog.onError(reason, android.os.SystemClock.elapsedRealtime())
        android.util.Log.e("CctvServerService", "Connection failed: $reason")
    }

    override fun onNewBitrate(bitrate: Long) {
        if (bitrate > 0L) {
            streamWatchdog.onMediaActivity(android.os.SystemClock.elapsedRealtime())
        }
        android.util.Log.d("CctvServerService", "New bitrate: $bitrate")
    }

    override fun onDisconnect() {
        streamWatchdog.onViewerDisconnected(android.os.SystemClock.elapsedRealtime())
        android.util.Log.d("CctvServerService", "Disconnected")
    }

    override fun onAuthError() {
        android.util.Log.e("CctvServerService", "Auth error")
    }

    override fun onAuthSuccess() {
        android.util.Log.d("CctvServerService", "Auth success")
    }
}