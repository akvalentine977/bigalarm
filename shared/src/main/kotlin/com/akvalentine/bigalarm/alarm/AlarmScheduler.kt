package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Schedule
import com.akvalentine.bigalarm.data.AlarmRepository
import java.time.ZonedDateTime

/**
 * Keeps the system's registrations equal to the database: every alarm that will ring again is
 * registered at its next trigger, every other one is cancelled. How a registration reaches the
 * system is [exact]'s business ([AlarmManagerExactAlarms] in the apps), so this rule runs on the
 * JVM in tests with a fake. [clock] is read once per [rescheduleAll].
 */
class AlarmScheduler(
    private val repository: AlarmRepository,
    private val exact: ExactAlarms,
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
) : SystemAlarms {

    /** Recomputes and re-registers all alarms. Safe to call often; it is idempotent. */
    override suspend fun rescheduleAll() {
        val now = clock()
        for (alarm in repository.getAll()) {
            val next = Schedule.nextTrigger(alarm, now)
            if (next == null) {
                cancel(alarm.id)
                // A one-off whose date has passed (watch was off, etc.) is switched off so the list is honest.
                if (alarm.enabled && alarm.repeat.type == RepeatType.ONCE) {
                    repository.setEnabled(alarm.id, false)
                }
            } else {
                exact.set(alarm.id, next)
            }
        }
    }

    override fun cancel(alarmId: Long) {
        exact.cancel(alarmId)
    }
}
