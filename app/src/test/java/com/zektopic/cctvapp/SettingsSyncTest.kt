package com.zektopic.cctvapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parts of MainActivity's settings reload that decide what it may overwrite.
 *
 * The screen now re-reads preferences on every resume and whenever the dashboard changes
 * one while it is open, so these run far more often than the old onCreate-only load did.
 */
class SettingsSyncTest {

    @Test
    fun `the first fill always writes the stored credential`() {
        assertFalse(MainActivity.hasUnsavedEdit(shown = "", synced = null, stored = "admin"))
        assertFalse(MainActivity.hasUnsavedEdit(shown = "typed", synced = null, stored = "admin"))
    }

    @Test
    fun `an untouched field follows a change made from the dashboard`() {
        // The field still shows what was synced last, so the new stored value replaces it.
        assertFalse(MainActivity.hasUnsavedEdit(shown = "old", synced = "old", stored = "new"))
    }

    @Test
    fun `typing that has not been saved yet survives a reload`() {
        assertTrue(MainActivity.hasUnsavedEdit(shown = "typing", synced = "old", stored = "old"))
        assertTrue(MainActivity.hasUnsavedEdit(shown = "typing", synced = "old", stored = "new"))
    }

    @Test
    fun `a field that already shows the stored value has nothing unsaved`() {
        // For example, right after the generate button saved a new password.
        assertFalse(MainActivity.hasUnsavedEdit(shown = "new", synced = "old", stored = "new"))
    }

    @Test
    fun `cooldown slider positions are always on the slider's step`() {
        // valueFrom 5, valueTo 120, stepSize 5 in activity_main.xml. Slider throws on
        // anything else, and the dashboard endpoint stores any value in 1..600.
        for (seconds in 1..600) {
            val position = MainActivity.cooldownSliderValue(seconds)
            assertTrue("$seconds -> $position", position in 5f..120f)
            assertEquals("$seconds -> $position", 0f, position % 5f, 0f)
        }
    }

    @Test
    fun `cooldown slider shows the nearest position`() {
        assertEquals(10f, MainActivity.cooldownSliderValue(10), 0f)
        assertEquals(5f, MainActivity.cooldownSliderValue(7), 0f)
        assertEquals(10f, MainActivity.cooldownSliderValue(8), 0f)
        assertEquals(5f, MainActivity.cooldownSliderValue(1), 0f)
        assertEquals(120f, MainActivity.cooldownSliderValue(600), 0f)
    }
}
