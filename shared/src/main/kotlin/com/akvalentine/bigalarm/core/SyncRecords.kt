package com.akvalentine.bigalarm.core

/**
 * The records the watch and the phone exchange to keep one set of alarms (plan milestone 5), as
 * pure Kotlin values. How they are written on the wire is [SyncCodec]; what a device does with
 * them is [SyncEngine]. Nothing here holds a name in a log: [toString] of every record that can
 * carry one is shortened to ids.
 *
 * Every change to a definition carries a [Revision]: a logical counter that each device keeps
 * (persisted, monotonic, advanced past every counter it receives) and the origin id of the device
 * that made the change. Changes are ordered by the counter, then by the origin, the same way on
 * both devices, never by wall-clock time.
 */
data class Revision(val counter: Long, val origin: String) : Comparable<Revision> {
    override fun compareTo(other: Revision): Int =
        compareValuesBy(this, other, { it.counter }, { it.origin })

    override fun toString(): String = "$counter/${origin.take(8)}"
}

/**
 * The fields of an alarm that are kept the same on both devices (plan, product contract): its
 * name, time, repeat, the user's switch, vibration and sound, its own snooze length and
 * ring-until-dismissed, when it was made, the [generation] of its schedule and the day an
 * undated one-off is pinned to. Not synced: a pending snooze and what has rung (each device's own
 * bookkeeping; Dismiss and Snooze travel as [ActionRecord]s), and every device setting.
 */
data class SyncedAlarm(
    val name: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val repeat: Repeat,
    val vibrate: Boolean,
    val sound: Boolean,
    val snoozeMinutes: Int?,
    val ringUntilDismissed: Boolean,
    val createdAt: Long,
    val generation: Long,
    val pinnedEpochDay: Long?,
) {
    /** The alarm as a row holds it, with row id [id] and no snooze. */
    fun toAlarm(id: Long = 0): Alarm = Alarm(
        id = id,
        name = name,
        hour = hour,
        minute = minute,
        enabled = enabled,
        repeat = repeat,
        vibrate = vibrate,
        sound = sound,
        snoozedUntil = null,
        createdAt = createdAt,
        snoozeMinutes = snoozeMinutes,
        ringUntilDismissed = ringUntilDismissed,
    )

    override fun toString(): String = "SyncedAlarm(g$generation, $hour:$minute, ${repeat.type}, on=$enabled)"

    companion object {
        /** The synced fields of [alarm] (its `enabled` the user's own switch) under [generation]. */
        fun of(alarm: Alarm, generation: Long, pinnedEpochDay: Long?): SyncedAlarm = SyncedAlarm(
            name = alarm.name,
            hour = alarm.hour,
            minute = alarm.minute,
            enabled = alarm.enabled,
            repeat = alarm.repeat,
            vibrate = alarm.vibrate,
            sound = alarm.sound,
            snoozeMinutes = alarm.snoozeMinutes,
            ringUntilDismissed = alarm.ringUntilDismissed,
            createdAt = alarm.createdAt,
            generation = generation,
            pinnedEpochDay = pinnedEpochDay,
        )
    }
}

/**
 * One alarm definition as a full snapshot ([alarm]) or, when [alarm] is null, a tombstone: the
 * definition [uuid] was deleted at [deletedAt] (epoch millis). [revision] is the change it is.
 */
data class DefinitionRecord(
    val uuid: String,
    val revision: Revision,
    val alarm: SyncedAlarm?,
    val deletedAt: Long? = null,
) {
    val gone: Boolean get() = alarm == null

    /** The order of the conflict policy: delete wins for a uuid; otherwise the higher revision. */
    val rank: Rank get() = Rank(gone, revision)

    override fun toString(): String = "Definition(${uuid.take(8)}@$revision${if (gone) ", deleted" else ", g${alarm!!.generation}"})"
}

/**
 * How two versions of one definition compare: any tombstone beats any snapshot, and otherwise
 * the higher [revision] wins. A total order, the same on both devices, so whichever arrives
 * first, both keep the same one.
 */
data class Rank(val gone: Boolean, val revision: Revision) : Comparable<Rank> {
    override fun compareTo(other: Rank): Int =
        compareValuesBy(this, other, { it.gone }, { it.revision })
}

enum class ActionKind { DISMISS, SNOOZE }

/**
 * A Dismiss or Snooze taken on one device, sent to the other as an immutable event: its
 * [eventId] (a random uuid, given once), the [stamp] (counter and origin of the device that took
 * it, which orders competing snoozes), the ring [attempt] it was taken on (the occurrence's root
 * and the round), the [definition] revision that ring belonged to, and for a snooze the absolute
 * instant [snoozeUntil] (epoch millis) it ends, worked out on the device that took it.
 */
data class ActionRecord(
    val eventId: String,
    val stamp: Revision,
    val kind: ActionKind,
    val attempt: AttemptKey,
    val definition: Revision,
    val snoozeUntil: Long?,
) {
    val root: OccurrenceKey get() = attempt.root

    /** The last instant this action can still matter at: its root, or its snooze's end. */
    val lastRelevantAt: Long get() = maxOf(attempt.root.nominalAt, snoozeUntil ?: Long.MIN_VALUE)

    override fun toString(): String = "Action(${eventId.take(8)} $kind $attempt @$stamp)"
}

/**
 * What a device reports about its own scheduling of one definition: [SCHEDULED] with the instant
 * of its next ring, [OFF] (switched off or deleted: nothing registered, the cancellation),
 * [NONE] (on, but nothing left to ring, such as a finished one-off), or [DENIED] (it could not
 * register it; [reason] says why, as the device worded it).
 */
data class ScheduleReport(val state: State, val nextAt: Long? = null, val reason: String? = null) {
    enum class State { SCHEDULED, OFF, NONE, DENIED }
}

enum class ReceiptOutcome {
    /** The record was applied now. */
    APPLIED,

    /** The record was already applied (or already held); nothing was done again. */
    DUPLICATE,

    /** The receiver holds a newer version of that definition and kept it. */
    STALE,

    /** The receiver holds that definition deleted and kept it deleted (delete wins). */
    DELETED,

    /** An action kept until the definition revision it belongs to arrives. */
    PENDING,

    /** An action for a definition revision the receiver has moved past, or too old to matter. */
    OBSOLETE,
}

/** A receipt: what the receiver did with one record. No receipt is ever sent for a receipt. */
sealed interface Receipt {
    val outcome: ReceiptOutcome

    /**
     * For the definition [uuid] at [revision] (as sent): what the receiver [holds] now (its rank),
     * and its own [schedule] of what it holds, worked out after it reconciled its registrations.
     */
    data class ForDefinition(
        val uuid: String,
        val revision: Revision,
        override val outcome: ReceiptOutcome,
        val holds: Rank,
        val schedule: ScheduleReport?,
    ) : Receipt

    data class ForAction(val eventId: String, override val outcome: ReceiptOutcome) : Receipt
}

/** One definition in an inventory: its uuid and what the sender holds of it. */
data class DigestEntry(val uuid: String, val rank: Rank)

/**
 * The opening of an exchange: part [part] (1 to [parts]) of the sender's inventory [inventoryId]
 * (a random id per inventory), its logical [counter], and a digest of every definition it holds,
 * tombstones included. An inventory too large for one message is split into parts. A device
 * sends one when the peer connects; it answers one only when it has not sent its own in this
 * connection, or when asked to ([answer]).
 */
data class Hello(
    val inventoryId: String,
    val part: Int,
    val parts: Int,
    val counter: Long,
    val entries: List<DigestEntry>,
    /** True when the sender asks for the receiver's own inventory in return (after a peer was confirmed). */
    val answer: Boolean = false,
)

sealed interface SyncRecord {
    /** A definition, with the sender's own [schedule] of it as it sends it. */
    data class Definition(val record: DefinitionRecord, val schedule: ScheduleReport?) : SyncRecord

    data class Action(val record: ActionRecord) : SyncRecord

    data class Ack(val receipt: Receipt) : SyncRecord

    data class Greeting(val hello: Hello) : SyncRecord
}

/**
 * One message: from the device with origin [from] to the device with origin [to] (empty only in a
 * [SyncRecord.Greeting] to a device not yet known), carrying one [record].
 */
data class SyncMessage(val from: String, val to: String, val record: SyncRecord)
