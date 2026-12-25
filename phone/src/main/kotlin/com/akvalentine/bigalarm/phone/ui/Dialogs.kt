package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.phone.logic.CivilDates

/**
 * Picks a calendar day. The Material date picker works in UTC millis; [CivilDates] turns them into
 * the civil day ([java.time.LocalDate.toEpochDay]) both ways, never through the phone's zone, so
 * the day tapped is the day stored west and east of UTC.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CivilDateDialog(epochDay: Long, title: String, onPicked: (Long) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = CivilDates.toPickerMillis(epochDay))
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { state.selectedDateMillis?.let { onPicked(CivilDates.fromPickerMillis(it)) } ?: onDismiss() },
                modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DIALOG_CONFIRM),
            ) { Text("OK") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DIALOG_CANCEL)) { Text("Cancel") }
        },
    ) {
        DatePicker(state = state, title = { Text(title, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 16.dp)) })
    }
}

/** Picks an hour and minute, on the dial or by typing, in the phone's 12/24-hour format. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(hour: Int, minute: Int, is24h: Boolean, onPicked: (hour: Int, minute: Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = is24h)
    var typing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Time") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (typing) TimeInput(state = state) else TimePicker(state = state)
                OutlinedButton(
                    onClick = { typing = !typing },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.TIME_MODE),
                ) { Text(if (typing) "Use the dial" else "Type the time") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onPicked(state.hour, state.minute) },
                modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DIALOG_CONFIRM),
            ) { Text("OK") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DIALOG_CANCEL)) { Text("Cancel") }
        },
    )
}

/** A dialog that asks for one of several [choices]; dismissing it chooses none of them. */
@Composable
fun ChoiceDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    choices: List<DialogChoice>,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Yellow, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(body, style = MaterialTheme.typography.bodyLarge, color = Color.White)
                for (choice in choices) {
                    if (choice.primary) {
                        Button(
                            onClick = choice.onClick,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(choice.tag),
                        ) { Text(choice.label) }
                    } else {
                        OutlinedButton(
                            onClick = choice.onClick,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(choice.tag),
                        ) { Text(choice.label) }
                    }
                }
            }
        },
        // Every choice is in the body, where it scrolls with the text at large font sizes.
        confirmButton = {},
    )
}

data class DialogChoice(val label: String, val tag: String, val primary: Boolean = false, val onClick: () -> Unit)
