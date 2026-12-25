package com.akvalentine.bigalarm.phone

import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.akvalentine.bigalarm.phone.ui.PhoneAppContent
import com.akvalentine.bigalarm.phone.ui.PhoneTheme

/**
 * The phone app's one activity: the alarm list, the editor and settings (plan milestone 4, part
 * A). It reads and writes the phone's own alarms through the shared write path and registers
 * nothing with the system, so nothing here rings; the list says so.
 */
class MainActivity : ComponentActivity() {

    /** The phone's 12/24-hour setting; read again on every resume, since changing it does not recreate the activity. */
    private var is24h by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        is24h = DateFormat.is24HourFormat(this)
        val graph = phoneGraph
        setContent {
            PhoneTheme(graph.settings, is24h) {
                PhoneAppContent(graph)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        is24h = DateFormat.is24HourFormat(this)
    }
}
