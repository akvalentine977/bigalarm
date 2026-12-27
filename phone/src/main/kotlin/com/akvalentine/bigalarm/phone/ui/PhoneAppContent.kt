package com.akvalentine.bigalarm.phone.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.phone.PhoneGraph
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import kotlinx.coroutines.launch

/** The phone app's screens. */
enum class Screen { LIST, EDIT, SETTINGS, STATUS, SYNC }

/**
 * The draft in the saved state: [AlarmDraft.toSaved] as an ArrayList (a Bundle holds it), read
 * back with [AlarmDraft.fromSaved]. A saved form that is not a draft restores as none.
 */
val DraftSaver: Saver<AlarmDraft?, Any> = Saver(
    save = { draft -> draft?.let { ArrayList(it.toSaved()) } },
    restore = { saved -> (saved as? List<*>)?.let { AlarmDraft.fromSaved(it.toList()) } },
)

/**
 * The whole phone app: the list, the editor, settings and the ringing status ([actions] are its
 * buttons to the system's screens). Which screen shows and the draft being
 * edited are in the saved state, so a rotation, or the system recreating the process, brings the
 * user back to the same half-filled draft. Back leaves the editor or settings for the list; the
 * editor's Back drops the draft unsaved, as the watch's swipe does.
 */
@Composable
fun PhoneAppContent(graph: PhoneGraph, actions: SystemActions = SystemActions.None, addToHome: () -> Boolean = { false }) {
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.LIST) }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf<AlarmDraft?>(null) }
    // The editor was opened from a row whose switch-on was refused: it opens at the date.
    var openAtDate by rememberSaveable { mutableStateOf(false) }
    // A new peer the owner answered "Not now" for: its buttons stay hidden until the app is opened again.
    var notNowFor by remember { mutableStateOf<String?>(null) }

    fun toList() {
        draft = null
        openAtDate = false
        screen = Screen.LIST
    }

    BackHandler(enabled = screen != Screen.LIST) { if (screen == Screen.SYNC) screen = Screen.SETTINGS else toList() }

    when (screen) {
        Screen.LIST -> AlarmListScreen(
            graph = graph,
            onAdd = {
                draft = AlarmDraft.new(graph.clock(), graph.settings.newAlarmDefaults())
                openAtDate = false
                screen = Screen.EDIT
            },
            onEdit = { id, atDate ->
                scope.launch {
                    graph.writes.open(id)?.let {
                        draft = it
                        openAtDate = atDate
                        screen = Screen.EDIT
                    }
                }
            },
            onSettings = { screen = Screen.SETTINGS },
            onStatus = { screen = Screen.STATUS },
        )
        Screen.EDIT -> {
            val current = draft
            if (current == null) {
                LaunchedEffect(Unit) { toList() }
            } else {
                EditAlarmScreen(
                    graph = graph,
                    draft = current,
                    onChange = { draft = it },
                    onDone = { toList() },
                    openDateFirst = openAtDate,
                )
            }
        }
        Screen.SETTINGS -> SettingsScreen(graph.settings, onBack = { toList() }, addToHome = addToHome) {
            val view = rememberSyncView(graph)
            SyncSection(
                view = view,
                is24h = LocalIs24Hour.current,
                notNow = view.state.let { it is LinkState.NeedsConfirm && it.candidate == notNowFor },
                onToggle = { on -> graph.link.turn(on) },
                onConfirm = { candidate -> graph.link.confirm(candidate) },
                onNotNow = { notNowFor = (view.state as? LinkState.NeedsConfirm)?.candidate },
                onDetails = { screen = Screen.SYNC },
            )
        }
        Screen.STATUS -> StatusScreen(graph, actions, onBack = { toList() })
        Screen.SYNC -> {
            val view = rememberSyncView(graph, diagnose = true)
            val origin = remember(graph) { runCatching { graph.origin.id() }.getOrDefault("?") }
            SyncDetailsScreen(view, origin, LocalIs24Hour.current, onBack = { screen = Screen.SETTINGS })
        }
    }
}
