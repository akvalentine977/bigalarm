package com.akvalentine.bigalarm.alarm

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.appGraph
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
 * The real path of a ring through the app's own receiver, service and notification, with the
 * app's real database and graph (plan milestone 3 gate: "real notification-intent tests"; "stale
 * notification taps"; "between enqueue and playback"): the key a registration carries arrives in
 * the notification's actions and full-screen intent unchanged; an old notification action for A
 * after A is over, or while B rings, does nothing to B; and a ring decided and persisted whose
 * output never started (the process died in between) is played once when the service starts
 * again, or reported missed if its time is over.
 *
 * These rings vibrate on the emulator. Every alarm made here is deleted afterwards, which stops
 * whatever of it still rings.
 */
class RingServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.appGraph
    private val notifications: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val made = mutableListOf<Long>()

    @Before
    fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun deleteWhatWasMade() {
        runBlocking { made.forEach { graph.actions.delete(it) } }
        waitFor("nothing rings after the clean-up") { RingingState.active.value == null && !runBlocking { graph.coordinator.hasAttempts() } }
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
    private fun dueNow(uuid: String): AttemptKey =
        AttemptKey(OccurrenceKey(uuid, 1, System.currentTimeMillis() / 60_000L * 60_000L), 0)

    private fun uri(key: AttemptKey) = Uri.parse("bigalarm://ring/${key.root.alarmUuid}/${key.root.generation}/${key.root.nominalAt}/${key.round}")

    /** What AlarmManager delivers: the explicit FIRE broadcast with the key as data. */
    private fun fire(key: AttemptKey) {
        context.sendBroadcast(
            Intent("com.akvalentine.bigalarm.action.FIRE")
                .setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.alarm.AlarmReceiver"))
                .setData(uri(key)),
        )
    }

    private fun waitFor(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting: $what")
    }

    private fun ringingNotification(): Notification? = notifications.activeNotifications.firstOrNull { it.id == 1 }?.notification

    /** The service's command for [key], looked up from literals; it exists only if the service made it. */
    private fun command(action: String, key: AttemptKey): PendingIntent? =
        PendingIntent.getService(
            context,
            0,
            Intent(action).setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.alarm.AlarmRingService")).setData(uri(key)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    /** The receiver's own onReceive, on the main thread, so the service cannot start before it returns. */
    private fun receiveOnMain(key: AttemptKey): Boolean {
        var heldOnReturn = false
        instrumentation.runOnMainSync {
            AlarmReceiver().onReceive(context, Intent("com.akvalentine.bigalarm.action.FIRE").setData(uri(key)))
            heldOnReturn = RingHandoff.of(context).held
        }
        return heldOnReturn
    }

    @Test
    fun theDeviceIsKeptAwakeFromTheBroadcastUntilTheServiceRings() {
        val (_, a) = alarm("Awake until it rings")
        val key = dueNow(a)
        RingHandoff.of(context).release()
        assertTrue("held when the receiver returns, before the service exists", receiveOnMain(key))
        waitFor("it rings") { RingingState.active.value?.key == key }
        // Far sooner than the hold's own time limit: the service let go, having its own lock.
        waitFor("the hand-over lock is released once it rings", seconds = 5) { !RingHandoff.of(context).held }
        assertEquals("still ringing", key, RingingState.active.value?.key)
    }

    @Test
    fun theDeviceIsLetSleepAgainWhenADeliveryStartsNoRing() {
        // An alarm that does not exist: the service decides there is nothing to ring and stops.
        val key = dueNow(java.util.UUID.randomUUID().toString())
        RingHandoff.of(context).release()
        assertTrue("held when the receiver returns", receiveOnMain(key))
        waitFor("released when the service has stopped with nothing to ring", seconds = 10) { !RingHandoff.of(context).held }
        assertNull(RingingState.active.value)
    }

    @Test
    fun theKeyGoesFromTheBroadcastToTheNotificationUnchangedAndStaleTapsDoNothingToB() {
        val (_, a) = alarm("Ring path A")
        val (_, b) = alarm("Ring path B")
        val keyA = dueNow(a)
        val keyB = dueNow(b)
        fire(keyA)
        waitFor("A rings") { RingingState.active.value?.key == keyA }
        waitFor("A's notification") { ringingNotification()?.actions?.size == 2 }
        val shown = ringingNotification()!!
        val dismissA = command("com.akvalentine.bigalarm.action.DISMISS", keyA)
        val snoozeA = command("com.akvalentine.bigalarm.action.SNOOZE", keyA)
        assertNotNull("A's dismiss carries A's key", dismissA)
        assertEquals("the notification's Dismiss is A's", dismissA, shown.actions[0].actionIntent)
        assertEquals("the notification's Snooze is A's", snoozeA, shown.actions[1].actionIntent)
        val screen = PendingIntent.getActivity(
            context,
            0,
            Intent().setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.ui.AlarmRingActivity")).setData(uri(keyA)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )
        assertEquals("the full-screen intent opens A's screen", screen, shown.fullScreenIntent)

        fire(keyB)
        waitFor("B queued behind A") { RingingState.queuedCount.value == 1 }
        assertEquals("A still rings", keyA, RingingState.active.value?.key)

        dismissA!!.send()
        waitFor("B rings after A") { RingingState.active.value?.key == keyB }
        waitFor("B's notification") { ringingNotification()?.actions?.get(0)?.actionIntent == command("com.akvalentine.bigalarm.action.DISMISS", keyB) }
        // A's old buttons, tapped late: nothing happens to B.
        dismissA.send()
        snoozeA!!.send()
        Thread.sleep(3_000)
        assertEquals("B rings on", keyB, RingingState.active.value?.key)
        assertNull("A was not snoozed", runBlocking { graph.repository.ringState() }.definitions[a]!!.snooze)
        assertEquals("one attempt due", 1, runBlocking { graph.repository.ringState() }.attempts.size)
        // A's ring delivered again: nothing.
        fire(keyA)
        Thread.sleep(2_000)
        assertEquals(keyB, RingingState.active.value?.key)
        assertEquals(0, RingingState.queuedCount.value)

        command("com.akvalentine.bigalarm.action.DISMISS", keyB)!!.send()
        waitFor("nothing rings") { RingingState.active.value == null }
        waitFor("the notification is gone") { ringingNotification() == null }
    }

    @Test
    fun aRingPersistedButNeverPlayedIsPlayedOnceWhenTheServiceStartsAgain() {
        val (_, a) = alarm("Enqueued A")
        val key = dueNow(a)
        // Decided and persisted with no service to play it: as if the process died in between.
        val step = runBlocking { graph.coordinator.dispatch { RingEvent.Due(key, it) } }
        assertEquals(RingOutcome.Accepted, step.outcome)
        assertTrue(step.effects.contains(RingEffect.StartOutput(key)))
        assertNull("nothing plays", RingingState.active.value)
        AlarmRingService.resume(context)
        waitFor("it plays") { RingingState.active.value?.key == key }
        waitFor("with its notification") { ringingNotification()?.actions?.get(0)?.actionIntent == command("com.akvalentine.bigalarm.action.DISMISS", key) }
        assertEquals("one attempt", 1, runBlocking { graph.repository.ringState() }.attempts.size)
        // Its delivery arriving now rings nothing more.
        fire(key)
        Thread.sleep(2_000)
        assertEquals(key, RingingState.active.value?.key)
        assertEquals(0, RingingState.queuedCount.value)
        AlarmRingService.dismiss(context, key)
        waitFor("stopped") { RingingState.active.value == null }
    }

    @Test
    fun aRingLeftActiveByADeadProcessResumesWithinItsTimeAndIsReportedMissedAfterIt() {
        val (idA, a) = alarm("Left active", ringUntilDismissed = false)
        val (idB, b) = alarm("Left long ago", ringUntilDismissed = false)
        val now = System.currentTimeMillis()
        val keyA = dueNow(a)
        val keyB = AttemptKey(OccurrenceKey(b, 1, keyA.root.nominalAt - 60 * 60_000L), 0)
        runBlocking {
            val dao = graph.database.alarmDao()
            dao.markConsumed(a, 1, keyA.root.nominalAt)
            dao.markConsumed(b, 1, keyB.root.nominalAt)
            // What a process that died mid-ring leaves: A ringing since a minute ago, B queued an hour ago.
            dao.putAttempt(RingAttemptEntity.from(Attempt(keyA, keyA.root.nominalAt, active = true, startedAt = now - 60_000L, seq = 1)))
            dao.putAttempt(RingAttemptEntity.from(Attempt(keyB, keyB.root.nominalAt, active = false, startedAt = null, seq = 2)))
        }
        AlarmRingService.resume(context)
        waitFor("A resumes") { RingingState.active.value?.key == keyA }
        waitFor("B is reported missed") { notifications.activeNotifications.any { it.id == 1000 + idB.toInt() } }
        assertTrue("A is not", notifications.activeNotifications.none { it.id == 1000 + idA.toInt() })
        assertEquals("only A is due", listOf(keyA), runBlocking { graph.repository.ringState() }.attempts.map { it.key })
        AlarmRingService.dismiss(context, keyA)
        waitFor("stopped") { RingingState.active.value == null }
        waitFor("the service is gone") { ringingNotification() == null }
    }

    @Test
    fun aDeliveryLaterThanTheWindowPostsMissedWithTheNameAndStartsNoRing() {
        val (id, a) = alarm("Late ring", ringUntilDismissed = false)
        // The window is the ring length (the auto-silence setting); this one is two minutes past it.
        val window = graph.settings.autoSilenceMinutes.value.coerceIn(1, 60) * 60_000L
        val nominal = (System.currentTimeMillis() - window - 2 * 60_000L) / 60_000L * 60_000L
        val key = AttemptKey(OccurrenceKey(a, 1, nominal), 0)
        fire(key)
        // Watched the whole time: no ring state, no ring notification (the one with Dismiss and Snooze).
        var rang = false
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline && notifications.activeNotifications.none { it.id == 1000 + id.toInt() }) {
            if (RingingState.active.value != null || ringingNotification()?.actions?.isNotEmpty() == true) rang = true
            Thread.sleep(50)
        }
        val missed = notifications.activeNotifications.firstOrNull { it.id == 1000 + id.toInt() }?.notification
        assertNotNull("reported missed", missed)
        val title = missed!!.extras.getString(Notification.EXTRA_TITLE)
        assertEquals("with the alarm's name", "Missed: ${graph.settings.displayName(runBlocking { graph.repository.get(id)!! })}", title)
        assertTrue(title, title!!.contains("Late ring", ignoreCase = true))
        waitFor("the service it started is gone") { ringingNotification() == null }
        Thread.sleep(1_000)
        if (RingingState.active.value != null || ringingNotification() != null) rang = true
        assertTrue("it never rang", !rang)
        val state = runBlocking { graph.repository.ringState() }
        assertTrue("nothing due", state.attempts.isEmpty())
        assertEquals("consumed through its own instant", nominal, state.definitions[a]!!.consumedThrough)
        assertTrue("its switch stays on", state.definitions[a]!!.enabled)
        val next = runBlocking { graph.repository.registrations() }[a]
        assertNotNull("registered again", next)
        assertTrue("for its next day", next!!.key.root.nominalAt > System.currentTimeMillis())
        // Delivered again: nothing more.
        notifications.cancel(1000 + id.toInt())
        fire(key)
        Thread.sleep(3_000)
        assertTrue("not reported twice", notifications.activeNotifications.none { it.id == 1000 + id.toInt() })
        assertNull(RingingState.active.value)
    }
}
