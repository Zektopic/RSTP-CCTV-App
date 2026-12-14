package com.zektopic.cctvapp

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Restarts the camera server after a reboot, when the user has asked for that.
 *
 * Android 11+ restricts starting a camera foreground service from the background, and
 * Android 14+ throws `ForegroundServiceStartNotAllowedException`. When "Display over
 * other apps" is granted, this receiver launches the invisible [BootActivity] trampoline
 * so the service starts from a foreground state; otherwise it degrades gracefully to a
 * tap-to-resume notification.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
        private const val RESUME_NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "CctvServerChannel"

        internal fun buildStartIntent(context: Context): Intent =
            Intent(context, CctvServerService::class.java).apply {
                putExtra("video_codec", AppPreferences.getVideoCodec(context))
                putExtra("width", AppPreferences.getVideoWidth(context))
                putExtra("height", AppPreferences.getVideoHeight(context))
                putExtra("camera_rotation", AppPreferences.getCameraRotation(context))
                putExtra("force_software", AppPreferences.getForceSoftware(context))
                putExtra("show_preview", AppPreferences.getShowPreview(context))
                putExtra("auth_enabled", AppPreferences.getAuthEnabled(context))
                putExtra("auth_username", AppPreferences.getUsername(context))
                putExtra("auth_password", AppPreferences.getPassword(context))
                putExtra("show_timestamp", AppPreferences.getShowTimestamp(context))
                putExtra("show_date", AppPreferences.getShowDate(context))
                putExtra("timestamp_position", AppPreferences.getTimestampPosition(context))
                putExtra("timestamp_size", AppPreferences.getTimestampSize(context))
                putExtra("flashlight_enabled", AppPreferences.getFlashlightEnabled(context))
                putExtra("night_mode_enabled", AppPreferences.getNightModeEnabled(context))
                putExtra("detection_enabled", AppPreferences.getDetectionEnabled(context))
                putExtra("motion_detection_enabled", AppPreferences.getMotionDetectionEnabled(context))
                putExtra("object_detection_enabled", AppPreferences.getObjectDetectionEnabled(context))
                putExtra("audio_enabled", AppPreferences.getAudioEnabled(context))
            }

        /** Falls back to a notification the user can tap to start the server by hand. */
        internal fun notifyResumeRequired(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            val contentIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_cctv)
                .setContentTitle(context.getString(R.string.boot_resume_title))
                .setContentText(context.getString(R.string.boot_resume_text))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()

            try {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    manager.createNotificationChannel(
                        android.app.NotificationChannel(
                            CHANNEL_ID,
                            context.getString(R.string.notification_channel_name),
                            NotificationManager.IMPORTANCE_DEFAULT
                        )
                    )
                }
                manager.notify(RESUME_NOTIFICATION_ID, notification)
            } catch (e: Exception) {
                Log.w(TAG, "Could not post boot-resume notification", e)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val startOnBoot = AppPreferences.getStartOnBoot(context)
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val canDrawOverlays = Settings.canDrawOverlays(context)

        when (BootPolicy.decide(startOnBoot, hasCamera, Build.VERSION.SDK_INT, canDrawOverlays)) {
            BootPolicy.Action.IGNORE -> {
                Log.d(TAG, "Ignoring BOOT_COMPLETED (startOnBoot=$startOnBoot, hasCamera=$hasCamera)")
            }
            BootPolicy.Action.START_DIRECT -> {
                val serviceIntent = buildStartIntent(context)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(serviceIntent)
                    } else {
                        context.startService(serviceIntent)
                    }
                    Log.d(TAG, "Camera server started after boot")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not start server on boot; prompting the user instead", e)
                    notifyResumeRequired(context)
                }
            }
            BootPolicy.Action.LAUNCH_TRAMPOLINE -> {
                val trampoline = Intent(context, BootActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                }
                try {
                    context.startActivity(trampoline)
                    Log.d(TAG, "Launched BootActivity trampoline after boot")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not launch boot trampoline; posting resume notification", e)
                    notifyResumeRequired(context)
                }
            }
            BootPolicy.Action.NOTIFY_RESUME -> {
                Log.w(TAG, "Overlay permission missing on API ${Build.VERSION.SDK_INT}; posting resume notification")
                notifyResumeRequired(context)
            }
        }
    }
}
