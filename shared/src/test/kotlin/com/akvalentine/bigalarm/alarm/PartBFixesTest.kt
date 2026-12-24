package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Two faults part A left, fixed in part B of milestone 3 (the third, a cancelled registration whose
 * PendingIntent stayed alive, needs AlarmManager and is pinned on a device by the app's
 * `RingIdentityTest`). Written against the API both before and after the fix, so the same file
 * shows each fault on the old code.
 */
class PartBFixesTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val now: ZonedDateTime = ZonedDateTime.of(2030, 1, 1, 12, 0, 0, 0, zone)

    private val dao = FakeAlarmDao()
    private val repository = AlarmRepository(dao)
    private val actions = AlarmActions(repository, RecordingSystemAlarms(), origin = { TEST_ORIGIN }) { now }

    private val daily = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    @Test
    fun snoozeReadsTheInjectedClockNotTheSystemClock() = runTest {
        val id = dao.seed(AlarmEntity.from(daily, AlarmIdentity("f1c50000-0000-4000-8000-000000000001", 1, 1, TEST_ORIGIN, null)))
        actions.snooze(id, 5)
        assertEquals(now.plusMinutes(5).toInstant().toEpochMilli(), dao.row(id)!!.snoozedUntil)
    }

    @Test
    fun theWriteAfterARingDoesNotBringBackAnAlarmDeletedMeanwhile() = runTest {
        // What the ring service did after a ring: read the alarm, then write it back. Deleted in between.
        val id = dao.seed(AlarmEntity.from(daily, AlarmIdentity("f1c50000-0000-4000-8000-000000000002", 1, 1, TEST_ORIGIN, null)))
        val read = repository.get(id)!!
        actions.delete(id)
        repository.upsert(read.copy(enabled = false))
        assertNull("the deleted alarm stays deleted", dao.row(id))
        assertEquals(0, dao.count)
    }
}
