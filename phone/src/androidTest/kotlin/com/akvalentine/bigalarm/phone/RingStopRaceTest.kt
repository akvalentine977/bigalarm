package com.akvalentine.bigalarm.phone

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.alarm.PhoneRingingState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The phone's side of the watch's RingStopRaceTest: a ring that ends (Dismiss) or a late delivery
 * (reported missed) leaves the ringing service with nothing due, and it stops; an alarm delivered
 * in that same instant must still sound. The receiver's work for B runs on the main thread for a
 * few milliseconds right as the stop check is being made, over many rounds with different lengths.
 * Each round asserts that B sounds (its output started, by the service's own log line; the ringing
 * notification with B's name; B active), and that no round leaves a ring decided but silent.
 */
class RingStopRaceTest {

    private val context = targetContext
    private val graph get() = context.phoneGraph
    private val notifications: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val made = mutableListOf<Long>()

    @Before
    fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun deleteWhatWasMade() {
        runBlocking { made.forEach { graph.writes.delete(it) } }
        waitFor("nothing is due after the clean-up") { !runBlocking { graph.coordinator.hasAttempts() } }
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
        context.sendBroadcast(Intent(FIRE).setComponent(ComponentName(context.packageName, RECEIVER)).setData(uri(key)))
    }

    /** What the receiver does for [key], on the main thread, after that thread has been busy for [busyMillis]. */
    private fun receiverOnMain(key: AttemptKey, busyMillis: Long) {
        main.post {
            if (busyMillis > 0) SystemClock.sleep(busyMillis)
            context.startForegroundService(Intent(START).setComponent(ComponentName(context.packageName, SERVICE)).setData(uri(key)))
        }
    }

    private fun dismiss(key: AttemptKey) {
        context.startService(Intent(DISMISS).setComponent(ComponentName(context.packageName, SERVICE)).setData(uri(key)))
    }

    private fun waitFor(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting: $what")
    }

    private fun ringing(): Notification? = notifications.activeNotifications.firstOrNull { it.id == 1 }?.notification

    private fun log(): String = shell("logcat -d -s PhoneRingService:I")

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
            active = PhoneRingingState.active.value?.key == key
            named = ringing()?.extras?.getString(Notification.EXTRA_TITLE)?.contains(name, ignoreCase = true) == true
            sounding = log().contains("Ringing $key")
            if (active && named && sounding) return null
            Thread.sleep(100)
        }
        val stored = runBlocking { graph.repository.ringState() }
        val decided = stored.active?.key == key
        val title = ringing()?.extras?.getString(Notification.EXTRA_TITLE)
        val shed = shell("logcat -d -s NotificationService:*").lines().count { "Shedding" in it && context.packageName in it }
        return "output started $sounding, notification named $named (title '$title'), active $active; stored as ringing $decided" +
            (if (decided && !sounding) " (DECIDED BUT SILENT)" else "") + "; service running ${serviceRunning()}; updates shed so far $shed"
    }

    private fun endRound(vararg ids: Long) {
        runBlocking { ids.forEach { graph.writes.delete(it) } }
        made.removeAll(ids.toList())
        waitFor("nothing rings between rounds") { PhoneRingingState.active.value == null && !runBlocking { graph.coordinator.hasAttempts() } }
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
            waitFor("A rings") { PhoneRingingState.active.value?.key == keyA && log().contains("Ringing $keyA") }
            dismiss(keyA)
            // The dismissal has been carried out on the main thread; its stop check comes next.
            val until = SystemClock.elapsedRealtime() + 5_000
            while (PhoneRingingState.active.value != null && SystemClock.elapsedRealtime() < until) Thread.yield()
            receiverOnMain(keyB, busy)
            verdict(keyB, "Race B$round")?.let { failures += "round $round (main busy $busy ms): $it" }
            endRound(idA, idB)
        }
        report(failures)
    }

    @Test
    fun aRingDeliveredJustAfterALateOneIsReportedMissedAlwaysSounds() {
        val window = graph.settings.autoSilenceMinutes.value * 60_000L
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
        const val FIRE = "com.akvalentine.bigalarm.phone.action.FIRE"
        const val START = "com.akvalentine.bigalarm.phone.action.START_RINGING"
        const val DISMISS = "com.akvalentine.bigalarm.phone.action.DISMISS"
        const val RECEIVER = "com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver"
        const val SERVICE = "com.akvalentine.bigalarm.phone.alarm.PhoneRingService"
        const val ROUNDS = 30
        val BUSY = longArrayOf(0, 2, 5, 10, 20, 40)
    }
}
