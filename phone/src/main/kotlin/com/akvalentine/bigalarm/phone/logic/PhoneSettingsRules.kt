package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm

/**
 * The rules of the phone's own settings (device-local, as on the watch, and never synced). The
 * values are the watch's (`data/Settings.kt` in the watch app keeps them with its storage), so the
 * two read alike. Pure Kotlin.
 */
object PhoneSettingsRules {
    /** Text-size steps for alarm names, on top of the system font size. */
    val TEXT_SCALES: List<Float> = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    const val DEFAULT_TEXT_SCALE = 1.5f

    /** The app-wide snooze length an alarm without its own uses. */
    const val DEFAULT_SNOOZE_MINUTES = 10
    val SNOOZE_RANGE = 1..60

    /** An alarm's own snooze length; null is "use the app default". The watch's choices. */
    val ALARM_SNOOZE_CHOICES: List<Int?> = listOf(null, 1, 3, 5, 10, 15, 20, 30, 45, 60)

    /** How long a ring lasts before it stops and is reported missed (the watch's auto-silence time). */
    const val DEFAULT_AUTO_SILENCE_MINUTES = 5
    val AUTO_SILENCE_RANGE = 1..60

    /** The next text size up or down from [current], stopping at either end. */
    fun stepScale(current: Float, up: Boolean): Float =
        if (up) {
            TEXT_SCALES.firstOrNull { it > current } ?: TEXT_SCALES.last()
        } else {
            TEXT_SCALES.lastOrNull { it < current } ?: TEXT_SCALES.first()
        }

    fun snooze(minutes: Int): Int = minutes.coerceIn(SNOOZE_RANGE)

    fun autoSilence(minutes: Int): Int = minutes.coerceIn(AUTO_SILENCE_RANGE)

    /** The ring length in milliseconds, as the ringing rules take it (always within the range). */
    fun ringMillis(minutes: Int): Long = autoSilence(minutes) * 60_000L

    /** The snooze a ring of [alarm] uses: its own length, or the app-wide [appDefault]. */
    fun effectiveSnooze(alarm: Alarm, appDefault: Int): Int = alarm.snoozeMinutes ?: appDefault
}
