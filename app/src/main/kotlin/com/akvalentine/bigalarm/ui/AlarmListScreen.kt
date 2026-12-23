package com.akvalentine.bigalarm.ui

import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SplitSwitchButton
import androidx.wear.compose.material3.Text
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.RingingState
import com.akvalentine.bigalarm.alarm.WriteResult
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.launch

/**
 * The alarm list. Switching on a one-off whose date has passed is refused: nothing is written, the
 * switch stays off and that row says why, and tapping it opens [onEditDate] for that alarm.
 * [repository] and [actions] are parameters so instrumented tests can supply their own.
 */
@Composable
fun AlarmListScreen(
    onAdd: () -> Unit,
    onEdit: (Long) -> Unit,
    onEditDate: (Long) -> Unit,
    onSettings: () -> Unit,
    repository: AlarmRepository = LocalContext.current.appGraph.repository,
    actions: AlarmActions = LocalContext.current.appGraph.actions,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alarms by remember(repository) { repository.observeAll() }.collectAsState(initial = emptyList())
    // The alarm whose switch-on was last refused for a past date, if any.
    var refusedId by remember { mutableStateOf<Long?>(null) }
    val ringing by RingingState.current.collectAsState()
    val is24h = remember { DateFormat.is24HourFormat(context) }
    val listState = rememberTransformingLazyColumnState()

    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(onClick = onAdd) { Text("+ New alarm", fontSize = 18.sp) }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item { ListHeader { Text("Alarms") } }

            ringing?.let { active ->
                item {
                    Button(
                        onClick = { context.startActivity(Intent(context, AlarmRingActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Ringing: ${alarmTitle(active)}", fontWeight = FontWeight.Bold) },
                    )
                }
            }

            if (alarms.isEmpty()) {
                item {
                    Text(
                        "No alarms yet.\nTap + New alarm below.",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            items(alarms, key = { it.id }) { alarm ->
                val refused = refusedId == alarm.id
                AlarmRow(
                    alarm = alarm,
                    is24h = is24h,
                    refused = refused,
                    onToggle = { enabled ->
                        scope.launch {
                            val result = actions.setEnabled(alarm.id, enabled)
                            refusedId = if (result == WriteResult.PastDate) alarm.id else null
                        }
                    },
                    onClick = { if (refused) onEditDate(alarm.id) else onEdit(alarm.id) },
                )
            }

            item {
                FilledTonalButton(
                    onClick = onSettings,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Settings") },
                )
            }
        }
    }
}

@Composable
private fun AlarmRow(alarm: Alarm, is24h: Boolean, refused: Boolean, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    val nameSize = NameText.listSize()
    val subtitle = buildString {
        append(Format.time(alarm.hour, alarm.minute, is24h))
        append(" · ")
        append(Format.repeat(alarm.repeat))
        if (alarm.snoozedUntil != null && alarm.snoozedUntil > System.currentTimeMillis()) append(" · snoozed")
    }
    SplitSwitchButton(
        checked = alarm.enabled,
        onCheckedChange = onToggle,
        toggleContentDescription = "Alarm enabled",
        onContainerClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        label = {
            Text(
                alarmTitle(alarm),
                fontSize = nameSize,
                lineHeight = nameSize * 1.2f,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 6,
            )
        },
        secondaryLabel = {
            if (refused) {
                // Said in the row the user just touched, in the names' yellow, instead of a dialog.
                Text(
                    "Date has passed. Tap to choose a future date.",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 4,
                )
            } else {
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
            }
        },
    )
}
