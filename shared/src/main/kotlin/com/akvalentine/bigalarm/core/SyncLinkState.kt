package com.akvalentine.bigalarm.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Whether this device can use the Wear OS link at all. */
enum class ServicesState {
    /** Google Play services is there and new enough. */
    OK,

    /** Google Play services is not installed (or disabled). */
    MISSING,

    /** Google Play services is older than this app needs. */
    TOO_OLD,

    /** Play services is there, but this device has no Wear OS link (on a phone: no Wear OS app, or no watch paired). */
    NO_WEAR_LINK,
}

/**
 * The overall state of the watch-phone sync, as both apps show it (plan milestone 5, part B). Only
 * what this device knows: the link's own view of the nodes and the sync's status ([SyncStatus]).
 * Connected means a directly connected peer is there now, never that anything is on both devices.
 */
sealed interface LinkState {
    /** The switch is off (the default): nothing is sent, nothing received, no capability advertised. */
    data object Off : LinkState

    /** Play services is missing, too old, or has no Wear OS link here. */
    data class ServicesProblem(val services: ServicesState) : LinkState

    /** A different device answered in the peer's place: sync is stopped until the user confirms it. */
    data class NeedsConfirm(val candidate: String) : LinkState

    /** A device is connected but its Big Alarm is missing, of another version, or has sync switched off. */
    data object OtherAppMissing : LinkState

    /** The other device is directly connected now. */
    data object Connected : LinkState

    /** The other device was met before and is not directly connected now. */
    data class NotInRange(val waiting: Int, val lastContact: Long?) : LinkState

    /** On, but no other device has been met yet and none is in reach. */
    data object Looking : LinkState
}

/** What [LinkStates.of] decides on. */
data class LinkFacts(
    val enabled: Boolean,
    val services: ServicesState,
    /** The pairing as the sync sees it ([SyncStatus.overview]). */
    val peer: PeerPhase,
    /** The origin of a device waiting to be confirmed as the new peer. */
    val candidate: String?,
    /** A nearby node with the capability is there now (the send rule found one). */
    val target: Boolean,
    /** A connected node without the capability is there (its Big Alarm is missing, old or switched off). */
    val nodeWithoutApp: Boolean,
    /** The last message from a node with the capability was of another protocol or version. */
    val incompatible: Boolean,
    /** Changes waiting for the other device's receipt (the outbox). */
    val waiting: Int,
    /** The last time anything was received from the other device. */
    val lastContact: Long?,
)

object LinkStates {
    /** The one state to show, the first that applies, in the order of [LinkState]'s members. */
    fun of(f: LinkFacts): LinkState = when {
        !f.enabled -> LinkState.Off
        f.services != ServicesState.OK -> LinkState.ServicesProblem(f.services)
        f.peer == PeerPhase.STOPPED && f.candidate != null -> LinkState.NeedsConfirm(f.candidate)
        f.incompatible -> LinkState.OtherAppMissing
        f.target -> LinkState.Connected
        f.nodeWithoutApp -> LinkState.OtherAppMissing
        f.peer != PeerPhase.NONE -> LinkState.NotInRange(f.waiting, f.lastContact)
        else -> LinkState.Looking
    }
}

/** The words for the sync's states, in both apps ([other] is "phone" or "watch", [here] the device's own). */
object LinkTexts {
    private val time24 = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val time12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val day = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** [at] as a time, with its day in front when it is not today. */
    fun moment(at: Long, zone: ZoneId, is24h: Boolean, now: Long): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val clock = t.format(if (is24h) time24 else time12)
        return if (t.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) clock else "${t.format(day)} $clock"
    }

    fun title(state: LinkState, other: String, zone: ZoneId, is24h: Boolean, now: Long): String = when (state) {
        LinkState.Off -> "Off"
        LinkState.Looking -> "Looking for the $other"
        LinkState.Connected -> "Connected to the $other directly"
        is LinkState.NotInRange -> {
            val waiting = when (state.waiting) {
                0 -> "Nothing waiting"
                1 -> "1 change waiting"
                else -> "${state.waiting} changes waiting"
            }
            val contact = state.lastContact?.let { moment(it, zone, is24h, now) } ?: "never"
            "${other.replaceFirstChar { it.uppercase() }} not in range. $waiting. Last contact $contact"
        }
        is LinkState.NeedsConfirm -> "A new $other needs confirming"
        is LinkState.ServicesProblem -> when (state.services) {
            ServicesState.MISSING -> "Google Play services missing"
            ServicesState.TOO_OLD -> "Google Play services too old"
            ServicesState.NO_WEAR_LINK, ServicesState.OK -> "No Wear OS link on this device"
        }
        LinkState.OtherAppMissing -> "Big Alarm on the $other is missing, of another version, or its sync is off"
    }

    /** One alarm's status, from [SyncStatus] only; [short] is the watch list's single word. */
    fun alarm(status: AlarmSyncStatus, here: String, other: String, short: Boolean, zone: ZoneId, is24h: Boolean, now: Long): String =
        if (short) {
            when (status) {
                AlarmSyncStatus.OnlyHere -> "local"
                AlarmSyncStatus.Waiting -> "waiting"
                is AlarmSyncStatus.OnBoth -> "on both"
                is AlarmSyncStatus.PeerCannotSchedule -> "problem"
                AlarmSyncStatus.Stopped -> "paused"
            }
        } else {
            when (status) {
                AlarmSyncStatus.OnlyHere -> "Only on this $here"
                AlarmSyncStatus.Waiting -> "Waiting for the $other"
                is AlarmSyncStatus.OnBoth -> "On both (as of ${moment(status.asOf, zone, is24h, now)})"
                is AlarmSyncStatus.PeerCannotSchedule -> "The $other could not schedule it: ${status.reason}"
                AlarmSyncStatus.Stopped -> "Paused: a new $other needs confirming"
            }
        }

    /** A shortened id for the diagnostics screen: its first eight characters. */
    fun shortId(id: String): String = id.take(8)
}
