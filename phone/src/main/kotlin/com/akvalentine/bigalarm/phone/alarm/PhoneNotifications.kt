package com.akvalentine.bigalarm.phone.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/**
 * The phone's notification channels. Their ids are the phone's own ("phone_ringing",
 * "phone_missed"; the watch's are "ringing" and "missed"), so a channel setting on one device can
 * never be mistaken for the other's.
 *
 * The ringing channel is high importance (so its notification pops up and its full-screen request
 * is honoured) and silent itself: the ringing service plays the alarm's own sound and vibration.
 * It asks for nothing about Do Not Disturb: the notification's alarm category and the alarm audio
 * usage are what Android's Do Not Disturb rules look at; no bypass is requested or promised.
 */
object PhoneNotifications {
    const val CHANNEL_RINGING = "phone_ringing"
    const val CHANNEL_MISSED = "phone_missed"

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val ringing = NotificationChannel(CHANNEL_RINGING, "Ringing alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while an alarm rings, with Dismiss and Snooze"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val missed = NotificationChannel(CHANNEL_MISSED, "Missed alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "An alarm rang until its time ran out and nobody answered"
        }
        manager.createNotificationChannel(ringing)
        manager.createNotificationChannel(missed)
    }
}
