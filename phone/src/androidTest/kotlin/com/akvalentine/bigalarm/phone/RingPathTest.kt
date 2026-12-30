package com.akvalentine.bigalarm.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.data.RingAttemptEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The real path of a ring on the phone, through its own receiver, ringing service and notification,
 * with the app's real graph and database and real time (plan milestone 4, item 2, done as the
 * watch's RingServiceTest does it). Components are named by literal strings, as the system names
 * them: the key a registration carries arrives in the notification's Dismiss and Snooze and in its
 * full-screen intent unchanged; the ringing and missed notifications are local-only, on the alarm
 * channels, in the alarm category; a Dismiss carrying a queued ring's key does not stop the ring
 * that is sounding, and an old notification's buttons do nothing to the next ring; a ring decided
 * but never played (the process died in between) is played once when the service starts again; a
 * ring left active by a dead process resumes for the rest of its time and times out into a "missed"
 * notification.
 *
 * These rings vibrate on the emulator. Every alarm made here is deleted afterwards, which stops
 * whatever of it still rings.
 */
class RingPathTest {

    private val context = targetContext
    private val graph get() = context.phoneGraph
    private val notifications: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val made = mutableListOf<Long>()

    @Before
    fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun deleteWhatWasMade() {
        runBlocking { made.forEach { graph.writes.delete(it) } }
        waitFor("nothing is due after the clean-up") { !runBlocking { graph.coordinator.hasAttempts() } }
        waitFor("the ringing notification is gone") { ringing() == null }
        notifications.cancelAll()
    }

    /** A new daily alarm (its own time does not matter here); its row id and uuid. */
    private fun alarm(name: String, ringUntilDismissed: Boolean = true): Pair<Long, String> {
        val uuid = java.util.UUID.randomUUID().toString()
        val id = runBlocking {
            graph.repository.store(
                Alarm(name = name, hour = 3, minute = 3, repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = ringUntilDismissed, createdAt = 1),
                AlarmIdentity.first(uuid, "test", null),
            )
        }
        made += id
        return id to uuid
    }

    /** An attempt of [uuid] due this minute, by device time. */
    private fun dueNow(uuid: String): AttemptKey = AttemptKey(OccurrenceKey(uuid, 1, System.currentTimeMillis() / 60_000L * 60_000L), 0)

    private fun uri(key: AttemptKey) = Uri.parse("bigalarm://ring/${key.root.alarmUuid}/${key.root.generation}/${key.root.nominalAt}/${key.round}")

    /** What AlarmManager delivers: the explicit FIRE broadcast to the phone's receiver with the key as data. */
    private fun fire(key: AttemptKey) {
        context.sendBroadcast(Intent(FIRE).setComponent(ComponentName(context.packageName, RECEIVER)).setData(uri(key)))
    }

    private fun waitFor(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting: $what")
    }

    private fun ringing(): Notification? = notifications.activeNotifications.firstOrNull { it.id == RINGING_ID }?.notification

    private fun active(): AttemptKey? = runBlocking { graph.repository.ringState() }.active?.key

    private fun queued(): Int = runBlocking { graph.repository.ringState() }.queued.size

    /** The service's command for [key], looked up from literals; it exists only if the service made it. */
    private fun command(action: String, key: AttemptKey): PendingIntent? =
        PendingIntent.getService(
            context,
            0,
            Intent(action).setComponent(ComponentName(context.packageName, SERVICE)).setData(uri(key)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    private fun startService(action: String, key: AttemptKey? = null) {
        val intent = Intent(action).setComponent(ComponentName(context.packageName, SERVICE))
        if (key != null) intent.data = uri(key)
        if (action == RESUME) context.startForegroundService(intent) else context.startService(intent)
    }

    @Test
    fun theKeyGoesFromTheBroadcastToALocalOnlyAlarmNotificationAndEachDismissStopsOnlyItsOwnRing() {
        val (_, a) = alarm("Ring path A")
        val (_, b) = alarm("Ring path B")
        val keyA = dueNow(a)
        val keyB = dueNow(b)
        fire(keyA)
        waitFor("A rings") { active() == keyA && ringing()?.actions?.size == 2 }
        val shown = ringing()!!
        val dismissA = command(DISMISS, keyA)
        val snoozeA = command(SNOOZE, keyA)
        assertNotNull("A's dismiss carries A's key", dismissA)
        assertEquals("the notification's Dismiss is A's", dismissA, shown.actions[0].actionIntent)
        assertEquals("the notification's Snooze is A's", snoozeA, shown.actions[1].actionIntent)
        val screen = PendingIntent.getActivity(
            context,
            0,
            Intent().setComponent(ComponentName(context.packageName, RING_ACTIVITY)).setData(uri(keyA)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )
        assertNotNull(screen)
        assertEquals("the full-screen intent opens A's ringing screen", screen, shown.fullScreenIntent)
        assertTrue("local-only: not mirrored to the watch", shown.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertEquals(Notification.CATEGORY_ALARM, shown.category)
        assertEquals("phone_ringing", shown.channelId)

        fire(keyB)
        waitFor("B queued behind A") { queued() == 1 }
        // A Dismiss carrying B's key (B is queued): A rings on, B is over.
        startService(DISMISS, keyB)
        waitFor("B is no longer queued") { queued() == 0 }
        Thread.sleep(1_500)
        assertEquals("A rings on after B's Dismiss", keyA, active())
        assertEquals("A's notification is still up", dismissA, ringing()?.actions?.get(0)?.actionIntent)

        dismissA!!.send()
        waitFor("nothing rings after A's Dismiss") { active() == null && ringing() == null }
        // A's old buttons, tapped late: nothing happens, nothing is snoozed.
        dismissA.send()
        snoozeA!!.send()
        Thread.sleep(2_000)
        assertNull(active())
        assertNull("A was not snoozed", runBlocking { graph.repository.ringState() }.definitions[a]!!.snooze)
        // A's ring delivered again: nothing.
        fire(keyA)
        Thread.sleep(2_000)
        assertNull(active())
    }

    /** The receiver's own onReceive, on the main thread, so the service cannot start before it returns. */
    private fun receiveOnMain(key: AttemptKey): Boolean {
        var heldOnReturn = false
        instrumentation.runOnMainSync {
            com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver().onReceive(context, Intent(FIRE).setData(uri(key)))
            heldOnReturn = com.akvalentine.bigalarm.alarm.RingHandoff.of(context).held
        }
        return heldOnReturn
    }

    @Test
    fun theDeviceIsKeptAwakeFromTheBroadcastUntilTheServiceRings() {
        val handoff = com.akvalentine.bigalarm.alarm.RingHandoff.of(context)
        val (_, a) = alarm("Awake until it rings")
        val key = dueNow(a)
        handoff.release()
        assertTrue("held when the receiver returns, before the service exists", receiveOnMain(key))
        waitFor("it rings") { active() == key && ringing() != null }
        // Far sooner than the hold's own time limit: the service let go, having its own lock.
        waitFor("the hand-over lock is released once it rings", seconds = 5) { !handoff.held }
        assertEquals("still ringing", key, active())
    }

    @Test
    fun theDeviceIsLetSleepAgainWhenADeliveryStartsNoRing() {
        val handoff = com.akvalentine.bigalarm.alarm.RingHandoff.of(context)
        // An alarm that does not exist: the service decides there is nothing to ring and stops.
        val key = dueNow(java.util.UUID.randomUUID().toString())
        handoff.release()
        assertTrue("held when the receiver returns", receiveOnMain(key))
        waitFor("released when the service has stopped with nothing to ring", seconds = 10) { !handoff.held }
        assertEquals(null, active())
    }

    @Test
    fun twoRingsInOneMinuteRingOneAfterTheOtherEachStoppedByItsOwnDismiss() {
        val (_, a) = alarm("Twin A")
        val (_, b) = alarm("Twin B")
        val keyA = dueNow(a)
        val keyB = dueNow(b)
        fire(keyA)
        waitFor("A rings") { active() == keyA }
        fire(keyB)
        waitFor("B queued") { queued() == 1 }
        command(DISMISS, keyA)!!.send()
        waitFor("B rings after A, with its own notification") {
            active() == keyB && ringing()?.actions?.get(0)?.actionIntent == command(DISMISS, keyB)
        }
        command(DISMISS, keyB)!!.send()
        waitFor("nothing rings") { active() == null && ringing() == null }
    }

    @Test
    fun aRingPersistedButNeverPlayedIsPlayedOnceWhenTheServiceStartsAgain() {
        val (_, a) = alarm("Enqueued A")
        val key = dueNow(a)
        // Decided and persisted with no service to play it: as if the process died in between.
        val step = runBlocking { graph.coordinator.dispatch { RingEvent.Due(key, it) } }
        assertEquals(RingOutcome.Accepted, step.outcome)
        assertTrue(step.effects.contains(RingEffect.StartOutput(key)))
        assertNull("nothing plays", ringing())
        startService(RESUME)
        waitFor("it plays, with its notification") { ringing()?.actions?.get(0)?.actionIntent == command(DISMISS, key) }
        assertEquals("one attempt", 1, runBlocking { graph.repository.ringState() }.attempts.size)
        fire(key)
        Thread.sleep(2_000)
        assertEquals(key, active())
        assertEquals(0, queued())
        startService(DISMISS, key)
        waitFor("stopped") { active() == null && ringing() == null }
    }

    @Test
    fun aRingLeftActiveByADeadProcessResumesAndTimesOutIntoALocalOnlyMissedNotification() {
        val (idA, a) = alarm("Left active", ringUntilDismissed = false)
        val (idB, b) = alarm("Left long ago", ringUntilDismissed = false)
        val now = System.currentTimeMillis()
        val timeout = graph.settings.autoSilenceMinutes.value * 60_000L
        val keyA = dueNow(a)
        val keyB = AttemptKey(OccurrenceKey(b, 1, keyA.root.nominalAt - 60 * 60_000L), 0)
        runBlocking {
            val dao = graph.database.alarmDao()
            dao.markConsumed(a, 1, keyA.root.nominalAt)
            dao.markConsumed(b, 1, keyB.root.nominalAt)
            // A process that died mid-ring left A ringing, 6 s short of its time, and B queued an hour ago.
            dao.putAttempt(RingAttemptEntity.from(Attempt(keyA, keyA.root.nominalAt, active = true, startedAt = now - timeout + 6_000L, seq = 1)))
            dao.putAttempt(RingAttemptEntity.from(Attempt(keyB, keyB.root.nominalAt, active = false, startedAt = null, seq = 2)))
        }
        startService(RESUME)
        waitFor("A resumes") { active() == keyA && ringing() != null }
        waitFor("B is reported missed") { notifications.activeNotifications.any { it.id == MISSED_BASE + idB.toInt() } }
        waitFor("A runs out and is reported missed", seconds = 30) { notifications.activeNotifications.any { it.id == MISSED_BASE + idA.toInt() } }
        waitFor("nothing rings") { active() == null && ringing() == null }
        val missed = notifications.activeNotifications.single { it.id == MISSED_BASE + idA.toInt() }.notification
        assertTrue("the missed notification is local-only", missed.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertEquals("phone_missed", missed.channelId)
    }

    @Test
    fun aDeliveryLaterThanTheWindowPostsALocalOnlyMissedNotificationWithTheNameAndStartsNoRing() {
        val (id, a) = alarm("Late ring", ringUntilDismissed = false)
        // The window is the ring length (the auto-silence setting); this one is two minutes past it.
        val window = graph.settings.autoSilenceMinutes.value * 60_000L
        val nominal = (System.currentTimeMillis() - window - 2 * 60_000L) / 60_000L * 60_000L
        val key = AttemptKey(OccurrenceKey(a, 1, nominal), 0)
        fire(key)
        // Watched the whole time: never due, never a ring notification (the one with Dismiss and Snooze).
        var rang = false
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline && notifications.activeNotifications.none { it.id == MISSED_BASE + id.toInt() }) {
            if (active() != null || ringing()?.actions?.isNotEmpty() == true) rang = true
            Thread.sleep(50)
        }
        val missed = notifications.activeNotifications.firstOrNull { it.id == MISSED_BASE + id.toInt() }?.notification
        assertNotNull("reported missed", missed)
        val title = missed!!.extras.getString(Notification.EXTRA_TITLE)
        assertEquals("with the alarm's name", "Missed: ${graph.settings.displayName(runBlocking { graph.repository.get(id)!! })}", title)
        assertTrue(title, title!!.contains("Late ring", ignoreCase = true))
        assertTrue("local-only", missed.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertEquals("phone_missed", missed.channelId)
        waitFor("the service it started is gone") { ringing() == null }
        Thread.sleep(1_000)
        if (active() != null || ringing() != null) rang = true
        assertTrue("it never rang", !rang)
        val state = runBlocking { graph.repository.ringState() }
        assertTrue("nothing due", state.attempts.isEmpty())
        assertEquals("consumed through its own instant", nominal, state.definitions[a]!!.consumedThrough)
        assertTrue("its switch stays on", state.definitions[a]!!.enabled)
        val next = runBlocking { graph.repository.registrations() }[a]
        assertNotNull("registered again", next)
        assertTrue("for its next day", next!!.key.root.nominalAt > System.currentTimeMillis())
        // Delivered again: nothing more.
        notifications.cancel(MISSED_BASE + id.toInt())
        fire(key)
        Thread.sleep(3_000)
        assertTrue("not reported twice", notifications.activeNotifications.none { it.id == MISSED_BASE + id.toInt() })
        assertNull(active())
    }

    private companion object {
        const val FIRE = "com.akvalentine.bigalarm.phone.action.FIRE"
        const val DISMISS = "com.akvalentine.bigalarm.phone.action.DISMISS"
        const val SNOOZE = "com.akvalentine.bigalarm.phone.action.SNOOZE"
        const val RESUME = "com.akvalentine.bigalarm.phone.action.RESUME_RINGING"
        const val RECEIVER = "com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver"
        const val SERVICE = "com.akvalentine.bigalarm.phone.alarm.PhoneRingService"
        const val RING_ACTIVITY = "com.akvalentine.bigalarm.phone.ui.RingActivity"
        const val RINGING_ID = 1
        const val MISSED_BASE = 1000
    }
}
