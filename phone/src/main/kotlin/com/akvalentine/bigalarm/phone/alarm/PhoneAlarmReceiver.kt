package com.akvalentine.bigalarm.phone.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.akvalentine.bigalarm.alarm.RingHandoff
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Brand
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.phone.MainActivity
import com.akvalentine.bigalarm.phone.R
import com.akvalentine.bigalarm.phone.logic.ReceiverRules
import com.akvalentine.bigalarm.phone.logic.ReceiverRules.Reaction
import com.akvalentine.bigalarm.phone.phoneGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The phone's entry point for AlarmManager and for the system events after which every alarm is
 * registered again ([ReceiverRules]): a reboot (after the first unlock: the app is not direct-boot
 * aware), a clock or time-zone change, an update of the app.
 *
 * A due registration arrives with its attempt's key in the intent's data ([RingUri]); the key goes
 * to the ringing service unchanged, which has the shared rules decide whether it still rings. After
 * a reconcile, a ring that a process that died left behind is resumed or reported missed by the
 * ringing service.
 */
class PhoneAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (ReceiverRules.of(intent.action)) {
            Reaction.RING -> RingUri.parse(intent.dataString)?.let { ring(context, it) }
            Reaction.RESCHEDULE -> reconcile(context, intent.action)
            Reaction.IGNORE -> Unit
        }
    }

    private fun ring(context: Context, key: AttemptKey) {
        Log.i(TAG, "Due: $key")
        // The system keeps the phone awake only until this returns; the service starts after that.
        val handoff = RingHandoff.of(context)
        handoff.hold()
        try {
            // Allowed from the background: this broadcast comes from an exact alarm clock.
            context.startForegroundService(PhoneRingService.startIntent(context, key))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the ringing service, posting a plain notification", e)
            postFallbackNotification(context, key)
            handoff.release()
        }
    }

    private fun reconcile(context: Context, action: String?) {
        // Null when called outside a broadcast (a test calls onReceive directly).
        val pending: PendingResult? = goAsync()
        scope.launch {
            try {
                val graph = context.phoneGraph
                graph.scheduler.rescheduleAll()
                Log.i(TAG, "Registrations reconciled after $action")
                // A ring a process that died left behind: the service resumes it or reports it missed.
                if (graph.coordinator.hasAttempts()) PhoneRingService.resume(context)
            } catch (e: Exception) {
                Log.e(TAG, "Reconcile after $action failed", e)
            } finally {
                pending?.finish()
            }
        }
    }

    /** Last resort if the foreground service cannot be started: at least a notification that opens the app. */
    private fun postFallbackNotification(context: Context, key: AttemptKey) {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, PhoneNotifications.CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Alarm")
            .setContentText("Tap to open Big Alarm")
            .setCategory(Notification.CATEGORY_ALARM)
            .setColor(Brand.YELLOW_ARGB)
            .setLocalOnly(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify(FALLBACK_NOTIFICATION_BASE + Math.floorMod(key.hashCode(), 1000), notification)
    }

    companion object {
        const val EXTRA_ALARM_ID = "alarm_id"
        private const val TAG = "PhoneAlarmReceiver"
        private const val FALLBACK_NOTIFICATION_BASE = 3000
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
