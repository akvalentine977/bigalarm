package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.alarm.LinkDiagnostics
import com.akvalentine.bigalarm.alarm.LinkReport
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.core.LinkTexts
import com.akvalentine.bigalarm.phone.PhoneGraph
import kotlinx.coroutines.delay
import java.time.ZoneId

/** What the sync's screens show: the switch, the overall state, and the link's report. */
data class SyncView(val enabled: Boolean, val state: LinkState, val report: LinkReport, val now: Long)

/**
 * The sync's state as the screens show it, read again every second while shown (and the nodes
 * every two seconds on the details screen, [diagnose]).
 */
@Composable
fun rememberSyncView(graph: PhoneGraph, diagnose: Boolean = false): SyncView {
    val enabled by graph.settings.syncEnabled.collectAsState()
    // The first frame shows an empty report; the loop below reads the link's within the first tick.
    val view by produceState(SyncView(enabled, if (enabled) LinkState.Looking else LinkState.Off, LinkReport(), System.currentTimeMillis()), graph, enabled) {
        while (true) {
            if (diagnose) runCatching { graph.link.diagnose() }
            val state = runCatching { graph.link.state() }.getOrDefault(value.state)
            value = SyncView(graph.settings.syncEnabled.value, state, graph.link.report.value, System.currentTimeMillis())
            delay(if (diagnose) 2_000 else 1_000)
        }
    }
    return view
}

/** The overall state in words; when off, what off means. */
fun syncTitle(view: SyncView, is24h: Boolean, zone: ZoneId = ZoneId.systemDefault()): String =
    if (view.state == LinkState.Off) {
        Texts.SYNC_OFF
    } else {
        LinkTexts.title(view.state, "watch", zone, is24h, view.now)
    }

private fun warns(state: LinkState) = state is LinkState.NeedsConfirm || state is LinkState.ServicesProblem || state == LinkState.OtherAppMissing

/**
 * The sync's part of Settings: the switch ("Sync with the watch", off until the owner turns it
 * on), the state, the Confirm and Not now buttons when a new watch answered in the known watch's
 * place ([onConfirm] takes its origin), and the way to the details screen.
 */
@Composable
fun SyncSection(
    view: SyncView,
    is24h: Boolean,
    notNow: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfirm: (String) -> Unit,
    onNotNow: () -> Unit,
    onDetails: () -> Unit,
) {
    SectionTitle("The watch")
    SwitchRow("Sync with the watch", view.enabled, onToggle, Tags.SYNC_SWITCH, "Off until you turn it on")
    Text(
        syncTitle(view, is24h),
        modifier = Modifier.fillMaxWidth().testTag(Tags.SYNC_STATE),
        style = MaterialTheme.typography.bodyLarge,
        color = if (warns(view.state)) Yellow else Color.White,
        fontWeight = if (warns(view.state)) FontWeight.Bold else FontWeight.Normal,
    )
    val state = view.state
    if (state is LinkState.NeedsConfirm && !notNow) {
        Text(
            Texts.SYNC_NEWCOMER,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { onConfirm(state.candidate) },
                modifier = Modifier.weight(1f).heightIn(min = MinTouch).testTag(Tags.SYNC_CONFIRM),
            ) { Text("Confirm") }
            OutlinedButton(
                onClick = onNotNow,
                modifier = Modifier.weight(1f).heightIn(min = MinTouch).testTag(Tags.SYNC_NOT_NOW),
            ) { Text("Not now") }
        }
    }
    OutlinedButton(
        onClick = onDetails,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.SYNC_DETAILS),
    ) { Text("Sync details") }
}

/** The diagnostics screen: what the owner reads out when the link is checked. No alarm names. */
@Composable
fun SyncDetailsScreen(view: SyncView, origin: String, is24h: Boolean, onBack: () -> Unit, zone: ZoneId = ZoneId.systemDefault()) {
    val lines = LinkDiagnostics.lines(view.report, origin, "phone", zone, is24h, view.now)
    Scaffold(containerColor = Color.Black) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(Tags.SYNC_DETAILS_SCREEN),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.BACK)) { Text("Back") }
                Text(
                    "Sync details",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
            }
            Text(
                syncTitle(view, is24h, zone),
                modifier = Modifier.fillMaxWidth().testTag(Tags.SYNC_STATE),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Yellow,
            )
            for (line in lines) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(line.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        line.value,
                        modifier = Modifier.fillMaxWidth().testTag(Tags.SYNC_LINE + line.label),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

/**
 * Each alarm's sync status in words for the list (row id to text), from the sync's status only;
 * nothing while sync is off, so the list is as it was without sync.
 */
@Composable
fun rememberSyncTexts(graph: PhoneGraph, is24h: Boolean): Map<Long, String> {
    val enabled by graph.settings.syncEnabled.collectAsState()
    val texts by produceState(emptyMap<Long, String>(), graph, enabled, is24h) {
        if (!enabled) {
            value = emptyMap()
            return@produceState
        }
        while (true) {
            value = runCatching {
                val statuses = graph.sync.statuses()
                val zone = graph.clock().zone
                val now = graph.clock().toInstant().toEpochMilli()
                graph.repository.getAllStored().mapNotNull { stored ->
                    statuses[stored.identity.uuid]?.let { status ->
                        stored.alarm.id to LinkTexts.alarm(status, "phone", "watch", short = false, zone = zone, is24h = is24h, now = now)
                    }
                }.toMap()
            }.getOrDefault(value)
            delay(1_000)
        }
    }
    return texts
}
