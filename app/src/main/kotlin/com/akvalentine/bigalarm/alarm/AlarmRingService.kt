package com.akvalentine.bigalarm.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.util.Log
import com.akvalentine.bigalarm.BigAlarmApp
import com.akvalentine.bigalarm.R
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Brand
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingStep
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.ui.AlarmRingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that makes an alarm ring: vibration, optional sound, a wake lock, a
 * high-priority notification with Dismiss/Snooze actions, and the full-screen ringing activity.
 *
 * It decides nothing itself. Every intent it gets is one event for [RingCoordinator] (a ring that
 * is due, Dismiss or Snooze for one attempt's key, a restart), and every decision comes back as
 * effects, which this carries out on the main thread in the order they were decided (see
 * [RingOutput]). Two alarms in the same minute are two attempts: the second waits in the queue,
 * and an action names the attempt it is for, so a stop for one never stops the other. What is
 * ringing and queued is in the database, so when the system restarts this service after its
 * process died (it is sticky), the ring that was active resumes for the rest of its time or, if
 * that has passed, is reported missed; nothing rings twice.
 *
 * Google's docs say Wear OS does not honour full-screen intents, and Android restricts activity
 * launches from the background. Both routes are tried anyway: the notification carries a
 * full-screen request and the service starts the activity directly. On the Galaxy Watch5 (One UI 8
 * Watch) the full-screen request is what opens the screen; the overlay grant is not needed there.
 * Where the screen does not open, the user taps the notification, or grants the overlay
 * permission over adb (see README).
 */
class AlarmRingService : Service(), RingOutput {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val ringer by lazy { Ringer(this, scope) }

    /** Events handed to the coordinator whose decision has not come back yet. Main thread only. */
    private var inFlight = 0
    private var sounding: AttemptKey? = null
    private var shown: AttemptKey? = null
    private val timeouts = HashMap<AttemptKey, Job>()
    private val known = HashMap<String, Alarm>()
    private var wakeLock: PowerManager.WakeLock? = null
    private val stop = RingServiceStop()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        appGraph.coordinator.attach(this)
        // A new service holds no output. If a process that died left a ring behind, this resumes
        // it or reports it missed before anything else is decided; otherwise it changes nothing.
        submit { RingEvent.ServiceRestarted(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stop.started(startId)
        val key = RingUri.parse(intent?.dataString)
        when (intent?.action) {
            ACTION_START -> {
                // Every startForegroundService() must be answered by startForeground() within seconds.
                enterForeground()
                if (key != null) submit { RingEvent.Due(key, it) } else stopIfIdle()
            }
            ACTION_RESUME -> enterForeground()
            ACTION_DISMISS -> if (key != null) submit { RingEvent.UserDismiss(key, it) }
            ACTION_SNOOZE -> if (key != null) {
                // The alarm's own snooze length, or the app's default, as before.
                val graph = appGraph
                val minutes: suspend () -> Int = {
                    graph.repository.byUuid(key.alarmUuid)?.let(graph.settings::effectiveSnoozeMinutes) ?: graph.settings.snoozeMinutes.value
                }
                submit(minutes) { m, now -> RingEvent.UserSnooze(key, m, now) }
            }
            // A sticky restart after the process died: onCreate has already asked what to resume.
            else -> Unit
        }
        // A stop refused for this command was left to it: one that hands nothing over stops here.
        stopIfIdle()
        return START_STICKY
    }

    private fun submit(event: (now: Long) -> RingEvent) = submit(prepare = { }) { _, now -> event(now) }

    /** Hands one event to the coordinator; [prepare] reads what the event needs first. */
    private fun <T> submit(prepare: suspend () -> T, event: (T, Long) -> RingEvent) {
        inFlight++
        scope.launch {
            try {
                val value = prepare()
                appGraph.coordinator.dispatch { now -> event(value, now) }
            } catch (e: Exception) {
                Log.e(TAG, "Ringing decision failed", e)
            } finally {
                inFlight--
                stopIfIdle()
            }
        }
    }

    /**
     * Called by the coordinator while it holds its lock, on any thread: carried out in order on the
     * main thread, except a "missed" report, which is posted at once.
     */
    override fun deliver(step: RingStep, alarms: Map<String, Alarm>) {
        // A "missed" report needs no output and no state of this service, so it is posted here, as
        // the decision is handed over: queued behind the service's own steps it could be dropped
        // by a service that is already stopping (seen for a late delivery, which starts nothing).
        for (effect in step.effects) {
            if (effect is RingEffect.PostMissed) {
                Log.i(TAG, "Missed ${effect.key}")
                alarms[effect.key.alarmUuid]?.let(::postMissed)
            }
        }
        main.post { apply(step, alarms) }
    }

    private fun apply(step: RingStep, alarms: Map<String, Alarm>) {
        if (stop.stopping) return
        known.putAll(alarms)
        for (effect in step.effects) {
            when (effect) {
                is RingEffect.StartOutput -> startOutput(effect.key)
                is RingEffect.StopOutput -> if (sounding == effect.key) {
                    ringer.stop()
                    releaseWakeLocks()
                    sounding = null
                }
                is RingEffect.ShowNotification -> known[effect.key.alarmUuid]?.let { alarm ->
                    shown = effect.key
                    showRing(effect.key, alarm)
                }
                is RingEffect.CancelNotification -> if (shown == effect.key) shown = null
                is RingEffect.OpenScreen -> tryOpenRingingScreen(effect.key)
                // The ringing screen follows RingingState (Publish) and closes when its attempt is no longer active.
                is RingEffect.CloseScreen -> Unit
                is RingEffect.ScheduleTimeout -> {
                    timeouts.remove(effect.key)?.cancel()
                    val key = effect.key
                    timeouts[key] = scope.launch {
                        delay((effect.at - System.currentTimeMillis()).coerceAtLeast(0))
                        submit { RingEvent.Timeout(key, it) }
                    }
                }
                is RingEffect.CancelTimeout -> timeouts.remove(effect.key)?.cancel()
                // Posted on delivery (see deliver).
                is RingEffect.PostMissed -> Unit
                is RingEffect.Publish ->
                    RingingState.set(effect.active?.let { key -> known[key.alarmUuid]?.let { Ringing(key, it) } }, effect.queued)
                RingEffect.StopService -> stopIfIdle()
                else -> Unit
            }
        }
    }

    private fun startOutput(key: AttemptKey) {
        val alarm = known[key.alarmUuid] ?: return
        acquireWakeLocks(indefinite = alarm.ringUntilDismissed)
        // The receiver kept the watch awake until here; the ring's own lock does from now on.
        RingHandoff.of(this).release()
        // An alarm with neither vibration nor sound would be useless, so vibrate at least.
        ringer.start(vibrate = alarm.vibrate || !alarm.sound, sound = alarm.sound)
        sounding = key
        Log.i(TAG, "Ringing $key")
    }

    /**
     * Stops the service once nothing is due and no decision is on its way. What is due is read
     * from the database under the coordinator's lock, so a decision being made right now is seen.
     * A start Android has issued but this thread has not yet taken keeps it up ([RingServiceStop]);
     * nothing is released until Android has agreed to the stop.
     */
    private fun stopIfIdle() {
        if (inFlight > 0 || stop.stopping) return
        scope.launch {
            val due = try {
                appGraph.coordinator.hasAttempts()
            } catch (e: Exception) {
                true
            }
            if (!stop.tryStop(idle = !due && inFlight == 0, stopSelfResult = ::stopSelfResult)) return@launch
            RingingState.set(null, 0)
            ringer.stop()
            releaseWakeLocks()
            // Nothing is due: a delivery that started no ring lets the watch sleep again.
            RingHandoff.of(this@AlarmRingService).release()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun enterForeground() {
        val key = shown
        val alarm = key?.let { known[it.alarmUuid] }
        startForegroundSafely(if (key != null && alarm != null) buildNotification(key, alarm) else placeholderNotification())
    }

    /**
     * Shows the ringing notification of [key], and posts it again while it is not what the system
     * shows: Android drops an update of a notification that comes too fast after the app's others
     * (it logs "Shedding events"), and the update from the placeholder is exactly that when one ring
     * follows another, which would leave "Alarm / Loading..." with no Dismiss or Snooze.
     */
    private fun showRing(key: AttemptKey, alarm: Alarm) {
        startForegroundSafely(buildNotification(key, alarm))
        scope.launch {
            repeat(RESHOW_TRIES) {
                delay(RESHOW_MILLIS)
                if (stop.stopping || shown != key || showing(key)) return@launch
                Log.w(TAG, "The ringing notification of $key was not shown; posting it again")
                startForegroundSafely(buildNotification(key, alarm))
            }
        }
    }

    private fun showing(key: AttemptKey): Boolean =
        notificationManager().activeNotifications.any {
            it.id == NOTIFICATION_ID && it.notification.extras.getString(EXTRA_ATTEMPT) == key.uri().toString()
        }

    private fun startForegroundSafely(notification: Notification) {
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } catch (e: Exception) {
            Log.w(TAG, "systemExempted foreground type refused, trying mediaPlayback", e)
            try {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } catch (e2: Exception) {
                Log.e(TAG, "Could not enter foreground; ringing anyway", e2)
            }
        }
    }

    // NEW_TASK is required when starting an activity from a service; the activity is excluded from recents.
    @SuppressLint("WearRecents")
    private fun tryOpenRingingScreen(key: AttemptKey) {
        // NO_USER_ACTION: this launch is not the user leaving whatever is on screen, so it must not
        // trigger onUserLeaveHint (which the ringing screen itself treats as a Home-button press).
        val intent = Intent(this, AlarmRingActivity::class.java)
            .setData(key.uri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        // The system may silently block this while the app is in the background; see the class comment.
        runCatching { startActivity(intent) }.onFailure { Log.w(TAG, "Could not open ringing screen", it) }
    }

    private fun placeholderNotification(): Notification =
        Notification.Builder(this, BigAlarmApp.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Alarm")
            .setContentText("Loading...")
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    /** The notification of attempt [key]: its buttons name that attempt, so a late tap cannot act on another. */
    private fun buildNotification(key: AttemptKey, alarm: Alarm): Notification {
        val settings = appGraph.settings
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, AlarmRingActivity::class.java).setData(key.uri()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // The buttons the watch shows for these actions are drawn by the watch. All an app supplies
        // is an icon and a label, so the accent colour is requested on both.
        val icon = Icon.createWithResource(this, R.drawable.ic_notification).setTint(Brand.YELLOW_ARGB)
        return Notification.Builder(this, BigAlarmApp.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(settings.displayName(alarm))
            .setContentText(Format.time(alarm.hour, alarm.minute, DateFormat.is24HourFormat(this)))
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // The notification panel is drawn by the watch, not by this app, so colour is a request:
            // setColor gives the accent, and setColorized asks for it as the card's background,
            // which Android permits for an ongoing foreground-service notification like this one.
            .setColor(Brand.YELLOW_ARGB)
            .setColorized(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(Notification.Action.Builder(icon, accented("Dismiss"), commandIntent(this, ACTION_DISMISS, key)).build())
            .addAction(
                Notification.Action.Builder(
                    icon,
                    accented("Snooze ${settings.effectiveSnoozeMinutes(alarm)} min"),
                    commandIntent(this, ACTION_SNOOZE, key),
                ).build(),
            )
            .addExtras(Bundle().apply { putString(EXTRA_ATTEMPT, key.uri().toString()) })
            .build()
    }

    /** [text] with the accent colour requested for it. The watch's notification UI may ignore the colour. */
    private fun accented(text: String): CharSequence =
        SpannableString(text).apply {
            setSpan(ForegroundColorSpan(Brand.YELLOW_ARGB), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun postMissed(alarm: Alarm) {
        val notification = Notification.Builder(this, BigAlarmApp.CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Missed: ${appGraph.settings.displayName(alarm)}")
            .setContentText(Format.time(alarm.hour, alarm.minute, DateFormat.is24HourFormat(this)))
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setAutoCancel(true)
            .build()
        notificationManager().notify(MISSED_NOTIFICATION_BASE + alarm.id.toInt(), notification)
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLocks(indefinite: Boolean) {
        releaseWakeLocks()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BigAlarm:ring").apply {
            acquire(if (indefinite) INDEFINITE_RING_MILLIS else MAX_RING_MILLIS)
        }
        // Deprecated but still the only way for an app to turn the screen on from a service.
        runCatching {
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "BigAlarm:screen",
            ).acquire(SCREEN_ON_MILLIS)
        }
    }

    private fun releaseWakeLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    override fun onDestroy() {
        appGraph.coordinator.detach(this)
        timeouts.values.forEach { it.cancel() }
        timeouts.clear()
        ringer.stop()
        releaseWakeLocks()
        sounding = null
        RingingState.set(null, 0)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.akvalentine.bigalarm.action.START_RINGING"
        const val ACTION_DISMISS = "com.akvalentine.bigalarm.action.DISMISS"
        const val ACTION_SNOOZE = "com.akvalentine.bigalarm.action.SNOOZE"
        /** Start (or keep) the service to resume a ring a process that died left behind. */
        const val ACTION_RESUME = "com.akvalentine.bigalarm.action.RESUME_RINGING"

        private const val TAG = "AlarmRingService"
        private const val NOTIFICATION_ID = 1

        /** The attempt a ringing notification is for, so the service can tell it is the one shown. */
        private const val EXTRA_ATTEMPT = "com.akvalentine.bigalarm.extra.ATTEMPT"
        private const val RESHOW_TRIES = 5
        private const val RESHOW_MILLIS = 1_000L
        private const val MISSED_NOTIFICATION_BASE = 1000
        private const val MAX_RING_MILLIS = 61 * 60_000L
        /** Safety cap for "ring until dismissed" so a forgotten watch does not hold the CPU for days. */
        private const val INDEFINITE_RING_MILLIS = 12 * 60 * 60_000L
        private const val SCREEN_ON_MILLIS = 15_000L

        /** The intent that hands a due attempt [key] to the service; explicit, with the key as its data. */
        fun startIntent(context: Context, key: AttemptKey): Intent =
            Intent(context, AlarmRingService::class.java).setAction(ACTION_START).setData(key.uri())

        /**
         * The command [action] (Dismiss or Snooze) for attempt [key]. The one path for every source:
         * the notification's buttons, the ringing screen, the physical buttons and voice. Explicit,
         * immutable, and distinct per attempt by its data.
         */
        fun commandIntent(context: Context, action: String, key: AttemptKey): PendingIntent =
            PendingIntent.getService(
                context,
                0,
                Intent(context, AlarmRingService::class.java).setAction(action).setData(key.uri()),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        fun dismiss(context: Context, key: AttemptKey) = command(context, ACTION_DISMISS, key)

        fun snooze(context: Context, key: AttemptKey) = command(context, ACTION_SNOOZE, key)

        private fun command(context: Context, action: String, key: AttemptKey) {
            context.startService(Intent(context, AlarmRingService::class.java).setAction(action).setData(key.uri()))
        }

        /** Starts the service to resume or report a ring left behind; harmless if it is running. */
        fun resume(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, AlarmRingService::class.java).setAction(ACTION_RESUME))
            }.onFailure { Log.w(TAG, "Could not start the ringing service to resume", it) }
        }
    }
}
