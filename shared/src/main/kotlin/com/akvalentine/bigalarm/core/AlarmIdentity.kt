package com.akvalentine.bigalarm.core

/**
 * Who an alarm is, kept apart from what it does ([Alarm]). Pure Kotlin, unit-tested.
 *
 * The row id is a local database key only. [uuid] is the alarm definition's stable identity: it is
 * given once, when the alarm is created (or duplicated, or imported without one), and never
 * changes; two alarms that look identical still have different uuids. Nothing matches alarms by
 * name, row id or time.
 *
 * Every user change ([AlarmActions][com.akvalentine.bigalarm.alarm.AlarmActions]: a Save that
 * changes something, the list's switch) raises [revision] and starts a new [generation], and
 * records this install as [origin]. Bookkeeping (after an alarm fires, a snooze, the scheduler
 * switching off an expired one-off) changes none of them.
 *
 * Nothing rings by these values yet: the schedule is still worked out from [Alarm] alone. They
 * are stored now so that a later sync can tell alarms apart and order changes.
 */
data class AlarmIdentity(
    /** Random UUID in canonical lowercase form, e.g. `123e4567-e89b-42d3-a456-426614174000`. */
    val uuid: String,
    /** Count of user changes to this definition, from 1 when it is first stored. */
    val revision: Long,
    /**
     * Which activation of the schedule this is, from 1; a new one starts with every user change.
     * A ring belongs to one generation, so a later change can tell its own rings from older ones.
     */
    val generation: Long,
    /** The install that made the last user change ([com.akvalentine.bigalarm.data.DeviceOrigin]). */
    val origin: String,
    /**
     * For an undated one-off that is switched on: the day ([java.time.LocalDate.toEpochDay]) it
     * was for when it was last saved or switched on, by [Schedule.pinnedDay]. Null otherwise.
     * Stored only; the alarm still rings at the next occurrence of its time.
     */
    val pinnedEpochDay: Long?,
) {
    companion object {
        /** Canonical lowercase form of a UUID: 8-4-4-4-12 hexadecimal digits. */
        private val UUID_FORM = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** True if [text] is a UUID written the way this app writes them. */
        fun isUuid(text: String): Boolean = UUID_FORM.matches(text)

        /** The identity of a definition stored for the first time, at the user's request. */
        fun first(uuid: String, origin: String, pinnedEpochDay: Long?): AlarmIdentity =
            AlarmIdentity(uuid = uuid, revision = 1, generation = 1, origin = origin, pinnedEpochDay = pinnedEpochDay)
    }

    /** The identity after a user change made on [origin]: next revision, new generation, new pin. */
    fun changed(origin: String, pinnedEpochDay: Long?): AlarmIdentity =
        copy(revision = revision + 1, generation = generation + 1, origin = origin, pinnedEpochDay = pinnedEpochDay)
}

/**
 * A stored [alarm] with its [identity]. [Alarm] itself carries no identity, so every rule that asks
 * whether two alarms are the same by content (an edit, an import) compares content only, and a
 * write that only knows an [Alarm] (the bookkeeping after an alarm fires) cannot alter an identity.
 */
data class StoredAlarm(val alarm: Alarm, val identity: AlarmIdentity)
