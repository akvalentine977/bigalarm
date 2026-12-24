package com.akvalentine.bigalarm.ui

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.data.AlarmBackupFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Base64

/** What the import confirmation screen is asked to show. Nothing is written by making one. */
sealed interface ImportOffer {
    /**
     * A whole, valid backup; the screen works out what of it would be added. [uuids] holds each
     * alarm's identity from the file, or null where the file has none.
     */
    data class Ready(val alarms: List<Alarm>, val uuids: List<String?> = alarms.map { null }) : ImportOffer

    /** No backup, or one that was refused; [message] says why, in plain words. */
    data class Refused(val message: String) : ImportOffer
}

/**
 * Turns the export file's text, or the extras of an intent that started [MainActivity], into an
 * [ImportOffer]. Pure Kotlin so it can be unit-tested on the JVM.
 *
 * The extras are untrusted: [MainActivity] is the launcher activity, so any app on the watch can
 * start it with them. A payload longer than [MAX_EXTRA_CHARS] is refused before it is decoded.
 */
object ImportOffers {
    /** The backup's JSON text. */
    const val EXTRA_JSON = "com.akvalentine.bigalarm.extra.IMPORT_JSON"

    /** The same, base64-encoded (line breaks allowed), which is easier to quote in a shell. */
    const val EXTRA_JSON_BASE64 = "com.akvalentine.bigalarm.extra.IMPORT_JSON_BASE64"

    /**
     * Longest extra accepted, in characters. Smaller than the file's limit because an intent's
     * extras travel in one binder transaction (about 1 MB, two bytes per character); a backup of
     * a few hundred alarms still fits.
     */
    const val MAX_EXTRA_CHARS = 200_000

    private const val UNCHANGED = "Nothing was changed."

    /** The offer for the export file's [text]; null means there is no file. */
    fun fromFileText(text: String?): ImportOffer =
        if (text == null) {
            ImportOffer.Refused("No backup file found (${AlarmBackupFile.FILE_NAME}). Export first. $UNCHANGED")
        } else {
            fromJson(text)
        }

    /** The offer for a file that could not be read, with the system's reason. */
    fun unreadable(reason: String?): ImportOffer =
        ImportOffer.Refused("Could not read the backup file: ${reason ?: "unknown error"}. $UNCHANGED")

    /**
     * The offer for an intent's extras: [json] ([EXTRA_JSON]) or else [base64]
     * ([EXTRA_JSON_BASE64]). Null when the intent carries neither, so it is no import request.
     */
    fun fromExtras(json: String?, base64: String?): ImportOffer? {
        val raw = json ?: base64 ?: return null
        if (raw.length > MAX_EXTRA_CHARS) {
            return ImportOffer.Refused("The data given to the app is too large (${raw.length} characters). $UNCHANGED")
        }
        if (json != null) return fromJson(json)
        val bytes = try {
            Base64.getDecoder().decode(raw.filterNot { it.isWhitespace() })
        } catch (e: IllegalArgumentException) {
            return ImportOffer.Refused("The data given to the app is not valid base64. $UNCHANGED")
        }
        return fromJson(String(bytes, Charsets.UTF_8))
    }

    private fun fromJson(text: String): ImportOffer =
        when (val decoded = AlarmBackup.decode(text)) {
            is AlarmBackup.Decoded.Ok -> ImportOffer.Ready(decoded.alarms, decoded.uuids)
            is AlarmBackup.Decoded.Refused -> ImportOffer.Refused(
                when (decoded.reason) {
                    AlarmBackup.Reason.NOT_JSON, AlarmBackup.Reason.WRONG_FORMAT -> "This is not a Big Alarm backup. $UNCHANGED"
                    AlarmBackup.Reason.NEWER_VERSION -> "This backup is from a newer version of Big Alarm. $UNCHANGED"
                    AlarmBackup.Reason.BAD_FIELD -> "The backup is damaged: ${decoded.detail}. $UNCHANGED"
                },
            )
        }
}

/**
 * The import waiting for the user's answer, and the request to show it. Settings and
 * [MainActivity] call [open]; the navigation host opens the confirmation screen once per request;
 * that screen clears it when it is answered or left. Held in memory only, so a process that is
 * recreated has nothing pending and never prompts again.
 */
object PendingImport {
    /** One offer; compared by identity, so offering the same file twice is two requests. */
    class Request(val offer: ImportOffer)

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request

    private val _openRequested = MutableStateFlow(false)
    /** True from [open] until the navigation host has taken it with [takeOpenRequest]. */
    val openRequested: StateFlow<Boolean> = _openRequested

    fun open(offer: ImportOffer) {
        _request.value = Request(offer)
        _openRequested.value = true
    }

    /** True once per [open]: the caller navigates to the confirmation screen. */
    fun takeOpenRequest(): Boolean = _openRequested.compareAndSet(expect = true, update = false)

    /** Forgets [request] if it is still the pending one. */
    fun clear(request: Request?) {
        _request.compareAndSet(request, null)
    }

    /** Forgets whatever is pending (tests). */
    fun clearAll() {
        _request.value = null
        _openRequested.value = false
    }
}
