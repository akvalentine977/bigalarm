package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.AttemptKey
import java.time.ZonedDateTime

/**
 * [ExactAlarms] that keeps what is registered the way AlarmManager does since schema version 3:
 * by attempt key, so a [set] replaces only that key's registration and [cancel] removes it. Every
 * call is also kept in order, so tests can see which alarm each cancel targeted. [registered] reads
 * the registrations by alarm row id and fails if an alarm has two at once.
 */
class FakeExactAlarms : ExactAlarms {
    /** What is registered now: attempt key to the alarm row id and the instant it fires. */
    val byKey = linkedMapOf<AttemptKey, Pair<Long, ZonedDateTime>>()

    /** Registrations of the releases before version 3 (no key), by row id; [retireLegacy] removes them. */
    val legacy = linkedSetOf<Long>()

    /** What is registered now: alarm id to the instant it fires. Exactly one registration per alarm. */
    val registered: Map<Long, ZonedDateTime>
        get() {
            val byId = byKey.values.groupBy({ it.first }, { it.second })
            check(byId.values.all { it.size == 1 }) { "an alarm has more than one registration: $byKey" }
            return byId.mapValues { it.value.single() }
        }

    /** The key alarm row [alarmId] is registered under, or null. */
    fun keyOf(alarmId: Long): AttemptKey? = byKey.entries.firstOrNull { it.value.first == alarmId }?.key

    /** Every call in order, e.g. "set 1 2026-12-23T07:30-05:00[America/New_York]", "cancel 2". */
    val calls = mutableListOf<String>()

    /** Alarm ids whose registration [cancel] removed, in order. */
    val cancelled: List<Long> get() = calls.filter { it.startsWith("cancel ") }.map { it.removePrefix("cancel ").toLong() }

    override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
        byKey[key] = alarmId to at
        calls += "set $alarmId $at"
    }

    override fun cancel(key: AttemptKey) {
        val removed = byKey.remove(key) ?: return
        calls += "cancel ${removed.first}"
    }

    override fun retireLegacy(alarmIds: Collection<Long>): Int {
        val found = alarmIds.filter { it in legacy }
        legacy.removeAll(found.toSet())
        calls += "retireLegacy ${found.size} of ${alarmIds.size}"
        return found.size
    }
}
