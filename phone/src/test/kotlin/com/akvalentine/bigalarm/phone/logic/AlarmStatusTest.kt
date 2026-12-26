package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Registration
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What one alarm's status line says (plan milestone 4, item 3): saved, scheduled on this phone (only
 * when the system took the registration the database wants), needs permission (when it refused),
 * or off with no registration. Peer received and peer scheduled belong to sync (milestone 5) and
 * are not states here.
 */
class AlarmStatusTest {

    private val uuid = "5c4e0000-0000-4000-8000-000000000002"
    private val t1 = 1_798_000_000_000L
    private val key = AttemptKey(OccurrenceKey(uuid, 1, t1), 0)
    private val on = Alarm(id = 1, name = "Walk", enabled = true)
    private val off = on.copy(enabled = false)
    private val wanted = Registration(key, t1)

    @Test
    fun scheduledOnlyWhenTheSystemTookTheWantedRegistration() {
        assertEquals(AlarmStatus(ScheduleState.SCHEDULED, t1), AlarmStatuses.of(on, wanted, ExactRecord(key, t1, ExactOutcome.SCHEDULED)))
    }

    @Test
    fun refusedIsNeedsPermissionNeverScheduled() {
        assertEquals(ScheduleState.NEEDS_PERMISSION, AlarmStatuses.of(on, wanted, ExactRecord(key, t1, ExactOutcome.REFUSED)).state)
    }

    @Test
    fun aRegistrationNotYetConfirmedInThisProcessIsChecking() {
        assertEquals(ScheduleState.CHECKING, AlarmStatuses.of(on, wanted, null).state)
        val older = ExactRecord(AttemptKey(OccurrenceKey(uuid, 1, t1 - 86_400_000L), 0), t1 - 86_400_000L, ExactOutcome.SCHEDULED)
        assertEquals("the system holds an older attempt than the one wanted", ScheduleState.CHECKING, AlarmStatuses.of(on, wanted, older).state)
    }

    @Test
    fun offWithNoRegistrationIsOff() {
        assertEquals(ScheduleState.OFF, AlarmStatuses.of(off, null, ExactRecord(key, t1, ExactOutcome.CANCELLED)).state)
        assertEquals(ScheduleState.OFF, AlarmStatuses.of(off, null, null).state)
    }

    @Test
    fun onButNothingToRegisterIsSavedNotScheduled() {
        assertEquals(ScheduleState.NOT_SCHEDULED, AlarmStatuses.of(on, null, null).state)
    }
}
