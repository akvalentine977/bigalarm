package com.akvalentine.bigalarm.ui

import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    /** Each row's sync word (row id to word), empty while sync is off. */
    syncWords: Map<Long, String> = rememberSyncWords(),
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
                    syncWord = syncWords[alarm.id],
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

/** Test tags of the parts of a list row, so tests can measure where each one sits. */
const val ROW_NAME_TAG = "alarm-row-name"
const val ROW_SWITCH_TAG = "alarm-row-switch"
const val ROW_SUBTITLE_TAG = "alarm-row-subtitle"

/**
 * One alarm in the list. The name has the whole first line to itself, so a long name is not
 * squeezed by the switch; the second line holds the time and repeat text with the on/off switch at
 * its right, and, while sync is on, one short word of its sync status ([syncWord]) at the end of
 * that line, never beside the name. Tapping the switch toggles the alarm; tapping anywhere else
 * opens it.
 */
@Composable
private fun AlarmRow(alarm: Alarm, is24h: Boolean, refused: Boolean, syncWord: String?, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    val nameSize = NameText.listSize()
    val subtitle = buildString {
        append(Format.time(alarm.hour, alarm.minute, is24h))
        append(" · ")
        append(Format.repeat(alarm.repeat))
        val snoozedUntil = alarm.snoozedUntil
        if (snoozedUntil != null && snoozedUntil > System.currentTimeMillis()) append(" · snoozed")
        if (syncWord != null) append(" · ").append(syncWord)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
    ) {
        Text(
            alarmTitle(alarm),
            modifier = Modifier.fillMaxWidth().padding(end = 6.dp).testTag(ROW_NAME_TAG),
            fontSize = nameSize,
            lineHeight = nameSize * 1.2f,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 6,
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                if (refused) {
                    // Said in the row the user just touched, in the names' yellow, instead of a dialog.
                    Text(
                        "Date has passed. Tap to choose a future date.",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 4,
                    )
                } else {
                    // One more line for the sync word, so at the largest text it is not cut off.
                    Text(
                        subtitle,
                        modifier = Modifier.testTag(ROW_SUBTITLE_TAG),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (syncWord != null) 4 else 3,
                    )
                }
            }
            RowSwitch(checked = alarm.enabled, onCheckedChange = onToggle)
        }
    }
}

private val RowShape = RoundedCornerShape(26.dp)
private val SwitchTouchWidth = 60.dp
private val SwitchTouchHeight = 48.dp
private val SwitchTrackWidth = 38.dp
private val SwitchTrackHeight = 22.dp
private val SwitchThumb = 16.dp

/**
 * The row's on/off switch: a small track and thumb inside a touch area of the size Wear OS asks
 * for. Drawn here because the library's switch only comes as part of a button that gives it the
 * row's full height.
 */
@Composable
private fun RowSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(SwitchTouchWidth, SwitchTouchHeight)
            .testTag(ROW_SWITCH_TAG)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = "Alarm enabled" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SwitchTrackWidth, SwitchTrackHeight)
                .clip(CircleShape)
                .background(if (checked) colors.primary else colors.outline),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .padding(horizontal = (SwitchTrackHeight - SwitchThumb) / 2)
                    .size(SwitchThumb)
                    .clip(CircleShape)
                    .background(if (checked) colors.onPrimary else colors.surfaceContainer),
            )
        }
    }
}
