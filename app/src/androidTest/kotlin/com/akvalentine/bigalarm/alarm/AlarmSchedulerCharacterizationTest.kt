package com.akvalentine.bigalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/**
 * What the real scheduler registers with AlarmManager, recorded before the code is split into
 * modules (plan milestone 2), so the split cannot change it unnoticed.
 *
 * The installed app's alarms are already registered with the system under a fixed PendingIntent
 * identity: an explicit broadcast to `com.akvalentine.bigalarm.alarm.AlarmReceiver` with action
 * `com.akvalentine.bigalarm.action.FIRE` and the alarm id as request code. An update must build
 * the same identity, or it can neither replace nor cancel those registrations. These tests look
 * the registrations up from those literal strings, not from the code under test.
 *
 * Runs against an in-memory database with alarm ids far above any real row, and cancels every
 * registration it made.
 */
class AlarmSchedulerCharacterizationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())
    private val scheduler: SystemAlarms = productionScheduler()
    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)
    private val used = mutableListOf<Long>()

    /** The scheduler built the way the app builds it, over the test database. */
    private fun productionScheduler(): SystemAlarms =
        AlarmScheduler(repository, AlarmManagerExactAlarms(context, WatchAlarmIntents(context)))

    @After
    fun cancelEverythingAndClose() {
        used.forEach(scheduler::cancel)
        db.close()
    }

    private fun put(alarm: Alarm): Long = runBlocking { repository.upsert(alarm) }.also { used += it }

    /** The released fire PendingIntent for [alarmId] if it exists, built from literals only. */
    private fun releasedFireIntent(alarmId: Long): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            Intent(RELEASED_FIRE_ACTION).setComponent(ComponentName(context.packageName, RELEASED_RECEIVER)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    /** The next alarm clock's trigger time, waiting briefly for AlarmManager to catch up. */
    private fun nextAlarmClockMillis(expected: Long): Long? {
        var seen: Long? = null
        repeat(25) {
            seen = alarmManager.nextAlarmClock?.triggerTime
            if (seen == expected) return seen
            Thread.sleep(200)
        }
        return seen
    }

    @Test
    fun rescheduleRegistersEachEnabledAlarmUnderTheReleasedIdentity() {
        val id = put(Alarm(id = BASE + 1, name = "Identity", hour = 7, minute = 0, repeat = Repeat(RepeatType.DAILY)))
        assertNull("no registration before rescheduling", releasedFireIntent(id))
        runBlocking { scheduler.rescheduleAll() }
        assertNotNull("registered under the released identity", releasedFireIntent(id))
        assertNull("nothing registered under a neighbouring id", releasedFireIntent(id + 1))
    }

    @Test
    fun twoAlarmsInTheSameMinuteGetTwoRegistrations() {
        val a = put(Alarm(id = BASE + 11, name = "A", hour = 6, minute = 30, repeat = Repeat(RepeatType.DAILY)))
        val b = put(Alarm(id = BASE + 12, name = "B", hour = 6, minute = 30, repeat = Repeat(RepeatType.DAILY)))
        runBlocking { scheduler.rescheduleAll() }
        assertNotNull("A registered", releasedFireIntent(a))
        assertNotNull("B registered", releasedFireIntent(b))
    }

    @Test
    fun nextAlarmClockIsTheSoonestAndDeleteCancelsOnlyThatAlarm() {
        // Snoozes give exact, near instants that no other test alarm comes before.
        val soon = System.currentTimeMillis() + 30 * 60_000L
        val later = soon + 10 * 60_000L
        val first = put(Alarm(id = BASE + 21, name = "First", enabled = false, snoozedUntil = soon))
        val second = put(Alarm(id = BASE + 22, name = "Second", enabled = false, snoozedUntil = later))
        runBlocking { scheduler.rescheduleAll() }

        assertEquals("next alarm clock is the sooner snooze", soon, nextAlarmClockMillis(soon))
        val info = alarmManager.nextAlarmClock!!
        assertEquals("the indicator opens this app", context.packageName, info.showIntent.creatorPackage)
        assertNotNull(
            "the indicator opens the watch's MainActivity",
            PendingIntent.getActivity(
                context,
                0,
                Intent().setComponent(ComponentName(context.packageName, RELEASED_MAIN_ACTIVITY)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
            ),
        )

        runBlocking { AlarmActions(repository, scheduler, origin = { "test-origin" }).delete(first) }
        assertEquals("after deleting the first, the second is next", later, nextAlarmClockMillis(later))
        assertNotNull("the second is still registered", releasedFireIntent(second))
    }

    @Test
    fun anExpiredDatedOneOffIsSwitchedOffByTheReschedule() {
        val yesterday = LocalDate.now().minusDays(1).toEpochDay()
        val id = put(
            Alarm(id = BASE + 31, name = "Expired", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = yesterday)),
        )
        runBlocking { scheduler.rescheduleAll() }
        assertFalse("switched off", runBlocking { repository.get(id) }!!.enabled)
    }

    private companion object {
        /** Far above any real row id, so no registration of a real alarm is touched. */
        const val BASE = 900_000L
        const val RELEASED_FIRE_ACTION = "com.akvalentine.bigalarm.action.FIRE"
        const val RELEASED_RECEIVER = "com.akvalentine.bigalarm.alarm.AlarmReceiver"
        const val RELEASED_MAIN_ACTIVITY = "com.akvalentine.bigalarm.ui.MainActivity"
    }
}
