package com.akvalentine.bigalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZonedDateTime

/**
 * PendingIntent identity on the real AlarmManager (plan milestone 3, item 3, and row M1's "one
 * registration per due attempt; legacy intents retired"): two alarms due in the same minute are two
 * registrations, each found again from literal strings; cancelling one removes its registration
 * and its PendingIntent and leaves the other; registrations of the kind the released builds made
 * (request code = row id, no data) are retired, counted, before the new ones are registered; and a
 * change committed but never registered is registered exactly once by the reconcile every start of
 * the process runs. Real device time throughout.
 *
 * An in-memory database with ids far above any real row, and every registration made is cancelled.
 */
class RingIdentityTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())
    private val exact = AlarmManagerExactAlarms(context, WatchAlarmIntents(context))
    private val scheduler = AlarmScheduler(repository, exact)
    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)
    private val used = mutableListOf<Long>()
    private val legacyMade = mutableListOf<PendingIntent>()

    @After
    fun cancelEverythingAndClose() {
        runBlocking { used.forEach { scheduler.cancel(it) } }
        legacyMade.forEach { alarmManager.cancel(it); it.cancel() }
        db.close()
    }

    private fun put(id: Long, hour: Int = 6, minute: Int = 30): Long = runBlocking {
        val alarm = Alarm(id = id, name = "Identity $id", hour = hour, minute = minute, repeat = Repeat(RepeatType.DAILY))
        repository.store(alarm, AlarmIdentity.first("1de70000-0000-4000-8000-" + id.toString().padStart(12, '0'), "test", null))
    }.also { used += it }

    private fun uuid(id: Long) = "1de70000-0000-4000-8000-" + id.toString().padStart(12, '0')

    private fun nextAt(hour: Int, minute: Int): Long {
        val now = ZonedDateTime.now()
        var at = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }

    private fun fireIntent(uuid: String, instant: Long, flags: Int = PendingIntent.FLAG_NO_CREATE): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(FIRE).setComponent(ComponentName(context.packageName, RECEIVER)).setData(Uri.parse("bigalarm://ring/$uuid/1/$instant/0")),
            PendingIntent.FLAG_IMMUTABLE or flags,
        )

    /** A registration as the released builds made it: request code = row id, no data. */
    private fun legacyIntent(alarmId: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            Intent(FIRE).setComponent(ComponentName(context.packageName, RECEIVER)).putExtra("alarm_id", alarmId),
            PendingIntent.FLAG_IMMUTABLE or flags,
        )

    /**
     * How many alarms of this app with the FIRE action the system holds, from `dumpsys alarm`:
     * distinct `operation=` PendingIntent records (an alarm clock's block also names its show
     * intent, which all of them share), since the soonest alarm clock is listed more than once.
     */
    private fun registeredFires(): Int {
        val pfd = instrumentation.uiAutomation.executeShellCommand("dumpsys alarm")
        val lines = ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }.lines()
        val records = HashSet<String>()
        for ((i, line) in lines.withIndex()) {
            if (!line.contains("tag=*walarm*:$FIRE")) continue
            lines.subList(i, minOf(lines.size, i + 8)).firstNotNullOfOrNull { RECORD.find(it)?.groupValues?.get(1) }?.let(records::add)
        }
        return records.size
    }

    @Test
    fun twoAlarmsInOneMinuteAreTwoRegistrationsAndCancellingOneLeavesTheOther() {
        val a = put(BASE + 1)
        val b = put(BASE + 2)
        val before = registeredFires()
        runBlocking { scheduler.rescheduleAll() }
        val at = nextAt(6, 30)
        assertEquals("two registrations", before + 2, registeredFires())
        assertNotNull("A found from literals", fireIntent(uuid(a), at))
        assertNotNull("B found from literals", fireIntent(uuid(b), at))
        runBlocking { scheduler.cancel(a) }
        assertNull("A's registration and its PendingIntent are gone", fireIntent(uuid(a), at))
        assertNotNull("B is still there", fireIntent(uuid(b), at))
        assertEquals("one registration left", before + 1, registeredFires())
    }

    @Test
    fun theReleasedKindOfRegistrationIsRetiredAndCountedBeforeTheNewOnesAreRegistered() {
        val a = put(BASE + 11)
        val b = put(BASE + 12)
        val c = put(BASE + 13)
        val before = registeredFires()
        // What the released builds left registered for each row.
        for (id in listOf(a, b, c)) {
            val pi = legacyIntent(id, PendingIntent.FLAG_UPDATE_CURRENT)!!
            legacyMade += pi
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(nextAt(6, 30), pi), pi)
        }
        assertEquals("three of the released kind", before + 3, registeredFires())
        runBlocking { scheduler.rescheduleAll() }
        for (id in listOf(a, b, c)) {
            assertNull("row $id: the released kind is gone", legacyIntent(id, PendingIntent.FLAG_NO_CREATE))
            assertNotNull("row $id: the new kind is there", fireIntent(uuid(id), nextAt(6, 30)))
        }
        assertEquals("exactly one registration per alarm", before + 3, registeredFires())
        // The retirement counts what it found: nothing is left now.
        assertEquals(0, exact.retireLegacy(listOf(a, b, c)))
        val again = legacyIntent(a, PendingIntent.FLAG_UPDATE_CURRENT)!!
        legacyMade += again
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(nextAt(6, 30), again), again)
        assertEquals(1, exact.retireLegacy(listOf(a, b, c)))
    }

    @Test
    fun aChangeCommittedButNeverRegisteredIsRegisteredExactlyOnceByTheStartupReconcile() {
        val before = registeredFires()
        // Committed; the process died before AlarmManager was called.
        val id = put(BASE + 21, hour = 5, minute = 15)
        assertNull(fireIntent(uuid(id), nextAt(5, 15)))
        // What BigAlarmApp runs on every start of the process, twice.
        runBlocking { scheduler.rescheduleAll() }
        runBlocking { AlarmScheduler(repository, exact).rescheduleAll() }
        assertNotNull(fireIntent(uuid(id), nextAt(5, 15)))
        assertEquals("exactly one registration", before + 1, registeredFires())
    }

    private companion object {
        const val BASE = 910_000L
        const val FIRE = "com.akvalentine.bigalarm.action.FIRE"
        const val RECEIVER = "com.akvalentine.bigalarm.alarm.AlarmReceiver"
        val RECORD = Regex("operation=PendingIntent\\{[0-9a-f]+: PendingIntentRecord\\{([0-9a-f]+)")
    }
}
