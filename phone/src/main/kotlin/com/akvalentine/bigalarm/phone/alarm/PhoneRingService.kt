package com.akvalentine.bigalarm.phone.alarm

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
import android.text.format.DateFormat
import android.util.Log
import com.akvalentine.bigalarm.alarm.RingHandoff
import com.akvalentine.bigalarm.alarm.RingOutput
import com.akvalentine.bigalarm.alarm.RingServiceStop
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Brand
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingStep
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.phone.MainActivity
import com.akvalentine.bigalarm.phone.R
import com.akvalentine.bigalarm.phone.phoneGraph
import com.akvalentine.bigalarm.phone.ui.RingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The phone's ringing service: a foreground service that makes an alarm ring (sound and vibration
 * as the alarm says, a wake lock, a notification on the alarm channel with Dismiss and Snooze for
 * that ring's key, and a full-screen request that opens [RingActivity] over the lock screen).
 *
 * It decides nothing itself, exactly as the watch's: every intent it gets is one event for the
 * shared [com.akvalentine.bigalarm.alarm.RingCoordinator] (a ring that is due, Dismiss or Snooze
 * naming one attempt's key, a restart), and every decision comes back as effects, carried out on
 * the main thread in the order they were decided. Two alarms in the same minute are two attempts:
 * the second waits, and each action names its attempt, so a stop for one never stops the other.
 * What rings and waits is in the database, so when the system restarts this service after its
 * process died (it is sticky), the ring that was active resumes for the rest of its time or, past
 * it, is reported missed; nothing rings twice.
 *
 * Unlike the watch's, it never starts an activity itself (no background activity launch, no overlay
 * grant): the ringing screen opens only through the notification's full-screen request, which
 * Android honours over the lock screen when the app may use full-screen intents; otherwise, and
 * whenever the phone is in use, the notification shows as a heads-up with Dismiss and Snooze.
 *
 * Foreground-service type: systemExempted, which Android allows to apps holding USE_EXACT_ALARM
 * for exactly this (continuing an alarm in the background, haptics-only included), needs only
 * FOREGROUND_SERVICE_SYSTEM_EXEMPTED, and may be started from the boot broadcast. No other type.
 * Both notifications are local-only, so they are not mirrored to the watch as extra cards.
 */
class PhoneRingService : Service(), RingOutput {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val ringer by lazy { PhoneRinger(this, scope) }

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
        phoneGraph.coordinator.attach(this)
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
                // The alarm's own snooze length, or the app's default.
                val graph = phoneGraph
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
                phoneGraph.coordinator.dispatch { now -> event(value, now) }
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
                    releaseWakeLock()
                    sounding = null
                }
                is RingEffect.ShowNotification -> known[effect.key.alarmUuid]?.let { alarm ->
                    shown = effect.key
                    showRing(effect.key, alarm)
                }
                is RingEffect.CancelNotification -> if (shown == effect.key) shown = null
                // The full-screen request of the notification just posted opens the screen; nothing to start here.
                is RingEffect.OpenScreen -> Unit
                // The ringing screen follows PhoneRingingState (Publish) and closes when its attempt is no longer active.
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
                    PhoneRingingState.set(effect.active?.let { key -> known[key.alarmUuid]?.let { Ringing(key, it) } }, effect.queued)
                RingEffect.StopService -> stopIfIdle()
                else -> Unit
            }
        }
    }

    private fun startOutput(key: AttemptKey) {
        val alarm = known[key.alarmUuid] ?: return
        acquireWakeLock(indefinite = alarm.ringUntilDismissed)
        // The receiver kept the phone awake until here; the ring's own lock does from now on.
        RingHandoff.of(this).release()
        // An alarm with neither vibration nor sound would be useless, so it vibrates at least (as on the watch).
        ringer.start(vibrate = alarm.vibrate || !alarm.sound, sound = alarm.sound)
        sounding = key
        Log.i(TAG, "Ringing $key")
    }

    /**
     * Stops the service once nothing is due and no decision is on its way. What is due is read
     * from the database under the coordinator's lock, so a decision being made right now is seen.
     */
    private fun stopIfIdle() {
        if (inFlight > 0 || stop.stopping) return
        scope.launch {
            val due = try {
                phoneGraph.coordinator.hasAttempts()
            } catch (e: Exception) {
                true
            }
            // A start Android has issued but this thread has not yet taken keeps the service up
            // (RingServiceStop); nothing is released until Android has agreed to the stop.
            if (!stop.tryStop(idle = !due && inFlight == 0, stopSelfResult = ::stopSelfResult)) return@launch
            PhoneRingingState.set(null, 0)
            ringer.stop()
            releaseWakeLock()
            // Nothing is due: a delivery that started no ring lets the phone sleep again.
            RingHandoff.of(this@PhoneRingService).release()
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
     * follows another, which would leave "Starting..." with no buttons and no full-screen request.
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
        getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.id == NOTIFICATION_ID && it.notification.extras.getString(EXTRA_ATTEMPT) == key.uri().toString()
        }

    private fun startForegroundSafely(notification: Notification) {
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } catch (e: Exception) {
            // Not expected while USE_EXACT_ALARM is held; the ring still sounds, the notification may not show.
            Log.e(TAG, "Could not enter the foreground as systemExempted; ringing anyway", e)
        }
    }

    private fun placeholderNotification(): Notification =
        Notification.Builder(this, PhoneNotifications.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Alarm")
            .setContentText("Starting...")
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setLocalOnly(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    /** The notification of attempt [key]: its buttons and its full-screen request name that attempt. */
    private fun buildNotification(key: AttemptKey, alarm: Alarm): Notification {
        val settings = phoneGraph.settings
        val screen = PendingIntent.getActivity(
            this,
            0,
            Intent(this, RingActivity::class.java).setData(key.uri()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        return Notification.Builder(this, PhoneNotifications.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(settings.displayName(alarm))
            .setContentText(Format.time(alarm.hour, alarm.minute, DateFormat.is24HourFormat(this)))
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(Brand.YELLOW_ARGB)
            .setColorized(true)
            // Not mirrored to the watch: it rings there on its own, if it has the alarm.
            .setLocalOnly(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .addAction(Notification.Action.Builder(icon, "Dismiss", commandIntent(this, ACTION_DISMISS, key)).build())
            .addAction(Notification.Action.Builder(icon, "Snooze ${settings.effectiveSnoozeMinutes(alarm)} min", commandIntent(this, ACTION_SNOOZE, key)).build())
            .addExtras(Bundle().apply { putString(EXTRA_ATTEMPT, key.uri().toString()) })
            .build()
    }

    private fun postMissed(alarm: Alarm) {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, PhoneNotifications.CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Missed: ${phoneGraph.settings.displayName(alarm)}")
            .setContentText(Format.time(alarm.hour, alarm.minute, DateFormat.is24HourFormat(this)))
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setLocalOnly(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(MISSED_NOTIFICATION_BASE + alarm.id.toInt(), notification)
    }

    private fun acquireWakeLock(indefinite: Boolean) {
        releaseWakeLock()
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BigAlarm:ring").apply {
            acquire(if (indefinite) INDEFINITE_RING_MILLIS else MAX_RING_MILLIS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        phoneGraph.coordinator.detach(this)
        timeouts.values.forEach { it.cancel() }
        timeouts.clear()
        ringer.stop()
        releaseWakeLock()
        sounding = null
        PhoneRingingState.set(null, 0)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.akvalentine.bigalarm.phone.action.START_RINGING"
        const val ACTION_DISMISS = "com.akvalentine.bigalarm.phone.action.DISMISS"
        const val ACTION_SNOOZE = "com.akvalentine.bigalarm.phone.action.SNOOZE"

        /** Start (or keep) the service to resume a ring a process that died left behind. */
        const val ACTION_RESUME = "com.akvalentine.bigalarm.phone.action.RESUME_RINGING"

        private const val TAG = "PhoneRingService"
        private const val NOTIFICATION_ID = 1

        /** The attempt a ringing notification is for, so the service can tell it is the one shown. */
        private const val EXTRA_ATTEMPT = "com.akvalentine.bigalarm.phone.extra.ATTEMPT"
        private const val RESHOW_TRIES = 5
        private const val RESHOW_MILLIS = 1_000L
        private const val MISSED_NOTIFICATION_BASE = 1000
        private const val MAX_RING_MILLIS = 61 * 60_000L

        /** Safety cap for "ring until dismissed", so a forgotten phone does not hold the CPU for days. */
        private const val INDEFINITE_RING_MILLIS = 12 * 60 * 60_000L

        /** The intent that hands a due attempt [key] to the service; explicit, with the key as its data. */
        fun startIntent(context: Context, key: AttemptKey): Intent =
            Intent(context, PhoneRingService::class.java).setAction(ACTION_START).setData(key.uri())

        /**
         * The command [action] (Dismiss or Snooze) for attempt [key]: the one path for the
         * notification's buttons and the ringing screen. Explicit, immutable, distinct per attempt.
         */
        fun commandIntent(context: Context, action: String, key: AttemptKey): PendingIntent =
            PendingIntent.getService(
                context,
                0,
                Intent(context, PhoneRingService::class.java).setAction(action).setData(key.uri()),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        fun dismiss(context: Context, key: AttemptKey) = command(context, ACTION_DISMISS, key)

        fun snooze(context: Context, key: AttemptKey) = command(context, ACTION_SNOOZE, key)

        private fun command(context: Context, action: String, key: AttemptKey) {
            context.startService(Intent(context, PhoneRingService::class.java).setAction(action).setData(key.uri()))
        }

        /** Starts the service to resume or report a ring left behind; harmless if it is running. */
        fun resume(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, PhoneRingService::class.java).setAction(ACTION_RESUME))
            }.onFailure { Log.w(TAG, "Could not start the ringing service to resume", it) }
        }
    }
}
