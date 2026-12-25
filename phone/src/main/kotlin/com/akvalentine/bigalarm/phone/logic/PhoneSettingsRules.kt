package com.akvalentine.bigalarm.phone.logic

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

    /** The next text size up or down from [current], stopping at either end. */
    fun stepScale(current: Float, up: Boolean): Float =
        if (up) {
            TEXT_SCALES.firstOrNull { it > current } ?: TEXT_SCALES.last()
        } else {
            TEXT_SCALES.lastOrNull { it < current } ?: TEXT_SCALES.first()
        }

    fun snooze(minutes: Int): Int = minutes.coerceIn(SNOOZE_RANGE)
}
