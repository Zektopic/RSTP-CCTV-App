package com.zektopic.cctvapp

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * Invisible trampoline activity launched by [BootReceiver] on Android 11+ when the user has
 * opted into Start on boot and granted "Display over other apps".
 *
 * Starting [CctvServerService] from a foreground activity satisfies Android 11-14+
 * background camera foreground-service restrictions so the stream comes back unattended
 * after a reboot, then this activity finishes immediately without appearing in recents.
 */
class BootActivity : Activity() {

    companion object {
        private const val TAG = "BootActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val serviceIntent = BootReceiver.buildStartIntent(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Log.d(TAG, "Camera server started via boot trampoline")
        } catch (e: Exception) {
            Log.w(TAG, "Boot trampoline could not start camera server; posting resume notification", e)
            BootReceiver.notifyResumeRequired(this)
        }
        finish()
    }
}
