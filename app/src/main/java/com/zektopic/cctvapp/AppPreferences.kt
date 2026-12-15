package com.zektopic.cctvapp

import android.content.Context
import android.content.SharedPreferences

/**
 * Centralized SharedPreferences helper for persisting user settings
 * across app restarts, service restarts, and device reboots.
 */
object AppPreferences {

    private const val PREFS_NAME = "cctv_app_prefs"

    private const val KEY_VIDEO_CODEC = "video_codec"
    private const val KEY_VIDEO_WIDTH = "video_width"
    private const val KEY_VIDEO_HEIGHT = "video_height"
    private const val KEY_FORCE_SOFTWARE = "force_software"
    private const val KEY_SHOW_PREVIEW = "show_preview"

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * Calls [listener] on the main thread whenever a setting changes, whoever wrote it --
     * including the service applying a change made from the web dashboard.
     *
     * SharedPreferences holds listeners weakly, so the caller must keep its own reference
     * for as long as it stays registered.
     */
    fun registerChangeListener(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }

    // --- Video Codec ---
    fun getVideoCodec(context: Context): String =
        prefs(context).getString(KEY_VIDEO_CODEC, "H264") ?: "H264"

    fun setVideoCodec(context: Context, codec: String) {
        prefs(context).edit().putString(KEY_VIDEO_CODEC, codec).apply()
    }

    // --- Resolution ---
    fun getVideoWidth(context: Context): Int =
        prefs(context).getInt(KEY_VIDEO_WIDTH, 640)

    fun getVideoHeight(context: Context): Int =
        prefs(context).getInt(KEY_VIDEO_HEIGHT, 480)

    fun setResolution(context: Context, width: Int, height: Int) {
        prefs(context).edit()
            .putInt(KEY_VIDEO_WIDTH, width)
            .putInt(KEY_VIDEO_HEIGHT, height)
            .apply()
    }

    // --- Camera rotation ---
    private const val KEY_CAMERA_ROTATION = "camera_rotation"

    /** Allowed sensor/encoder rotations in degrees. */
    val CAMERA_ROTATIONS = intArrayOf(0, 90, 180, 270)

    /** Rotation applied to the encoded stream. Defaults to 0 (no rotation). */
    fun getCameraRotation(context: Context): Int {
        val stored = prefs(context).getInt(KEY_CAMERA_ROTATION, 0)
        return if (stored in CAMERA_ROTATIONS) stored else 0
    }

    fun setCameraRotation(context: Context, degrees: Int) {
        val value = if (degrees in CAMERA_ROTATIONS) degrees else 0
        prefs(context).edit().putInt(KEY_CAMERA_ROTATION, value).apply()
    }

    // --- Picture flip ---
    // In the picture as viewers see it, after rotation. See StreamFlip for how these map
    // onto the camera.
    private const val KEY_FLIP_HORIZONTAL = "flip_horizontal"
    private const val KEY_FLIP_VERTICAL = "flip_vertical"

    /** Mirror left and right. Undoes a mirrored front camera. Off by default. */
    fun getFlipHorizontal(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLIP_HORIZONTAL, false)

    fun setFlipHorizontal(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLIP_HORIZONTAL, enabled).apply()
    }

    /** Mirror top and bottom. Off by default. */
    fun getFlipVertical(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLIP_VERTICAL, false)

    fun setFlipVertical(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLIP_VERTICAL, enabled).apply()
    }

    // --- Encoder implementation ---
    private const val KEY_ENCODER_IMPLEMENTATION = "encoder_implementation"

    /**
     * Which MediaCodec implementation to build the encoder from.
     *
     * Installs that predate this setting have only the old `force_software` boolean, so
     * it is read as the fallback. That keeps a user who had turned the switch on still
     * on the software encoder, and everyone else on the search they had before.
     */
    fun getEncoderImplementation(context: Context): EncoderImplementation {
        val preferences = prefs(context)
        val stored = preferences.getString(KEY_ENCODER_IMPLEMENTATION, null)
        if (stored != null) return EncoderImplementation.fromStored(stored)
        return EncoderImplementation.fromLegacyForceSoftware(
            preferences.getBoolean(KEY_FORCE_SOFTWARE, false)
        )
    }

    fun setEncoderImplementation(context: Context, implementation: EncoderImplementation) {
        prefs(context).edit()
            .putString(KEY_ENCODER_IMPLEMENTATION, implementation.storedValue)
            // Keep the retired flag consistent rather than stale. The dashboard's
            // /status still reports forceSoftware for existing NVR scripts, and a
            // contradiction between the two would be worse than carrying the key.
            .putBoolean(KEY_FORCE_SOFTWARE, implementation == EncoderImplementation.SOFTWARE)
            .apply()
    }

    /** Retained for /status and the legacy `force_software` dashboard key. */
    fun getForceSoftware(context: Context): Boolean =
        getEncoderImplementation(context) == EncoderImplementation.SOFTWARE

    fun setForceSoftware(context: Context, force: Boolean) {
        setEncoderImplementation(context, EncoderImplementation.fromLegacyForceSoftware(force))
    }

    // --- Show Preview ---
    fun getShowPreview(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_PREVIEW, false)

    fun setShowPreview(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_PREVIEW, show).apply()
    }

    // --- RTSP Authentication ---
    private const val KEY_AUTH_ENABLED = "rtsp_auth_enabled"
    private const val KEY_AUTH_USERNAME = "rtsp_username"
    private const val KEY_AUTH_PASSWORD = "rtsp_password"

    fun getAuthEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTH_ENABLED, false)

    fun setAuthEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTH_ENABLED, enabled).apply()
    }

    fun getUsername(context: Context): String =
        prefs(context).getString(KEY_AUTH_USERNAME, "") ?: ""

    fun setUsername(context: Context, username: String) {
        prefs(context).edit().putString(KEY_AUTH_USERNAME, username).apply()
    }

    fun getPassword(context: Context): String =
        prefs(context).getString(KEY_AUTH_PASSWORD, "") ?: ""

    fun setPassword(context: Context, password: String) {
        prefs(context).edit().putString(KEY_AUTH_PASSWORD, password).apply()
    }

    // --- Timestamp Overlay ---
    private const val KEY_SHOW_TIMESTAMP = "show_timestamp"
    private const val KEY_SHOW_DATE = "show_date"
    private const val KEY_TIMESTAMP_POSITION = "timestamp_position"

    fun getShowTimestamp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_TIMESTAMP, false)

    fun setShowTimestamp(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_TIMESTAMP, show).apply()
    }

    fun getShowDate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_DATE, false)

    fun setShowDate(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_DATE, show).apply()
    }

    fun getTimestampPosition(context: Context): String =
        prefs(context).getString(KEY_TIMESTAMP_POSITION, "Top Left") ?: "Top Left"

    fun setTimestampPosition(context: Context, position: String) {
        prefs(context).edit().putString(KEY_TIMESTAMP_POSITION, position).apply()
    }

    private const val KEY_TIMESTAMP_SIZE = "timestamp_size"

    fun getTimestampSize(context: Context): String =
        prefs(context).getString(KEY_TIMESTAMP_SIZE, "Medium") ?: "Medium"

    fun setTimestampSize(context: Context, size: String) {
        prefs(context).edit().putString(KEY_TIMESTAMP_SIZE, size).apply()
    }

    // --- Flashlight & Night Mode ---
    private const val KEY_FLASHLIGHT_ENABLED = "flashlight_enabled"
    private const val KEY_NIGHT_MODE_ENABLED = "night_mode_enabled"

    fun getFlashlightEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLASHLIGHT_ENABLED, false)

    fun setFlashlightEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLASHLIGHT_ENABLED, enabled).apply()
    }

    fun getNightModeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NIGHT_MODE_ENABLED, false)

    fun setNightModeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NIGHT_MODE_ENABLED, enabled).apply()
    }

    // --- Detection ---
    private const val KEY_DETECTION_ENABLED = "detection_enabled"
    private const val KEY_MOTION_DETECTION_ENABLED = "motion_detection_enabled"
    private const val KEY_OBJECT_DETECTION_ENABLED = "object_detection_enabled"

    fun getDetectionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DETECTION_ENABLED, false)

    fun setDetectionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DETECTION_ENABLED, enabled).apply()
    }

    fun getMotionDetectionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MOTION_DETECTION_ENABLED, true)

    fun setMotionDetectionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MOTION_DETECTION_ENABLED, enabled).apply()
    }

    fun getObjectDetectionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OBJECT_DETECTION_ENABLED, true)

    fun setObjectDetectionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OBJECT_DETECTION_ENABLED, enabled).apply()
    }

    // --- Detection tuning ---
    private const val KEY_MOTION_SENSITIVITY = "motion_sensitivity"
    private const val KEY_DETECTION_COOLDOWN_SECONDS = "detection_cooldown_seconds"

    const val DEFAULT_MOTION_SENSITIVITY = 5
    const val DEFAULT_DETECTION_COOLDOWN_SECONDS = 10

    /** 1 (least sensitive) .. 10 (most sensitive). */
    fun getMotionSensitivity(context: Context): Int =
        prefs(context).getInt(KEY_MOTION_SENSITIVITY, DEFAULT_MOTION_SENSITIVITY).coerceIn(1, 10)

    fun setMotionSensitivity(context: Context, sensitivity: Int) {
        prefs(context).edit().putInt(KEY_MOTION_SENSITIVITY, sensitivity.coerceIn(1, 10)).apply()
    }

    /** Minimum gap between two events of the same type, in seconds. */
    fun getDetectionCooldownSeconds(context: Context): Int =
        prefs(context).getInt(KEY_DETECTION_COOLDOWN_SECONDS, DEFAULT_DETECTION_COOLDOWN_SECONDS)
            .coerceIn(1, 600)

    fun setDetectionCooldownSeconds(context: Context, seconds: Int) {
        prefs(context).edit()
            .putInt(KEY_DETECTION_COOLDOWN_SECONDS, seconds.coerceIn(1, 600))
            .apply()
    }

    // --- Web dashboard security ---
    private const val KEY_WEB_AUTH_ENABLED = "web_auth_enabled"
    private const val KEY_CREDENTIALS_SEEDED = "credentials_seeded"

    /**
     * Whether the dashboard on port 8080 requires HTTP Basic auth.
     *
     * Defaults to true: the dashboard exposes the live camera and every setting, so
     * "open to the whole LAN" is not a safe default. Users who want the old behaviour
     * can turn it off in the app or from the dashboard itself.
     */
    fun getWebAuthEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WEB_AUTH_ENABLED, true)

    fun setWebAuthEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEB_AUTH_ENABLED, enabled).apply()
    }

    /**
     * Seeds a username and a strong generated password the first time the app runs with
     * dashboard auth enabled, and returns the generated password so the caller can show
     * it. Returns null if credentials already exist -- without this, enabling auth by
     * default would lock users out of their own camera with no way back in.
     */
    fun seedCredentialsIfMissing(context: Context): String? {
        val preferences = prefs(context)
        if (preferences.getBoolean(KEY_CREDENTIALS_SEEDED, false)) return null
        if (getUsername(context).isNotEmpty() && getPassword(context).isNotEmpty()) {
            preferences.edit().putBoolean(KEY_CREDENTIALS_SEEDED, true).apply()
            return null
        }

        val password = WebAuth.generatePassword(16)
        preferences.edit()
            .putString(KEY_AUTH_USERNAME, "admin")
            .putString(KEY_AUTH_PASSWORD, password)
            .putBoolean(KEY_CREDENTIALS_SEEDED, true)
            .apply()
        return password
    }

    // --- Audio ---
    private const val KEY_AUDIO_ENABLED = "audio_enabled"

    /**
     * Off by default. Enabling it makes the service claim the microphone
     * foreground-service type and require the RECORD_AUDIO grant.
     */
    fun getAudioEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUDIO_ENABLED, false)

    fun setAudioEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUDIO_ENABLED, enabled).apply()
    }

    // --- Startup behaviour ---
    private const val KEY_START_ON_BOOT = "start_on_boot"
    private const val KEY_AUTO_START_ON_LAUNCH = "auto_start_on_launch"

    /** Off by default: a camera server should not silently start itself after a reboot. */
    fun getStartOnBoot(context: Context): Boolean =
        prefs(context).getBoolean(KEY_START_ON_BOOT, false)

    fun setStartOnBoot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_START_ON_BOOT, enabled).apply()
    }

    /** Off by default: opening the app should not immediately begin streaming. */
    fun getAutoStartOnLaunch(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_START_ON_LAUNCH, false)

    fun setAutoStartOnLaunch(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START_ON_LAUNCH, enabled).apply()
    }

    // --- Encoder tuning (advanced) ---
    private const val KEY_BITRATE_KBPS = "bitrate_kbps"
    private const val KEY_VIDEO_FPS = "video_fps"
    private const val KEY_KEYFRAME_INTERVAL_SECONDS = "keyframe_interval_seconds"

    /** Stored value meaning "let [EncoderProfile] pick from the resolution and codec". */
    const val BITRATE_AUTO = 0

    /**
     * Hand-pinned bitrate in kbit/s, or [BITRATE_AUTO].
     *
     * Auto is the default, so an install that never opens the advanced section keeps
     * getting a bitrate derived from what it is actually streaming.
     */
    fun getBitrateKbps(context: Context): Int {
        val stored = prefs(context).getInt(KEY_BITRATE_KBPS, BITRATE_AUTO)
        if (stored == BITRATE_AUTO) return BITRATE_AUTO
        return stored.coerceIn(EncoderProfile.MIN_BITRATE_KBPS, EncoderProfile.MAX_BITRATE_KBPS)
    }

    fun setBitrateKbps(context: Context, kbps: Int) {
        val value = if (kbps == BITRATE_AUTO) {
            BITRATE_AUTO
        } else {
            kbps.coerceIn(EncoderProfile.MIN_BITRATE_KBPS, EncoderProfile.MAX_BITRATE_KBPS)
        }
        prefs(context).edit().putInt(KEY_BITRATE_KBPS, value).apply()
    }

    fun getVideoFps(context: Context): Int =
        EncoderProfile.sanitizeFps(
            prefs(context).getInt(KEY_VIDEO_FPS, EncoderProfile.DEFAULT_FPS)
        )

    fun setVideoFps(context: Context, fps: Int) {
        prefs(context).edit().putInt(KEY_VIDEO_FPS, EncoderProfile.sanitizeFps(fps)).apply()
    }

    fun getKeyframeIntervalSeconds(context: Context): Int =
        EncoderProfile.sanitizeKeyframeIntervalSeconds(
            prefs(context).getInt(
                KEY_KEYFRAME_INTERVAL_SECONDS,
                EncoderProfile.DEFAULT_KEYFRAME_INTERVAL_SECONDS
            )
        )

    fun setKeyframeIntervalSeconds(context: Context, seconds: Int) {
        prefs(context).edit()
            .putInt(
                KEY_KEYFRAME_INTERVAL_SECONDS,
                EncoderProfile.sanitizeKeyframeIntervalSeconds(seconds)
            )
            .apply()
    }

    // --- Adaptive quality (advanced) ---
    private const val KEY_ADAPTIVE_QUALITY = "adaptive_quality_enabled"

    /**
     * Whether the stream steps down when the device overheats or the battery runs low.
     *
     * **Off by default.** A phone acting as a fixed camera is expected to run hot: nobody
     * is holding it, it is usually on mains power, and a predictable bitrate is worth
     * more than a cool chassis.
     *
     * A camera phone is also rarely doing only camera work. On the Galaxy M21 this was
     * measured on, the device runs BOINC around the clock -- load average 26 on eight
     * cores -- and consequently sits at THERMAL_STATUS_SEVERE permanently. That is the
     * deployment working as intended, not a fault, and an on-by-default policy would
     * have read it as a reason to pin the camera to half its configured bitrate forever.
     * The stream is not the workload that should yield.
     *
     * Worth turning on when a device genuinely cannot sustain the load. Once the platform
     * is throttling, the SoC is already dropping clocks, the encoder starts missing its
     * deadlines, and the stream stutters in a way that looks like a network fault;
     * backing the bitrate off keeps a lower-quality stream running smoothly instead.
     * That is a trade-off worth offering, not one worth making on the user's behalf.
     */
    fun getAdaptiveQualityEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ADAPTIVE_QUALITY, false)

    fun setAdaptiveQualityEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ADAPTIVE_QUALITY, enabled).apply()
    }

    // --- Capture pipeline (advanced) ---
    private const val KEY_ACTIVE_SNAPSHOT_INTERVAL_MS = "active_snapshot_interval_ms"
    private const val KEY_IDLE_SNAPSHOT_INTERVAL_MS = "idle_snapshot_interval_ms"
    private const val KEY_ANALYSIS_WIDTH = "analysis_width"
    private const val KEY_SNAPSHOT_JPEG_QUALITY = "snapshot_jpeg_quality"

    fun getActiveSnapshotIntervalMs(context: Context): Int =
        CaptureProfile.sanitizeActiveIntervalMs(
            prefs(context).getInt(
                KEY_ACTIVE_SNAPSHOT_INTERVAL_MS,
                CaptureProfile.DEFAULT_ACTIVE_INTERVAL_MS
            )
        )

    fun setActiveSnapshotIntervalMs(context: Context, ms: Int) {
        prefs(context).edit()
            .putInt(KEY_ACTIVE_SNAPSHOT_INTERVAL_MS, CaptureProfile.sanitizeActiveIntervalMs(ms))
            .apply()
    }

    /** Clamped against the active interval, which must never be the slower of the two. */
    fun getIdleSnapshotIntervalMs(context: Context): Int =
        CaptureProfile.sanitizeIdleIntervalMs(
            prefs(context).getInt(
                KEY_IDLE_SNAPSHOT_INTERVAL_MS,
                CaptureProfile.DEFAULT_IDLE_INTERVAL_MS
            ),
            getActiveSnapshotIntervalMs(context)
        )

    fun setIdleSnapshotIntervalMs(context: Context, ms: Int) {
        prefs(context).edit()
            .putInt(
                KEY_IDLE_SNAPSHOT_INTERVAL_MS,
                CaptureProfile.sanitizeIdleIntervalMs(ms, getActiveSnapshotIntervalMs(context))
            )
            .apply()
    }

    fun getAnalysisWidth(context: Context): Int =
        CaptureProfile.sanitizeAnalysisWidth(
            prefs(context).getInt(KEY_ANALYSIS_WIDTH, CaptureProfile.DEFAULT_ANALYSIS_WIDTH)
        )

    fun setAnalysisWidth(context: Context, width: Int) {
        prefs(context).edit()
            .putInt(KEY_ANALYSIS_WIDTH, CaptureProfile.sanitizeAnalysisWidth(width))
            .apply()
    }

    fun getSnapshotJpegQuality(context: Context): Int =
        CaptureProfile.sanitizeJpegQuality(
            prefs(context).getInt(KEY_SNAPSHOT_JPEG_QUALITY, CaptureProfile.DEFAULT_JPEG_QUALITY)
        )

    fun setSnapshotJpegQuality(context: Context, quality: Int) {
        prefs(context).edit()
            .putInt(KEY_SNAPSHOT_JPEG_QUALITY, CaptureProfile.sanitizeJpegQuality(quality))
            .apply()
    }

    // --- Advanced settings ---
    private const val KEY_ADVANCED_UNLOCKED = "advanced_unlocked"

    /**
     * Whether the hidden Advanced section is revealed in the app UI.
     *
     * This gates *visibility only*, never behaviour. Every advanced setting has a
     * default that reproduces the previous hard-coded value, so a locked install and a
     * freshly unlocked one stream identically until something is actually changed.
     */
    fun getAdvancedUnlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ADVANCED_UNLOCKED, false)

    fun setAdvancedUnlocked(context: Context, unlocked: Boolean) {
        prefs(context).edit().putBoolean(KEY_ADVANCED_UNLOCKED, unlocked).apply()
    }

    /**
     * Clears every advanced tuning value so the app returns to its stock behaviour.
     *
     * Deliberately leaves [KEY_ADVANCED_UNLOCKED] alone: a user who resets a bad encoder
     * setting almost certainly still wants the section they reset it from.
     */
    // --- Discovered encoder resolution ceilings ---
    private const val KEY_ENCODER_MAX_W_PREFIX = "encoder_max_w_"
    private const val KEY_ENCODER_MAX_H_PREFIX = "encoder_max_h_"

    /**
     * Previously discovered maximum encoder size for [codec], or `null` if unknown.
     * Persisted when a larger resolution fails `prepareVideo` and a smaller one succeeds,
     * so future starts skip known-unsupported sizes immediately.
     */
    fun getEncoderMaxResolution(context: Context, codec: String): ResolutionLadder.Size? {
        val key = codec.uppercase()
        val p = prefs(context)
        val w = p.getInt(KEY_ENCODER_MAX_W_PREFIX + key, 0)
        val h = p.getInt(KEY_ENCODER_MAX_H_PREFIX + key, 0)
        return if (w > 0 && h > 0) ResolutionLadder.Size(w, h) else null
    }

    fun setEncoderMaxResolution(context: Context, codec: String, size: ResolutionLadder.Size) {
        if (size.width <= 0 || size.height <= 0) return
        val key = codec.uppercase()
        prefs(context).edit()
            .putInt(KEY_ENCODER_MAX_W_PREFIX + key, size.width)
            .putInt(KEY_ENCODER_MAX_H_PREFIX + key, size.height)
            .apply()
    }

    fun clearEncoderMaxResolutions(context: Context) {
        val editor = prefs(context).edit()
        for (codec in CodecCapabilities.CODECS) {
            editor.remove(KEY_ENCODER_MAX_W_PREFIX + codec)
            editor.remove(KEY_ENCODER_MAX_H_PREFIX + codec)
        }
        editor.apply()
    }

    fun resetAdvancedSettings(context: Context) {
        val editor = prefs(context).edit()
        ADVANCED_KEYS.forEach { editor.remove(it) }
        editor.apply()
        clearEncoderMaxResolutions(context)
    }

    /**
     * Every key [resetAdvancedSettings] clears. Kept as one list so a new advanced
     * setting cannot be added without a deliberate decision about the reset path.
     */
    private val ADVANCED_KEYS = listOf(
        KEY_FORCE_SOFTWARE,
        KEY_ENCODER_IMPLEMENTATION,
        KEY_BITRATE_KBPS,
        KEY_VIDEO_FPS,
        KEY_KEYFRAME_INTERVAL_SECONDS,
        KEY_ADAPTIVE_QUALITY,
        KEY_ACTIVE_SNAPSHOT_INTERVAL_MS,
        KEY_IDLE_SNAPSHOT_INTERVAL_MS,
        KEY_ANALYSIS_WIDTH,
        KEY_SNAPSHOT_JPEG_QUALITY
    )
}
