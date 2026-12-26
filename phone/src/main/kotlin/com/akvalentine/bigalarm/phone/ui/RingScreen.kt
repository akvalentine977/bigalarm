package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * What the ringing screen shows ([RingActivity]): the time, the alarm's [name] as large as the
 * owner's text size makes it, yellow on black, and two large buttons, Dismiss above Snooze, each
 * the full width of the screen. [queued] rings wait behind this one. It scrolls, so the largest
 * text size never pushes the buttons off the screen.
 */
@Composable
fun RingScreen(name: String, time: String, snoozeMinutes: Int, queued: Int, onDismiss: () -> Unit, onSnooze: () -> Unit) {
    val nameSize = NameText.ringSize()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            time,
            modifier = Modifier.testTag(Tags.RING_TIME),
            fontSize = 56.sp,
            lineHeight = 64.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Text(
            name,
            modifier = Modifier.fillMaxWidth().semantics { heading() }.testTag(Tags.RING_NAME),
            fontSize = nameSize,
            lineHeight = nameSize * 1.15f,
            fontWeight = FontWeight.Bold,
            color = Yellow,
            textAlign = TextAlign.Center,
        )
        if (queued > 0) {
            Text("+$queued more waiting", fontSize = 22.sp, color = Color.White, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp).testTag(Tags.RING_DISMISS),
            colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Color.Black),
        ) { Text("Dismiss", fontSize = 36.sp, fontWeight = FontWeight.Bold) }
        OutlinedButton(
            onClick = onSnooze,
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).testTag(Tags.RING_SNOOZE),
            border = BorderStroke(3.dp, Yellow),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Yellow),
        ) { Text("Snooze $snoozeMinutes min", fontSize = 28.sp, fontWeight = FontWeight.Bold) }
    }
}
