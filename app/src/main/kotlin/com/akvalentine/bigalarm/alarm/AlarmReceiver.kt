package com.akvalentine.bigalarm.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.akvalentine.bigalarm.BigAlarmApp
import com.akvalentine.bigalarm.R
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Brand
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.ui.AlarmRingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Entry point for AlarmManager (ACTION_FIRE) and for system events after which every alarm must be
 * re-registered: reboot, clock or time-zone change, app update.
 *
 * A ring arrives with its attempt's key in the intent's data ([RingUri]); the key goes to the
 * ringing service unchanged, which decides whether it still rings. A registration of the releases
 * before schema version 3 (no data, only the row id) can arrive only in the moments after an
 * update; it is matched to the attempt that is due by the schedule ([RingCoordinator.legacyAttempt]).
 * After a reschedule a ring that a dead process left behind is resumed or reported missed by the
 * ringing service.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FIRE -> {
                val key = RingUri.parse(intent.dataString)
                if (key != null) {
                    fire(context, key)
                } else {
                    fireLegacy(context, intent.getLongExtra(EXTRA_ALARM_ID, -1L))
                }
            }

            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> rescheduleAll(context)
        }
    }

    private fun fire(context: Context, key: AttemptKey) {
        Log.i(TAG, "Due: $key")
        // The system keeps the watch awake only until this returns; the service starts after that.
        val handoff = RingHandoff.of(context)
        handoff.hold()
        try {
            // Allowed from the background because this broadcast comes from an exact alarm.
            context.startForegroundService(AlarmRingService.startIntent(context, key))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start ringing service, posting plain notification", e)
            postFallbackNotification(context, key)
            handoff.release()
        }
    }

    private fun fireLegacy(context: Context, alarmId: Long) {
        if (alarmId < 0) return
        val pending = goAsync()
        scope.launch {
            try {
                val key = context.appGraph.coordinator.legacyAttempt(alarmId)
                Log.i(TAG, "Registration of an earlier release for alarm $alarmId: ${key ?: "nothing due"}")
                if (key != null) fire(context, key) else context.appGraph.scheduler.rescheduleAll()
            } catch (e: Exception) {
                Log.e(TAG, "Earlier release's registration not handled", e)
            } finally {
                pending.finish()
            }
        }
    }

    /** Last resort if the foreground service cannot be started: at least surface a notification. */
    private fun postFallbackNotification(context: Context, key: AttemptKey) {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, AlarmRingActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, BigAlarmApp.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Alarm")
            .setContentText("Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(FALLBACK_NOTIFICATION_BASE + Math.floorMod(key.hashCode(), 1000), notification)
    }

    private fun rescheduleAll(context: Context) {
        val pending = goAsync()
        scope.launch {
            try {
                val graph = context.appGraph
                graph.scheduler.rescheduleAll()
                // A ring a process that died left behind: the service resumes it or reports it missed.
                // Boot and an app update may start a foreground service from the background.
                if (graph.coordinator.hasAttempts()) AlarmRingService.resume(context)
            } catch (e: Exception) {
                Log.e(TAG, "Reschedule failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.akvalentine.bigalarm.action.FIRE"
        const val EXTRA_ALARM_ID = "alarm_id"
        private const val TAG = "AlarmReceiver"
        private const val FALLBACK_NOTIFICATION_BASE = 3000
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
