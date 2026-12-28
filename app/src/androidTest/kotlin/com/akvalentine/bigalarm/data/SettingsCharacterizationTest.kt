package com.akvalentine.bigalarm.data

import android.content.Context
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.Alarm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Where [Settings] keeps each value, recorded before the code is split into modules (plan
 * milestone 2): the installed app's preferences file is "settings" and each value has a fixed key,
 * so an update must keep reading the same ones. Also pins that an alarm's own snooze length wins
 * over the default. The file's previous contents are put back afterwards.
 */
class SettingsCharacterizationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var saved: Map<String, *> = emptyMap<String, Any>()

    @Before
    fun save() {
        saved = prefs.all.toMap()
        prefs.edit { clear() }
    }

    @After
    fun restore() {
        prefs.edit {
            clear()
            for ((key, value) in saved) {
                when (value) {
                    is Float -> putFloat(key, value)
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is String -> putString(key, value)
                }
            }
        }
    }

    @Test
    fun eachSettingIsStoredUnderItsReleasedKey() {
        val settings = Settings(context)
        settings.setTextScale(2.5f)
        settings.setSnoozeMinutes(13)
        settings.setAutoSilenceMinutes(17)
        settings.setDefaultVibrate(false)
        settings.setDefaultSound(true)
        settings.setDefaultRingUntilDismissed(true)
        settings.setUppercaseNames(false)
        settings.setVoiceControl(true)
        assertEquals(
            mapOf(
                "text_scale" to 2.5f,
                "snooze_minutes" to 13,
                "auto_silence_minutes" to 17,
                "default_vibrate" to false,
                "default_sound" to true,
                "default_ring_until_dismissed" to true,
                "uppercase_names" to false,
                "voice_control" to true,
            ),
            prefs.all.toMap(),
        )
        // A fresh instance reads them back from the same keys.
        val reread = Settings(context)
        assertEquals(2.5f, reread.textScale.value)
        assertEquals(13, reread.snoozeMinutes.value)
        assertEquals(17, reread.autoSilenceMinutes.value)
    }

    @Test
    fun reusingNamesIsOffUntilTurnedOnAndIsKept() {
        assertEquals("with nothing stored", false, Settings(context).reuseNames.value)
        Settings(context).setReuseNames(true)
        assertEquals(mapOf("reuse_names" to true), prefs.all.toMap())
        assertEquals(true, Settings(context).reuseNames.value)
    }

    @Test
    fun anAlarmsOwnSnoozeLengthWinsOverTheDefault() {
        val settings = Settings(context)
        settings.setSnoozeMinutes(9)
        assertEquals("own length", 3, settings.effectiveSnoozeMinutes(Alarm(snoozeMinutes = 3)))
        assertEquals("default", 9, settings.effectiveSnoozeMinutes(Alarm(snoozeMinutes = null)))
    }
}
