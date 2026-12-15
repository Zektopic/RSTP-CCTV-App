package com.zektopic.cctvapp

/**
 * Decides how [BootReceiver] should start [CctvServerService] after `BOOT_COMPLETED`.
 *
 * Kept pure Kotlin (no Android framework calls) so the SDK-level and permission matrix
 * can be verified directly on the JVM.
 */
object BootPolicy {

    /** Android 11 (API 30) introduced background camera foreground-service restrictions. */
    const val TRAMPOLINE_MIN_SDK = 30

    enum class Action {
        /** Start-on-boot is disabled or camera permission is missing. */
        IGNORE,
        /** Android 10 and below: start the foreground service directly from the receiver. */
        START_DIRECT,
        /**
         * Android 11+: launch an invisible foreground trampoline activity using the
         * "Display over other apps" background-activity-launch exemption, which then
         * starts the camera foreground service while foregrounded.
         */
        LAUNCH_TRAMPOLINE,
        /**
         * Android 11+ without overlay permission: background launch is blocked by the OS,
         * so post a tap-to-resume notification instead of crashing.
         */
        NOTIFY_RESUME
    }

    fun decide(
        startOnBoot: Boolean,
        hasCameraPermission: Boolean,
        sdkInt: Int,
        canDrawOverlays: Boolean
    ): Action {
        if (!startOnBoot || !hasCameraPermission) return Action.IGNORE
        if (sdkInt < TRAMPOLINE_MIN_SDK) return Action.START_DIRECT
        return if (canDrawOverlays) Action.LAUNCH_TRAMPOLINE else Action.NOTIFY_RESUME
    }
}
