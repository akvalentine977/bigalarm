package com.akvalentine.bigalarm.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * One occurrence of an alarm definition (plan milestone 3, item 3): the definition's [alarmUuid],
 * the [generation] it was scheduled under and the instant it was scheduled for ([nominalAt], UTC
 * epoch millis). The key is worked out when the occurrence is registered with the system and is
 * carried, unchanged, through the receiver, the ringing service, the notification and the ringing
 * screen. It is never made from the time a ring actually arrives.
 */
data class OccurrenceKey(val alarmUuid: String, val generation: Long, val nominalAt: Long)

/**
 * One ring attempt of an occurrence: [round] 0 is the occurrence's own ring, round n its n-th
 * snooze. A snooze keeps the [root] and gets the next round, so an action meant for one attempt
 * can never act on another.
 */
data class AttemptKey(val root: OccurrenceKey, val round: Int) {
    val alarmUuid: String get() = root.alarmUuid
    val generation: Long get() = root.generation

    /** Short form for logs: no name, nothing personal. */
    override fun toString(): String = "${root.alarmUuid.take(8)}/g${root.generation}/${root.nominalAt}/r$round"
}

/**
 * The data URI that carries an [AttemptKey] in every intent of a ring, and so gives each
 * registration and each notification action its own PendingIntent identity (Android compares the
 * data of two intents, not their extras): `bigalarm://ring/<uuid>/<generation>/<nominalAt>/<round>`.
 * Pure Kotlin, so the format is tested on the JVM; the apps wrap it in `android.net.Uri`.
 */
object RingUri {
    const val SCHEME = "bigalarm"
    const val HOST = "ring"
    private const val PREFIX = "$SCHEME://$HOST/"

    fun of(key: AttemptKey): String =
        "$PREFIX${key.root.alarmUuid}/${key.root.generation}/${key.root.nominalAt}/${key.round}"

    /** The key in [uri], or null for anything that is not exactly a ring URI of this form. */
    fun parse(uri: String?): AttemptKey? {
        if (uri == null || !uri.startsWith(PREFIX)) return null
        val parts = uri.removePrefix(PREFIX).split('/')
        if (parts.size != 4 || !AlarmIdentity.isUuid(parts[0])) return null
        val generation = parts[1].toLongOrNull()?.takeIf { it >= 1 } ?: return null
        val nominalAt = parts[2].toLongOrNull() ?: return null
        val round = parts[3].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return AttemptKey(OccurrenceKey(parts[0], generation, nominalAt), round)
    }
}

/**
 * What the ringing rules know of one stored alarm definition (schema version 3): the user's own
 * settings ([alarm], whose `enabled` is the user's on/off intent), its [uuid] and [generation], and
 * the bookkeeping of its rings, which is kept apart from the user's intent (plan milestone 3, item 5):
 *
 * - [consumedThrough]: the nominal instant of the last occurrence of this generation that rang or
 *   expired, or null. A one-off with one is finished: it shows as off in the list but its switch,
 *   revision and generation are as the user left them.
 * - [snooze]: the pending snooze attempt and when it is due, or null.
 */
data class RingDefinition(
    val id: Long,
    val uuid: String,
    val generation: Long,
    val alarm: Alarm,
    val consumedThrough: Long?,
    val snooze: PendingSnooze?,
) {
    val enabled: Boolean get() = alarm.enabled
    val oneOff: Boolean get() = alarm.repeat.type == RepeatType.ONCE
    val ringUntilDismissed: Boolean get() = alarm.ringUntilDismissed

    /** True for a one-off whose occurrence has rung or expired in this generation. */
    val finished: Boolean get() = oneOff && consumedThrough != null

    fun root(nominalAt: Long) = OccurrenceKey(uuid, generation, nominalAt)
}

/** A snooze that has not rung yet: the attempt [key] and the instant [dueAt] it rings. */
data class PendingSnooze(val key: AttemptKey, val dueAt: Long)

/** The attempt the system has been asked to deliver for an alarm, as recorded when it was registered. */
data class Registration(val key: AttemptKey, val dueAt: Long)

/**
 * Which attempt each alarm is registered for (plan milestone 3, items 3 and 5). Pure Kotlin.
 *
 * One registration per alarm, as before: a pending snooze wins over the regular schedule, which
 * otherwise rings at [Schedule.nextTrigger] (the same rules for every repeat mode, wall-clock time
 * in the current zone, DST as before). What is new is the bookkeeping it reads:
 *
 * - Nothing that was consumed rings again: the next regular occurrence is the first one after both
 *   now and [RingDefinition.consumedThrough], so a redelivered ring, a clock set back across a ring
 *   or a reschedule straight after one cannot ring that occurrence twice, and a finished one-off
 *   registers nothing until the user switches it on or edits it (which starts a new generation).
 * - An attempt that is due but not yet delivered is kept: if the registered attempt's time has
 *   passed by less than [lateWindowMillis] and it has not been consumed, it stays registered (at its
 *   own instant, so the system delivers it at once) instead of being replaced by the next one. A
 *   reschedule that runs while a ring is on its way therefore cannot skip that ring. The same holds
 *   for a pending snooze. Older than that, the ring is over and is not replayed; a delivery of it
 *   that still arrives is reported missed by [RingReducer], never rung ([inLateWindow] is the one
 *   boundary for both).
 * - A dated one-off whose time has passed, and was not kept as above, is expired: consumed, never
 *   switched off.
 */
object RingPlan {

    sealed interface Next {
        /** Register [key] to ring at [dueAt] (in the past when it is due and kept). */
        data class Register(val key: AttemptKey, val dueAt: Long) : Next

        /** Nothing to register; record the occurrence at [nominalAt] as consumed (expired). */
        data class Expire(val nominalAt: Long) : Next

        /** Nothing to register. */
        data object None : Next
    }

    fun next(def: RingDefinition, registered: Registration?, now: ZonedDateTime, lateWindowMillis: Long): Next {
        val nowMillis = now.toInstant().toEpochMilli()
        def.snooze?.let { snooze ->
            if (inLateWindow(snooze.dueAt, nowMillis, lateWindowMillis)) return Next.Register(snooze.key, snooze.dueAt)
        }
        if (!def.enabled || def.finished) return Next.None
        val consumed = def.consumedThrough
        if (registered != null &&
            registered.key.round == 0 &&
            registered.key.root.alarmUuid == def.uuid &&
            registered.key.root.generation == def.generation &&
            registered.dueAt <= nowMillis &&
            inLateWindow(registered.dueAt, nowMillis, lateWindowMillis) &&
            (consumed == null || registered.key.root.nominalAt > consumed)
        ) {
            return Next.Register(registered.key, registered.dueAt)
        }
        val after = if (consumed != null && consumed > nowMillis) Instant.ofEpochMilli(consumed).atZone(now.zone) else now
        val regular = def.alarm.copy(snoozedUntil = null)
        val next = Schedule.nextTrigger(regular, after)
        if (next != null) {
            val at = next.toInstant().toEpochMilli()
            return Next.Register(AttemptKey(def.root(at), 0), at)
        }
        val anchor = def.alarm.repeat.anchorEpochDay
        if (def.oneOff && anchor != null && consumed == null) {
            return Next.Expire(ZonedDateTime.of(LocalDate.ofEpochDay(anchor).atTime(def.alarm.time), now.zone).toInstant().toEpochMilli())
        }
        return Next.None
    }

    /**
     * True while an attempt due at [dueAt] is still due at [now] (epoch millis): it has passed by
     * less than [lateWindowMillis]. The one boundary of the late window: [next] keeps a due attempt
     * registered exactly while this holds, and [RingReducer] rings a delivery exactly while it holds
     * and reports it missed after, so a registration that is kept is one that rings when delivered.
     */
    fun inLateWindow(dueAt: Long, now: Long, lateWindowMillis: Long): Boolean = dueAt > now - lateWindowMillis

    /**
     * The attempt a registration of the released builds (no key, only the row id) was made for,
     * when it arrives at [now]: the alarm's pending snooze if it is due by now, otherwise its
     * regular occurrence due at most [lateWindowMillis] ago and not consumed. Such a registration
     * can only arrive in the moments between an update and the first reschedule after it, which
     * retires them all. Null if no attempt of this definition is due.
     */
    fun legacy(def: RingDefinition, now: ZonedDateTime, lateWindowMillis: Long): AttemptKey? {
        val nowMillis = now.toInstant().toEpochMilli()
        val oldest = nowMillis - lateWindowMillis
        val soon = nowMillis + LEGACY_EARLY_MILLIS
        def.snooze?.let { if (it.dueAt in (oldest + 1)..soon) return it.key }
        if (!def.enabled || def.finished) return null
        val from = maxOf(oldest, def.consumedThrough ?: Long.MIN_VALUE)
        val next = Schedule.nextTrigger(def.alarm.copy(snoozedUntil = null), Instant.ofEpochMilli(from).atZone(now.zone)) ?: return null
        val at = next.toInstant().toEpochMilli()
        return if (at <= soon) AttemptKey(def.root(at), 0) else null
    }

    /**
     * True when [nominalAt] (epoch millis) is an instant [alarm]'s schedule rings at in [zone]:
     * the regular schedule's next instant after one millisecond before it is exactly it. The
     * switch and any snooze are left out: only the instant is checked. Used before an occurrence
     * named by the other device is consumed here.
     */
    fun isOccurrence(alarm: Alarm, nominalAt: Long, zone: java.time.ZoneId): Boolean {
        val regular = alarm.copy(snoozedUntil = null, enabled = true)
        val next = Schedule.nextTrigger(regular, Instant.ofEpochMilli(nominalAt - 1).atZone(zone)) ?: return false
        return next.toInstant().toEpochMilli() == nominalAt
    }

    /** AlarmManager may deliver a moment early; a released registration counts as due that much ahead. */
    private const val LEGACY_EARLY_MILLIS = 60_000L
}
