package com.akvalentine.bigalarm.alarm

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * A ring that ends (Dismiss) or a late delivery (reported missed) leaves the ringing service with
 * nothing due, and it stops; an alarm delivered in that same instant must still sound. Its start
 * is issued by the receiver on the main thread, so the step that stops the service can be queued
 * ahead of the start command it then never sees; here the receiver's work for B runs on the main
 * thread for a few milliseconds (as a receiver, a frame or a collection there would) right as the
 * stop check is being made, over many rounds with different lengths.
 *
 * Each round asserts that B sounds (its output started, by the service's own log line; the ringing
 * notification with B's name; B active), and that no round leaves a ring decided but silent.
 */
class RingStopRaceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.appGraph
    private val notifications: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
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

    private fun alarm(name: String): Pair<Long, String> {
        val uuid = java.util.UUID.randomUUID().toString()
        val id = runBlocking {
            graph.repository.store(
                Alarm(name = name, hour = 3, minute = 3, repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = true, createdAt = 1),
                AlarmIdentity.first(uuid, "test", null),
            )
        }
        made += id
        return id to uuid
    }

    private fun dueNow(uuid: String) = AttemptKey(OccurrenceKey(uuid, 1, System.currentTimeMillis() / 60_000L * 60_000L), 0)

    private fun uri(key: AttemptKey) = Uri.parse("bigalarm://ring/${key.root.alarmUuid}/${key.root.generation}/${key.root.nominalAt}/${key.round}")

    private fun fire(key: AttemptKey) {
        context.sendBroadcast(
            Intent("com.akvalentine.bigalarm.action.FIRE")
                .setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.alarm.AlarmReceiver"))
                .setData(uri(key)),
        )
    }

    /** What the receiver does for [key], on the main thread, after that thread has been busy for [busyMillis]. */
    private fun receiverOnMain(key: AttemptKey, busyMillis: Long) {
        main.post {
            if (busyMillis > 0) SystemClock.sleep(busyMillis)
            context.startForegroundService(
                Intent("com.akvalentine.bigalarm.action.START_RINGING")
                    .setComponent(ComponentName(context.packageName, SERVICE))
                    .setData(uri(key)),
            )
        }
    }

    private fun waitFor(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting: $what")
    }

    private fun ringingNotification(): Notification? = notifications.activeNotifications.firstOrNull { it.id == 1 }?.notification

    private fun log(): String = shell("logcat -d -s AlarmRingService:I")

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    /** How many of this app's notification updates the system has dropped for coming too fast. */
    private fun shed(): Int = shell("logcat -d -s NotificationService:*").lines().count { "Shedding" in it && context.packageName in it }

    @Suppress("DEPRECATION") // getRunningServices still lists the caller's own services
    private fun serviceRunning(): Boolean =
        context.getSystemService(ActivityManager::class.java).getRunningServices(50).any { it.service.className == SERVICE }

    /** Null if B sounds; otherwise what was wrong. */
    private fun verdict(key: AttemptKey, name: String): String? {
        val deadline = System.currentTimeMillis() + 8_000L
        var sounding = false
        var named = false
        var active = false
        while (System.currentTimeMillis() < deadline) {
            active = RingingState.active.value?.key == key
            named = ringingNotification()?.extras?.getString(Notification.EXTRA_TITLE)?.contains(name, ignoreCase = true) == true
            sounding = log().contains("Ringing $key")
            if (active && named && sounding) return null
            Thread.sleep(100)
        }
        val stored = runBlocking { graph.repository.ringState() }
        val decided = stored.active?.key == key
        val title = ringingNotification()?.extras?.getString(Notification.EXTRA_TITLE)
        return "output started $sounding, notification named $named (title '$title'), active $active; stored as ringing $decided" +
            (if (decided && !sounding) " (DECIDED BUT SILENT)" else "") + "; service running ${serviceRunning()}; updates shed so far ${shed()}"
    }

    /** Ends the round: B dismissed if it rings, both alarms deleted, the service gone. */
    private fun endRound(vararg ids: Long) {
        runBlocking { ids.forEach { graph.actions.delete(it) } }
        made.removeAll(ids.toList())
        waitFor("nothing rings between rounds") { RingingState.active.value == null && !runBlocking { graph.coordinator.hasAttempts() } }
        waitFor("the service has stopped between rounds") { !serviceRunning() }
        notifications.cancelAll()
    }

    private fun report(failures: List<String>) {
        assertEquals("rounds where B did not sound, of $ROUNDS:\n" + failures.joinToString("\n"), 0, failures.size)
    }

    @Test
    fun aRingDeliveredAsTheLastOneIsDismissedAlwaysSounds() {
        val failures = mutableListOf<String>()
        for (round in 0 until ROUNDS) {
            val busy = BUSY[round % BUSY.size]
            val (idA, a) = alarm("Race A$round")
            val (idB, b) = alarm("Race B$round")
            val keyA = dueNow(a)
            val keyB = dueNow(b)
            fire(keyA)
            waitFor("A rings") { RingingState.active.value?.key == keyA && log().contains("Ringing $keyA") }
            AlarmRingService.dismiss(context, keyA)
            // The dismissal has been carried out on the main thread; its stop check comes next.
            val until = SystemClock.elapsedRealtime() + 5_000
            while (RingingState.active.value != null && SystemClock.elapsedRealtime() < until) Thread.yield()
            receiverOnMain(keyB, busy)
            verdict(keyB, "Race B$round")?.let { failures += "round $round (main busy $busy ms): $it" }
            endRound(idA, idB)
        }
        report(failures)
    }

    @Test
    fun aRingDeliveredJustAfterALateOneIsReportedMissedAlwaysSounds() {
        val window = graph.settings.autoSilenceMinutes.value.coerceIn(1, 60) * 60_000L
        val failures = mutableListOf<String>()
        for (round in 0 until ROUNDS) {
            val busy = BUSY[round % BUSY.size]
            val (idL, l) = alarm("Race L$round")
            val (idB, b) = alarm("Race B$round")
            val late = AttemptKey(OccurrenceKey(l, 1, (System.currentTimeMillis() - window - 2 * 60_000L) / 60_000L * 60_000L), 0)
            val keyB = dueNow(b)
            fire(late)
            // "Missed" is posted as the decision is handed over; the stop check follows it.
            val until = SystemClock.elapsedRealtime() + 15_000
            while (notifications.activeNotifications.none { it.id == 1000 + idL.toInt() } && SystemClock.elapsedRealtime() < until) Thread.yield()
            receiverOnMain(keyB, busy)
            verdict(keyB, "Race B$round")?.let { failures += "round $round (main busy $busy ms): $it" }
            endRound(idL, idB)
        }
        report(failures)
    }

    private companion object {
        const val SERVICE = "com.akvalentine.bigalarm.alarm.AlarmRingService"
        const val ROUNDS = 30
        val BUSY = longArrayOf(0, 2, 5, 10, 20, 40)
    }
}
