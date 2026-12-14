package com.zektopic.cctvapp

import org.junit.Assert.assertEquals
import org.junit.Test

class BootPolicyTest {

    @Test
    fun `disabled start on boot is always ignored`() {
        assertEquals(
            BootPolicy.Action.IGNORE,
            BootPolicy.decide(startOnBoot = false, hasCameraPermission = true, sdkInt = 28, canDrawOverlays = true)
        )
        assertEquals(
            BootPolicy.Action.IGNORE,
            BootPolicy.decide(startOnBoot = false, hasCameraPermission = true, sdkInt = 34, canDrawOverlays = true)
        )
    }

    @Test
    fun `missing camera permission is always ignored`() {
        assertEquals(
            BootPolicy.Action.IGNORE,
            BootPolicy.decide(startOnBoot = true, hasCameraPermission = false, sdkInt = 28, canDrawOverlays = true)
        )
        assertEquals(
            BootPolicy.Action.IGNORE,
            BootPolicy.decide(startOnBoot = true, hasCameraPermission = false, sdkInt = 35, canDrawOverlays = true)
        )
    }

    @Test
    fun `android 10 and below starts service directly regardless of overlay permission`() {
        for (sdk in listOf(24, 26, 28, 29)) {
            assertEquals(
                BootPolicy.Action.START_DIRECT,
                BootPolicy.decide(startOnBoot = true, hasCameraPermission = true, sdkInt = sdk, canDrawOverlays = false)
            )
            assertEquals(
                BootPolicy.Action.START_DIRECT,
                BootPolicy.decide(startOnBoot = true, hasCameraPermission = true, sdkInt = sdk, canDrawOverlays = true)
            )
        }
    }

    @Test
    fun `android 11 and above uses trampoline when overlay permission is granted`() {
        for (sdk in listOf(30, 31, 33, 34, 35, 36)) {
            assertEquals(
                BootPolicy.Action.LAUNCH_TRAMPOLINE,
                BootPolicy.decide(startOnBoot = true, hasCameraPermission = true, sdkInt = sdk, canDrawOverlays = true)
            )
        }
    }

    @Test
    fun `android 11 and above falls back to tap to resume notification without overlay permission`() {
        for (sdk in listOf(30, 31, 33, 34, 35, 36)) {
            assertEquals(
                BootPolicy.Action.NOTIFY_RESUME,
                BootPolicy.decide(startOnBoot = true, hasCameraPermission = true, sdkInt = sdk, canDrawOverlays = false)
            )
        }
    }
}
