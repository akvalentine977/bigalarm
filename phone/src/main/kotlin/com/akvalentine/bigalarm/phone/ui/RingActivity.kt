package com.akvalentine.bigalarm.phone.ui

import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.phone.alarm.PhoneRingService
import com.akvalentine.bigalarm.phone.alarm.PhoneRingingState
import com.akvalentine.bigalarm.phone.phoneGraph

/**
 * The phone's ringing screen, shown over the lock screen (showWhenLocked, turnScreenOn) when the
 * ringing notification's full-screen request opens it, or when the owner taps the notification or
 * the list's "Ringing now". It shows the attempt that rings now ([PhoneRingingState.active]) and its
 * two buttons send that attempt's key to the ringing service, the same command as the
 * notification's buttons; a command for an attempt that is over is ignored there.
 *
 * Leaving the screen (Back, Home) does nothing to the ring: it goes on, with its notification,
 * until Dismiss, Snooze or its time runs out. (The watch snoozes on its buttons; a phone's Back and
 * Home are too easily pressed by accident.) The screen closes itself when its ring is over.
 */
class RingActivity : ComponentActivity() {

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val graph = phoneGraph
        val is24h = DateFormat.is24HourFormat(this)
        setContent {
            PhoneTheme(graph.settings, is24h) {
                val ringing by PhoneRingingState.active.collectAsState()
                val queued by PhoneRingingState.queued.collectAsState()
                val defaultSnooze by graph.settings.snoozeMinutes.collectAsState()
                val active = ringing
                if (active == null) {
                    // Opened after the ring was over (or dismissed from the notification meanwhile).
                    LaunchedEffect(Unit) { finish() }
                } else {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        RingScreen(
                            name = graph.settings.displayName(active.alarm),
                            time = Format.time(active.alarm.hour, active.alarm.minute, is24h),
                            snoozeMinutes = active.alarm.snoozeMinutes ?: defaultSnooze,
                            queued = queued,
                            onDismiss = { PhoneRingService.dismiss(this@RingActivity, active.key) },
                            onSnooze = { PhoneRingService.snooze(this@RingActivity, active.key) },
                        )
                    }
                }
            }
        }
    }
}
