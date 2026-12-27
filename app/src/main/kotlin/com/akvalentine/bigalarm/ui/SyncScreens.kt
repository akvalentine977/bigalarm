package com.akvalentine.bigalarm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.akvalentine.bigalarm.alarm.LinkDiagnostics
import com.akvalentine.bigalarm.alarm.LinkReport
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.core.LinkTexts
import kotlinx.coroutines.delay
import java.time.ZoneId

/** What the sync's screens show: the switch, the overall state, and the link's report. */
data class SyncView(val enabled: Boolean, val state: LinkState, val report: LinkReport, val now: Long)

const val SYNC_SWITCH_TAG = "sync-switch"
const val SYNC_STATE_TAG = "sync-state"
const val SYNC_CONFIRM_TAG = "sync-confirm"
const val SYNC_NOT_NOW_TAG = "sync-not-now"
const val SYNC_DETAILS_TAG = "sync-details"

/** Free text on the round screen keeps this far from the sides, so its line ends are not cut by the edge. */
private val SideInset = 14.dp

/**
 * The sync's state as the screens show it, read again every second while shown (and the nodes
 * every two seconds on the details screen, [diagnose]).
 */
@Composable
fun rememberSyncView(diagnose: Boolean = false): SyncView {
    val graph = LocalContext.current.appGraph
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
        "Off. The alarms on this watch stay on this watch."
    } else {
        LinkTexts.title(view.state, "phone", zone, is24h, view.now)
    }

/**
 * The sync's part of Settings: the switch ("Sync with the phone", off until the owner turns it
 * on), the state, the Confirm and Not now buttons when a new phone answered in the known
 * phone's place ([onConfirm] takes its origin), and the way to the details screen.
 */
fun TransformingLazyColumnScope.syncItems(
    view: SyncView,
    is24h: Boolean,
    notNow: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfirm: (String) -> Unit,
    onNotNow: () -> Unit,
    onDetails: () -> Unit,
) {
    item { ListHeader { Text("Phone") } }
    item {
        SwitchButton(
            checked = view.enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.fillMaxWidth().testTag(SYNC_SWITCH_TAG),
            label = { Text("Sync with the phone") },
            secondaryLabel = { Text(if (view.enabled) "On" else "Off") },
        )
    }
    item {
        Text(
            syncTitle(view, is24h),
            modifier = Modifier.fillMaxWidth().padding(horizontal = SideInset, vertical = 6.dp).testTag(SYNC_STATE_TAG),
            textAlign = TextAlign.Center,
            color = if (view.state is LinkState.NeedsConfirm || view.state is LinkState.ServicesProblem || view.state == LinkState.OtherAppMissing) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
    val state = view.state
    if (state is LinkState.NeedsConfirm && !notNow) {
        item {
            Text(
                "Another phone answered in place of the one this watch knows. Nothing syncs until you confirm it.",
                modifier = Modifier.fillMaxWidth().padding(horizontal = SideInset, vertical = 4.dp),
                textAlign = TextAlign.Center,
            )
        }
        item {
            Button(
                onClick = { onConfirm(state.candidate) },
                modifier = Modifier.fillMaxWidth().testTag(SYNC_CONFIRM_TAG),
                label = { Text("Confirm") },
                secondaryLabel = { Text("Sync with this phone") },
            )
        }
        item {
            FilledTonalButton(
                onClick = onNotNow,
                modifier = Modifier.fillMaxWidth().testTag(SYNC_NOT_NOW_TAG),
                label = { Text("Not now") },
            )
        }
    }
    item {
        FilledTonalButton(
            onClick = onDetails,
            modifier = Modifier.fillMaxWidth().testTag(SYNC_DETAILS_TAG),
            label = { Text("Sync details") },
            secondaryLabel = { Text("For checking the link") },
        )
    }
}

/** The diagnostics screen: what the owner reads out when the link is checked. No alarm names. */
@Composable
fun SyncDetailsScreen() {
    val graph = LocalContext.current.appGraph
    val view = rememberSyncView(diagnose = true)
    val origin = remember { runCatching { graph.origin.id() }.getOrDefault("?") }
    SyncDetailsContent(view, origin, android.text.format.DateFormat.is24HourFormat(LocalContext.current))
}

@Composable
fun SyncDetailsContent(view: SyncView, origin: String, is24h: Boolean, zone: ZoneId = ZoneId.systemDefault()) {
    val listState = rememberTransformingLazyColumnState()
    val lines = LinkDiagnostics.lines(view.report, origin, "watch", zone, is24h, view.now)
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item { ListHeader { Text("Sync details") } }
            item {
                Text(
                    syncTitle(view, is24h, zone),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = SideInset, vertical = 4.dp).testTag(SYNC_STATE_TAG),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
            items(lines) { line ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = SideInset, vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(line.label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, textAlign = TextAlign.Center)
                    Text(line.value, modifier = Modifier.testTag("sync-line-${line.label}"), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/**
 * Each alarm's sync word for the list (row id to one short word), from the sync's status only;
 * nothing while sync is off, so the list is as it was without sync.
 */
@Composable
fun rememberSyncWords(): Map<Long, String> {
    val graph = LocalContext.current.appGraph
    val enabled by graph.settings.syncEnabled.collectAsState()
    val words by produceState(emptyMap<Long, String>(), graph, enabled) {
        if (!enabled) {
            value = emptyMap()
            return@produceState
        }
        while (true) {
            value = runCatching {
                val statuses = graph.sync.statuses()
                graph.repository.getAllStored().mapNotNull { stored ->
                    statuses[stored.identity.uuid]?.let { status ->
                        stored.alarm.id to LinkTexts.alarm(status, "watch", "phone", short = true, zone = ZoneId.systemDefault(), is24h = true, now = System.currentTimeMillis())
                    }
                }.toMap()
            }.getOrDefault(value)
            delay(2_000)
        }
    }
    return words
}
