package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.AttemptKey

/**
 * The system's alarm clock as AlarmManager keeps it, for the JVM: registrations by attempt key (a
 * set for a key replaces that key's, a cancel removes it). [allowed] is what
 * `canScheduleExactAlarms` answers; [refuseWith] makes every set throw, as AlarmManager does when
 * the permission is missing. Any call that would register something inexactly does not exist
 * here, so it could not go unnoticed: [calls] lists every call in order.
 */
class FakeAlarmClock : SystemAlarmClock {
    var allowed = true
    var refuseWith: SecurityException? = null

    /** What is registered now: attempt key to the alarm row id and the instant (epoch millis). */
    val registered = linkedMapOf<AttemptKey, Pair<Long, Long>>()
    val calls = mutableListOf<String>()

    /** The registrations of alarm [uuid] (an alarm has at most one at a time). */
    fun of(uuid: String): Map<AttemptKey, Long> = registered.filterKeys { it.alarmUuid == uuid }.mapValues { it.value.second }

    override fun canScheduleExact(): Boolean = allowed

    override fun setAlarmClock(alarmId: Long, key: AttemptKey, atMillis: Long) {
        calls += "setAlarmClock $alarmId $atMillis"
        refuseWith?.let { throw it }
        registered[key] = alarmId to atMillis
    }

    override fun cancel(key: AttemptKey) {
        calls += "cancel ${key.alarmUuid.take(8)}"
        registered.remove(key)
    }
}
