package com.akvalentine.bigalarm.phone

import android.content.Context
import androidx.core.content.edit
import com.akvalentine.bigalarm.alarm.LinkPrefs
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.NameFormat
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's own settings, kept on the phone only (SharedPreferences [fileName]), as the watch
 * keeps its own: the text size of alarm names, capitals, the app-wide snooze length (used by every
 * ring of an alarm without its own), how long a ring lasts before it is reported missed, and the
 * defaults of a new alarm. The 12/24-hour display follows the phone's system setting, as the
 * watch's follows the watch's; there is no setting for it in either app.
 *
 * The alarm sound is the phone's default alarm sound, as on the watch (no choice in the app).
 * Voice control is not on the phone.
 */
class PhoneSettings(context: Context, fileName: String = FILE_NAME) {

    private val prefs = context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)

    private val _textScale = MutableStateFlow(prefs.getFloat(KEY_TEXT_SCALE, PhoneSettingsRules.DEFAULT_TEXT_SCALE))
    /** Multiplier applied to alarm-name text on top of the system font size. */
    val textScale: StateFlow<Float> = _textScale

    private val _uppercaseNames = MutableStateFlow(prefs.getBoolean(KEY_UPPERCASE_NAMES, true))
    val uppercaseNames: StateFlow<Boolean> = _uppercaseNames

    private val _reuseNames = MutableStateFlow(prefs.getBoolean(KEY_REUSE_NAMES, false))
    /** Offer the names of the alarms already stored when naming an alarm. Off unless turned on. */
    val reuseNames: StateFlow<Boolean> = _reuseNames

    private val _extraInfo = MutableStateFlow(prefs.getBoolean(KEY_EXTRA_INFO, false))
    /**
     * Show each alarm's repeat, the time of its next ring and its status lines in the list. Off
     * unless turned on: a row then has its name, its time and the day it rings next (and any warning).
     */
    val extraInfo: StateFlow<Boolean> = _extraInfo

    private val _snoozeMinutes = MutableStateFlow(prefs.getInt(KEY_SNOOZE, PhoneSettingsRules.DEFAULT_SNOOZE_MINUTES))
    val snoozeMinutes: StateFlow<Int> = _snoozeMinutes

    private val _defaultVibrate = MutableStateFlow(prefs.getBoolean(KEY_DEFAULT_VIBRATE, true))
    val defaultVibrate: StateFlow<Boolean> = _defaultVibrate

    private val _defaultSound = MutableStateFlow(prefs.getBoolean(KEY_DEFAULT_SOUND, false))
    val defaultSound: StateFlow<Boolean> = _defaultSound

    private val _defaultRingUntilDismissed = MutableStateFlow(prefs.getBoolean(KEY_DEFAULT_RING_UNTIL_DISMISSED, false))
    val defaultRingUntilDismissed: StateFlow<Boolean> = _defaultRingUntilDismissed

    private val _autoSilenceMinutes = MutableStateFlow(
        PhoneSettingsRules.autoSilence(prefs.getInt(KEY_AUTO_SILENCE, PhoneSettingsRules.DEFAULT_AUTO_SILENCE_MINUTES)),
    )

    /** How long a ring lasts before it stops and is reported missed (unless the alarm rings until dismissed). */
    val autoSilenceMinutes: StateFlow<Int> = _autoSilenceMinutes

    private val _syncEnabled = MutableStateFlow(prefs.getBoolean(KEY_SYNC_ENABLED, false))

    /**
     * "Sync with the watch". Off until the owner turns it on (an update keeps it off): the watch
     * holds the real alarms, and nothing may be merged with this phone's before he says so.
     */
    val syncEnabled: StateFlow<Boolean> = _syncEnabled

    /** The switch and the time of the last contact as the link keeps them ([com.akvalentine.bigalarm.alarm.SyncLink]). */
    val linkPrefs: LinkPrefs = object : LinkPrefs {
        override fun enabled() = _syncEnabled.value

        override fun setEnabled(on: Boolean) {
            _syncEnabled.value = on
            prefs.edit { putBoolean(KEY_SYNC_ENABLED, on) }
        }

        override fun lastContact(): Long? = prefs.getLong(KEY_SYNC_CONTACT, 0L).takeIf { it > 0 }

        override fun setLastContact(at: Long) = prefs.edit { putLong(KEY_SYNC_CONTACT, at) }
    }

    /** The snooze a ring of [alarm] uses: its own length, or the app-wide one. */
    fun effectiveSnoozeMinutes(alarm: Alarm): Int = PhoneSettingsRules.effectiveSnooze(alarm, snoozeMinutes.value)

    /** The name as shown now: the shared abbreviations, and capitals if that setting is on. */
    fun displayName(alarm: Alarm): String = NameFormat.display(alarm.name, uppercaseNames.value)

    fun newAlarmDefaults(): NewAlarmDefaults =
        NewAlarmDefaults(defaultVibrate.value, defaultSound.value, defaultRingUntilDismissed.value)

    fun setTextScale(scale: Float) {
        _textScale.value = scale
        prefs.edit { putFloat(KEY_TEXT_SCALE, scale) }
    }

    fun setUppercaseNames(value: Boolean) {
        _uppercaseNames.value = value
        prefs.edit { putBoolean(KEY_UPPERCASE_NAMES, value) }
    }

    fun setReuseNames(value: Boolean) {
        _reuseNames.value = value
        prefs.edit { putBoolean(KEY_REUSE_NAMES, value) }
    }

    fun setExtraInfo(value: Boolean) {
        _extraInfo.value = value
        prefs.edit { putBoolean(KEY_EXTRA_INFO, value) }
    }

    fun setSnoozeMinutes(minutes: Int) {
        val value = PhoneSettingsRules.snooze(minutes)
        _snoozeMinutes.value = value
        prefs.edit { putInt(KEY_SNOOZE, value) }
    }

    fun setAutoSilenceMinutes(minutes: Int) {
        val value = PhoneSettingsRules.autoSilence(minutes)
        _autoSilenceMinutes.value = value
        prefs.edit { putInt(KEY_AUTO_SILENCE, value) }
    }

    fun setDefaultVibrate(value: Boolean) {
        _defaultVibrate.value = value
        prefs.edit { putBoolean(KEY_DEFAULT_VIBRATE, value) }
    }

    fun setDefaultSound(value: Boolean) {
        _defaultSound.value = value
        prefs.edit { putBoolean(KEY_DEFAULT_SOUND, value) }
    }

    fun setDefaultRingUntilDismissed(value: Boolean) {
        _defaultRingUntilDismissed.value = value
        prefs.edit { putBoolean(KEY_DEFAULT_RING_UNTIL_DISMISSED, value) }
    }

    companion object {
        const val FILE_NAME = "settings"
        // The watch's key names, so the two read alike; the files are on different devices.
        private const val KEY_TEXT_SCALE = "text_scale"
        private const val KEY_UPPERCASE_NAMES = "uppercase_names"
        private const val KEY_REUSE_NAMES = "reuse_names"
        private const val KEY_EXTRA_INFO = "extra_info"
        private const val KEY_SNOOZE = "snooze_minutes"
        private const val KEY_AUTO_SILENCE = "auto_silence_minutes"
        private const val KEY_DEFAULT_VIBRATE = "default_vibrate"
        private const val KEY_DEFAULT_SOUND = "default_sound"
        private const val KEY_DEFAULT_RING_UNTIL_DISMISSED = "default_ring_until_dismissed"
        private const val KEY_SYNC_ENABLED = "sync_enabled"
        private const val KEY_SYNC_CONTACT = "sync_last_contact"
    }
}
