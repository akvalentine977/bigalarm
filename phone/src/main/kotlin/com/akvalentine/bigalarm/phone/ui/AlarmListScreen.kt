package com.akvalentine.bigalarm.phone.ui

import android.content.Intent
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.platform.LocalContext
import com.akvalentine.bigalarm.phone.alarm.PhoneRingingState
import com.akvalentine.bigalarm.phone.logic.AlarmStatuses
import com.akvalentine.bigalarm.phone.logic.Requirements
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.alarm.WriteResult
import com.akvalentine.bigalarm.phone.PhoneGraph
import com.akvalentine.bigalarm.phone.logic.AlarmRow
import com.akvalentine.bigalarm.phone.logic.AlarmRows
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The alarm list: a line saying whether alarms ring on this phone (or what stops them, with the way
 * to the status screen), "Ringing now" while one rings, then one row per alarm in the database's
 * order (time, then name; the watch's order), each with its name large in yellow, its time, the
 * day it rings next and its switch. With the "Extra info" setting on, a row also has its repeat,
 * the time of its next ring, its status on this phone and its sync status; with it off, of those
 * only a warning is shown. The status is what the system
 * answered: "Scheduled on this phone" only when the system took the registration, "Needs
 * permission" when it refused. Switching on a one-off whose date has passed is refused by the
 * shared rule; that row then says so, and a tap on it opens the editor at the date.
 */
@Composable
fun AlarmListScreen(
    graph: PhoneGraph,
    onAdd: () -> Unit,
    onEdit: (id: Long, atDate: Boolean) -> Unit,
    onSettings: () -> Unit,
    onStatus: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val alarms by remember(graph) { graph.repository.observeAll() }.collectAsState(initial = null)
    // The next-ring texts are worked out again every half minute, so they move on with the clock.
    val now by produceState(graph.clock(), graph) {
        while (true) {
            delay(30_000)
            value = graph.clock()
        }
    }
    // The alarm whose switch-on was last refused for a past date, if any.
    var refusedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val is24h = LocalIs24Hour.current
    val uppercase = LocalUppercaseNames.current
    val extraInfo by graph.settings.extraInfo.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    val rows = alarms?.let { AlarmRows.of(it, now, is24h, uppercase, locale) }
    val snapshot by graph.system.collectAsState()
    val problems = Requirements.problems(snapshot)
    val ringingNow by PhoneRingingState.active.collectAsState()
    val ledger by graph.ledger.records.collectAsState()
    // Each alarm's status on this phone: the registration the database wants, against what the
    // system answered. Read again whenever either changes, and every second while the list shows
    // (the scheduler records a registration a moment after the system took it).
    val statuses by produceState(emptyMap<Long, String>(), graph, alarms, ledger, is24h, locale) {
        while (true) {
            val registrations = graph.repository.registrations()
            val zone = graph.clock().zone
            value = graph.repository.getAllStored().associate { stored ->
                val alarm = alarms?.firstOrNull { it.id == stored.alarm.id } ?: stored.alarm
                val status = AlarmStatuses.of(alarm, registrations[stored.identity.uuid], ledger[stored.identity.uuid])
                stored.alarm.id to AlarmStatuses.text(status, zone, is24h, locale)
            }
            delay(1_000)
        }
    }
    val context = LocalContext.current
    // Each alarm's sync status in words, while sync is on.
    val syncTexts = rememberSyncTexts(graph, is24h)
    Scaffold(
        containerColor = Color.Black,
        bottomBar = {
            // On black, so the list scrolling under it does not show round the button.
            Surface(color = Color.Black) {
                Button(
                    onClick = onAdd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .heightIn(min = 56.dp)
                        .testTag(Tags.ADD),
                ) { Text("+ New alarm", style = MaterialTheme.typography.titleLarge) }
            }
        },
    ) { padding ->
        LazyColumn(
            // The list stops at the status bar and at the bottom bar rather than scrolling under them.
            modifier = Modifier.fillMaxSize().padding(padding).testTag(Tags.LIST),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Alarms",
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedButton(
                        onClick = onSettings,
                        modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.OPEN_SETTINGS),
                    ) { Text("Settings") }
                }
            }
            item { StatusLine(problems.map { it.title }, onStatus) }
            ringingNow?.let { ringing ->
                item {
                    Button(
                        onClick = { context.startActivity(Intent(context, RingActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(Tags.RINGING_NOW),
                        colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Color.Black),
                    ) { Text("Ringing now: ${graph.settings.displayName(ringing.alarm)}. Open", style = MaterialTheme.typography.titleLarge) }
                }
            }
            if (rows != null && rows.isEmpty()) {
                item {
                    Text(
                        Texts.EMPTY,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag(Tags.EMPTY),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            items(rows.orEmpty(), key = { it.id }) { row ->
                val refused = refusedId == row.id
                AlarmListRow(
                    row = row,
                    status = statuses[row.id],
                    sync = syncTexts[row.id],
                    refused = refused,
                    extraInfo = extraInfo,
                    onToggle = { on ->
                        scope.launch {
                            val result = graph.writes.setEnabled(row.id, on)
                            refusedId = if (result == WriteResult.PastDate) row.id else null
                        }
                    },
                    onOpen = { onEdit(row.id, refused) },
                )
            }
        }
    }
}

/**
 * One alarm. The name has the row's whole width, large and yellow, and wraps rather than being cut
 * off. Below it the time, repeat and next ring beside the switch. A tap anywhere but the switch
 * opens the alarm; the switch is a control of its own, announced with the name and its state. A
 * screen reader reads the name part as the whole row in one sentence.
 */
@Composable
private fun AlarmListRow(row: AlarmRow, status: String?, sync: String?, refused: Boolean, extraInfo: Boolean, onToggle: (Boolean) -> Unit, onOpen: () -> Unit) {
    val nameSize = NameText.size()
    val description = if (extraInfo) row.description else row.briefDescription
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .testTag(Tags.ROW + row.id),
    ) {
        Text(
            row.name,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Edit", onClick = onOpen)
                .semantics { contentDescription = if (refused) "$description. ${Texts.ROW_PAST_DATE}" else description }
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                .testTag(Tags.ROW_NAME + row.id),
            fontSize = nameSize,
            lineHeight = nameSize * 1.2f,
            fontWeight = FontWeight.Bold,
            color = Yellow,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "Edit", onClick = onOpen)
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp),
            ) {
                Text(row.time, style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                if (extraInfo) Text(row.repeat, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (refused) Texts.ROW_PAST_DATE else if (extraInfo) row.nextRing else row.nextDay,
                    modifier = Modifier.testTag(Tags.ROW_NEXT + row.id),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (refused) Yellow else Color.White,
                    fontWeight = if (refused) FontWeight.Bold else FontWeight.Normal,
                )
                // A warning is shown whatever the setting: it says this alarm will not ring as set.
                val warn = status?.startsWith(AlarmStatuses.NEEDS_PERMISSION) == true
                if (status != null && (extraInfo || warn)) {
                    Text(
                        status,
                        modifier = Modifier.testTag(Tags.ROW_STATUS + row.id),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (warn) Yellow else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (warn) FontWeight.Bold else FontWeight.Normal,
                    )
                }
                val problem = sync?.startsWith("The watch could not") == true
                if (sync != null && (extraInfo || problem)) {
                    // From the sync's status only: "On both" only once the watch said it holds and scheduled this version.
                    Text(
                        sync,
                        modifier = Modifier.fillMaxWidth().testTag(Tags.ROW_SYNC + row.id),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (problem) Yellow else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (problem) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
            Switch(
                checked = row.enabled,
                onCheckedChange = onToggle,
                // At least 48 dp tall, so the touch target is too (the switch's track is 32 dp).
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .sizeIn(minWidth = MinTouch, minHeight = MinTouch)
                    .testTag(Tags.ROW_SWITCH + row.id)
                    .semantics { contentDescription = "Alarm ${row.name}" },
            )
        }
    }
}

/**
 * The list's first line: "Alarms ring on this phone." or what stops them, in yellow, beside the
 * button to the status screen. The text stands on its own (not inside the button), so it is read
 * out and found by tests as it is.
 */
@Composable
private fun StatusLine(problems: List<String>, onStatus: () -> Unit) {
    val ok = problems.isEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (ok) MaterialTheme.colorScheme.surfaceContainer else Yellow)
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (ok) Texts.STATUS_ALL_GOOD else Texts.STATUS_PROBLEMS + " " + problems.joinToString("; "),
            modifier = Modifier.weight(1f).testTag(Tags.STATUS_SUMMARY),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (ok) Color.White else Color.Black,
        )
        OutlinedButton(
            onClick = onStatus,
            modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.OPEN_STATUS),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (ok) Yellow else Color.Black),
        ) { Text("Status") }
    }
}
