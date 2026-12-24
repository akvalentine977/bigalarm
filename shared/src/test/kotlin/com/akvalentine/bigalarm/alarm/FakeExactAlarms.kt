package com.akvalentine.bigalarm.alarm

import java.time.ZonedDateTime

/**
 * [ExactAlarms] that keeps what is registered, by alarm id, the way AlarmManager does: a [set]
 * for an id replaces that id's registration and [cancel] removes it. Every call is also kept in
 * order, so tests can see which id each cancel targeted.
 */
class FakeExactAlarms : ExactAlarms {
    /** What is registered now: alarm id to the instant it fires. */
    val registered = linkedMapOf<Long, ZonedDateTime>()

    /** Every call in order, e.g. "set 1 2026-12-23T07:30-05:00[America/New_York]", "cancel 2". */
    val calls = mutableListOf<String>()

    /** Ids passed to [cancel], in order. */
    val cancelled: List<Long> get() = calls.filter { it.startsWith("cancel ") }.map { it.removePrefix("cancel ").toLong() }

    override fun set(alarmId: Long, at: ZonedDateTime) {
        registered[alarmId] = at
        calls += "set $alarmId $at"
    }

    override fun cancel(alarmId: Long) {
        registered.remove(alarmId)
        calls += "cancel $alarmId"
    }
}
