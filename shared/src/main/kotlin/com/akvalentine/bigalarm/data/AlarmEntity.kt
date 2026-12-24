package com.akvalentine.bigalarm.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.PendingSnooze
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingDefinition
import com.akvalentine.bigalarm.core.StoredAlarm

/** Room row for an alarm. Kept separate from the pure-Kotlin [Alarm] so the core stays testable. */
@Entity(tableName = "alarms", indices = [Index(value = ["uuid"], unique = true)])
data class AlarmEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val repeatType: Int,
    val daysMask: Int,
    val intervalDays: Int,
    val anchorEpochDay: Long?,
    val vibrate: Boolean,
    val sound: Boolean,
    val snoozedUntil: Long?,
    val createdAt: Long,
    // Added in schema version 2 (see AlarmDatabase.MIGRATION_1_2).
    val snoozeMinutes: Int? = null,
    @ColumnInfo(defaultValue = "0") val ringUntilDismissed: Boolean = false,
    // Added in schema version 3 (see AlarmDatabase.migration2To3): the alarm's identity, which is
    // not part of Alarm (see AlarmIdentity). The defaults are what ALTER TABLE gives existing rows
    // before the migration fills every one of them in.
    @ColumnInfo(defaultValue = "''") val uuid: String = "",
    @ColumnInfo(defaultValue = "0") val revision: Long = 0,
    @ColumnInfo(defaultValue = "0") val generation: Long = 0,
    @ColumnInfo(defaultValue = "''") val origin: String = "",
    val pinnedEpochDay: Long? = null,
    // Also schema version 3: the bookkeeping of rings (see RingDefinition), kept apart from the
    // user's on/off intent in `enabled`. consumedThrough is the nominal instant of the last
    // occurrence of generation consumedGeneration that rang or expired; it counts only while that
    // is still the alarm's generation. snoozeRootAt and snoozeRound name the attempt a pending
    // snooze (snoozedUntil) is: the occurrence it belongs to and which snooze of it this is.
    val consumedGeneration: Long? = null,
    val consumedThrough: Long? = null,
    val snoozeRootAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val snoozeRound: Int = 0,
) {
    /** The last consumed occurrence of the alarm's current generation, or null. */
    private val consumedNow: Long? get() = if (consumedGeneration == generation) consumedThrough else null

    /**
     * True for a one-off whose occurrence has rung or expired in this generation. It is shown and
     * exported as off, as the app always has; the user's switch itself is left as it was.
     */
    val finishedOneOff: Boolean get() = repeatTypeOf(repeatType) == RepeatType.ONCE && consumedNow != null

    /** The alarm as the user sees it: a finished one-off reads as switched off. */
    fun toAlarm(): Alarm = toIntendedAlarm().copy(enabled = enabled && !finishedOneOff)

    /** The alarm with `enabled` as the user last set it, for the ringing rules. */
    fun toIntendedAlarm(): Alarm = Alarm(
        id = id,
        name = name,
        hour = hour,
        minute = minute,
        enabled = enabled,
        repeat = Repeat(
            type = repeatTypeOf(repeatType),
            daysMask = daysMask,
            intervalDays = intervalDays,
            anchorEpochDay = anchorEpochDay,
        ),
        vibrate = vibrate,
        sound = sound,
        snoozedUntil = snoozedUntil,
        createdAt = createdAt,
        snoozeMinutes = snoozeMinutes,
        ringUntilDismissed = ringUntilDismissed,
    )

    fun toIdentity(): AlarmIdentity = AlarmIdentity(
        uuid = uuid,
        revision = revision,
        generation = generation,
        origin = origin,
        pinnedEpochDay = pinnedEpochDay,
    )

    fun toStored(): StoredAlarm = StoredAlarm(toAlarm(), toIdentity())

    /** What the ringing rules know of this alarm. */
    fun toRingDefinition(): RingDefinition = RingDefinition(
        id = id,
        uuid = uuid,
        generation = generation,
        alarm = toIntendedAlarm(),
        consumedThrough = consumedNow,
        snooze = snoozedUntil?.let { until ->
            PendingSnooze(AttemptKey(OccurrenceKey(uuid, generation, snoozeRootAt ?: until), maxOf(1, snoozeRound)), until)
        },
    )

    /** The columns an [Alarm] describes, for a write that must leave the identity as it is. */
    fun definition(): AlarmDefinition = AlarmDefinition(
        id = id,
        name = name,
        hour = hour,
        minute = minute,
        enabled = enabled,
        repeatType = repeatType,
        daysMask = daysMask,
        intervalDays = intervalDays,
        anchorEpochDay = anchorEpochDay,
        vibrate = vibrate,
        sound = sound,
        snoozedUntil = snoozedUntil,
        createdAt = createdAt,
        snoozeMinutes = snoozeMinutes,
        ringUntilDismissed = ringUntilDismissed,
    )

    companion object {
        /** A row for [alarm] without an identity (blank uuid); see [AlarmRepository.upsert]. */
        fun from(alarm: Alarm): AlarmEntity = AlarmEntity(
            id = alarm.id,
            name = alarm.name,
            hour = alarm.hour,
            minute = alarm.minute,
            enabled = alarm.enabled,
            repeatType = alarm.repeat.type.ordinal,
            daysMask = alarm.repeat.daysMask,
            intervalDays = alarm.repeat.intervalDays,
            anchorEpochDay = alarm.repeat.anchorEpochDay,
            vibrate = alarm.vibrate,
            sound = alarm.sound,
            snoozedUntil = alarm.snoozedUntil,
            createdAt = alarm.createdAt,
            snoozeMinutes = alarm.snoozeMinutes,
            ringUntilDismissed = alarm.ringUntilDismissed,
            // A snooze written this way is its own occurrence, as a snooze migrated from version 2 is.
            snoozeRootAt = alarm.snoozedUntil,
            snoozeRound = if (alarm.snoozedUntil != null) 1 else 0,
        )

        /** A row for [alarm] with [identity]: a user's write, so a new generation with nothing consumed yet. */
        fun from(alarm: Alarm, identity: AlarmIdentity): AlarmEntity = from(alarm).copy(
            uuid = identity.uuid,
            revision = identity.revision,
            generation = identity.generation,
            origin = identity.origin,
            pinnedEpochDay = identity.pinnedEpochDay,
        )

        /** The repeat type stored as [ordinal]; an unknown one reads as [RepeatType.ONCE], as it always has. */
        fun repeatTypeOf(ordinal: Int): RepeatType = RepeatType.entries.getOrElse(ordinal) { RepeatType.ONCE }
    }
}

/**
 * The columns of `alarms` that an [Alarm] describes: all but the identity columns. Room writes only
 * these in [AlarmDao.updateDefinition], so a write that knows only an [Alarm] (the bookkeeping after
 * an alarm fires) leaves the alarm's identity as it is.
 */
data class AlarmDefinition(
    val id: Long,
    val name: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val repeatType: Int,
    val daysMask: Int,
    val intervalDays: Int,
    val anchorEpochDay: Long?,
    val vibrate: Boolean,
    val sound: Boolean,
    val snoozedUntil: Long?,
    val createdAt: Long,
    val snoozeMinutes: Int?,
    val ringUntilDismissed: Boolean,
)
