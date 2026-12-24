package com.akvalentine.bigalarm.phone

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The phone app's only screen for now: it says the phone app is not built yet. It reads and
 * writes no alarms and schedules nothing; the watch app is unaffected by it.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = YELLOW, background = Color.Black, surface = Color.Black)) {
                PlaceholderScreen()
            }
        }
    }
}

/** Yellow on black, as on the watch. */
private val YELLOW = Color(0xFFF5F540)

@Composable
fun PlaceholderScreen() {
    Scaffold(containerColor = Color.Black) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.placeholder_title), style = MaterialTheme.typography.headlineLarge, color = YELLOW)
            Text(stringResource(R.string.placeholder_body), style = MaterialTheme.typography.bodyLarge, color = Color.White)
        }
    }
}
