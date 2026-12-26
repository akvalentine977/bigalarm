package com.akvalentine.bigalarm.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.ExactOutcome
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZonedDateTime

/**
 * The phone's registrations on the emulator's real AlarmManager, at real time (plan milestone 4,
 * items 2 and 3): a saved alarm is an alarm clock registered at its next time under its attempt's
 * key; switching it off or deleting it leaves no registration (read back from the system: the
 * PendingIntent is gone and `dumpsys alarm` lists none of the app's); and after a reboot (the boot
 * broadcast handed to the app's own receiver) it is registered again at the same time.
 *
 * An in-memory database and settings of its own, installed as the app's graph so the receiver uses
 * them; every alarm made is deleted afterwards.
 */
class RegistrationTest {

    private val app get() = targetContext.applicationContext as PhoneApp
    private val graph = testGraph(clock = { ZonedDateTime.now() }, settingsName = "settings-test-registration", alarmClock = null)
    private val alarmManager: AlarmManager = targetContext.getSystemService(AlarmManager::class.java)
    private val made = mutableListOf<Long>()

    @Before
    fun install() {
        app.replaceGraph(graph)
    }

    @After
    fun cleanUp() {
        runBlocking { made.forEach { graph.writes.delete(it) } }
        app.replaceGraph(null)
        graph.database.close()
    }

    private fun save(name: String): Long {
        val at = ZonedDateTime.now().plusHours(2)
        val draft = AlarmDraft.new(ZonedDateTime.now(), NewAlarmDefaults(vibrate = true, sound = false, ringUntilDismissed = false))
            .update { it.copy(name = name, hour = at.hour, minute = at.minute, repeat = Repeat(RepeatType.DAILY)) }
        val id = (runBlocking { graph.writes.save(draft) } as SaveOutcome.Saved).id
        made += id
        return id
    }

    private fun uuid(id: Long) = runBlocking { graph.repository.getStored(id)!!.identity.uuid }

    private fun registration(id: Long) = runBlocking { graph.repository.registrations()[uuid(id)] }

    private fun uri(key: AttemptKey) = Uri.parse("bigalarm://ring/${key.root.alarmUuid}/${key.root.generation}/${key.root.nominalAt}/${key.round}")

    /** The registration's PendingIntent, looked up from literals; null if the app holds none. */
    private fun fireIntent(key: AttemptKey): PendingIntent? =
        PendingIntent.getBroadcast(
            targetContext,
            0,
            Intent(FIRE).setComponent(ComponentName(targetContext.packageName, RECEIVER)).setData(uri(key)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    /** Whether the system's alarm list holds any FIRE registration of this app. */
    private fun systemListsOurs(): Boolean = oursListed().isNotEmpty()

    /**
     * This app's FIRE registrations pending in `dumpsys alarm`: an `Alarm{...}` entry followed by
     * its tag line. (Android 17 also lists "Snapshot:" lines of alarms already removed; those are
     * history, not registrations.)
     */
    private fun oursListed(): List<String> {
        val lines = shell("dumpsys alarm").lines()
        return lines.indices
            .filter { it > 0 && lines[it].contains("tag=*walarm*:$FIRE") && lines[it - 1].contains("Alarm{") }
            .map { lines[it - 1].trim() + " | " + lines[it].trim() }
    }

    /** The system's next alarm clock, if it is this app's. */
    private fun ourNextAlarmClock(): AlarmManager.AlarmClockInfo? =
        alarmManager.nextAlarmClock?.takeIf { it.showIntent?.creatorPackage == targetContext.packageName }

    private fun waitFor(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting: $what")
    }

    @Test
    fun aSavedAlarmIsAnAlarmClockRegisteredAtItsTimeUnderItsKey() {
        val id = save("Registered here")
        val reg = registration(id)!!
        assertNotNull("the system holds the registration's PendingIntent", fireIntent(reg.key))
        assertTrue("dumpsys alarm lists it", systemListsOurs())
        assertEquals("the system's next alarm clock is ours, at its time", reg.dueAt, ourNextAlarmClock()?.triggerTime)
        assertEquals(ExactOutcome.SCHEDULED, graph.ledger.records.value[uuid(id)]?.outcome)
    }

    @Test
    fun switchingOffLeavesNoRegistrationWithTheSystem() {
        val id = save("Switched off here")
        val key = registration(id)!!.key
        runBlocking { graph.writes.setEnabled(id, false) }
        assertNull("no PendingIntent left", fireIntent(key))
        assertNull(registration(id))
        assertFalse("dumpsys alarm lists none of ours: ${oursListed()}", systemListsOurs())
        assertNull(ourNextAlarmClock())
    }

    @Test
    fun deletingLeavesNoRegistrationWithTheSystem() {
        val id = save("Deleted here")
        val key = registration(id)!!.key
        runBlocking { graph.writes.delete(id) }
        made -= id
        assertNull(fireIntent(key))
        assertFalse("${oursListed()}", systemListsOurs())
    }

    @Test
    fun afterARebootTheReceiverRegistersTheAlarmAgainAtTheSameTime() {
        val id = save("Back after a reboot")
        val reg = registration(id)!!
        // What a reboot leaves: the database as it was, nothing registered with the system.
        fireIntent(reg.key)!!.let {
            alarmManager.cancel(it)
            it.cancel()
        }
        assertFalse("${oursListed()}", systemListsOurs())
        val receiver = Class.forName(RECEIVER).getDeclaredConstructor().newInstance() as BroadcastReceiver
        receiver.onReceive(targetContext, Intent(Intent.ACTION_BOOT_COMPLETED))
        waitFor("registered again") { fireIntent(reg.key) != null && systemListsOurs() }
        assertEquals("at the same time", reg.dueAt, ourNextAlarmClock()?.triggerTime)
    }

    private companion object {
        const val FIRE = "com.akvalentine.bigalarm.phone.action.FIRE"
        const val RECEIVER = "com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver"
    }
}
