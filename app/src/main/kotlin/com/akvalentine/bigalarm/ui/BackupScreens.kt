package com.akvalentine.bigalarm.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.ImportResult
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.ImportRule
import com.akvalentine.bigalarm.data.AlarmBackupFile
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZonedDateTime

/** Test tags of the export result screen, the import confirmation screen and a name listed on it. */
const val EXPORT_SCREEN_TAG = "export-screen"
const val IMPORT_SCREEN_TAG = "import-screen"
const val IMPORT_NAME_TAG = "import-name"

/** How long "Added N" stays on screen before the alarm list comes back. */
private const val RESULT_SHOWN_MILLIS = 1_500L

/**
 * Export, from Settings: writes every alarm to [AlarmBackupFile] as soon as the screen opens, then
 * says how many were saved and under which file name, or why it failed. The outcome is kept across
 * a configuration change, so the export runs once per visit. [repository] and [backupFile] are
 * parameters so instrumented tests can supply their own.
 */
@Composable
fun ExportScreen(
    onDone: () -> Unit,
    repository: AlarmRepository = LocalContext.current.appGraph.repository,
    backupFile: AlarmBackupFile = LocalContext.current.appGraph.backupFile,
) {
    var savedCount by rememberSaveable { mutableStateOf<Int?>(null) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberTransformingLazyColumnState()

    LaunchedEffect(Unit) {
        if (savedCount != null || failure != null) return@LaunchedEffect
        try {
            val stored = repository.getAllStored()
            val text = AlarmBackup.encode(stored.map { it.alarm }, System.currentTimeMillis(), stored.map { it.identity.uuid })
            withContext(Dispatchers.IO) { backupFile.write(text) }
            savedCount = stored.size
        } catch (e: IOException) {
            failure = e.message ?: "unknown error"
        } catch (e: SecurityException) {
            failure = e.message ?: "not allowed"
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.testTag(EXPORT_SCREEN_TAG)) {
            item { ListHeader { Text("Export alarms") } }
            val count = savedCount
            val failed = failure
            when {
                failed != null -> item {
                    ResultLine("Could not save the backup: $failed")
                }
                count == null -> item { Text("Saving…", modifier = Modifier.fillMaxWidth()) }
                else -> {
                    item { ResultLine(if (count == 1) "Saved 1 alarm" else "Saved $count alarms") }
                    if (count == 0) {
                        item { Note("There are no alarms on the watch, so the backup is empty.") }
                    }
                    item { Note("File: ${AlarmBackupFile.FILE_NAME}, in the app's own files folder. Each export replaces it.") }
                }
            }
            if (count != null || failed != null) {
                item {
                    FilledTonalButton(onClick = onDone, modifier = Modifier.fillMaxWidth(), label = { Text("Done") })
                }
            }
        }
    }
}

/**
 * The import confirmation: what the pending [PendingImport] backup holds, how many of its alarms
 * would be added and how many are already on the watch, and the names that would be added. Only
 * the Import button writes ([AlarmActions.importAlarms], which re-checks against the table as it
 * is then); afterwards "Added N" is shown and [onImported] returns to the alarm list. A refused
 * backup shows its message and only a way back ([onLeave]); so does one with nothing to add.
 * Opening this screen never writes anything.
 */
@Composable
fun ImportScreen(
    onLeave: () -> Unit,
    onImported: () -> Unit,
    repository: AlarmRepository = LocalContext.current.appGraph.repository,
    actions: AlarmActions = LocalContext.current.appGraph.actions,
    clock: () -> ZonedDateTime = ZonedDateTime::now,
) {
    // The request this screen answers. A newer one replaces it (another extra arrived while open);
    // a cleared one does not, so the screen stays put until it leaves by itself.
    val live by PendingImport.request.collectAsState()
    var shown by remember { mutableStateOf(PendingImport.request.value) }
    LaunchedEffect(live) { live?.let { shown = it } }
    val request = shown ?: run {
        // Nothing pending (the process was recreated on this screen): there is nothing to confirm.
        LaunchedEffect(Unit) { onLeave() }
        return
    }

    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()
    var plan by remember(request) { mutableStateOf<ImportRule.Plan?>(null) }
    var result by remember(request) { mutableStateOf<ImportResult?>(null) }
    var failure by remember(request) { mutableStateOf<String?>(null) }
    // An import is in flight: further taps are ignored, so two quick taps import once.
    var writing by remember(request) { mutableStateOf(false) }
    val offer = request.offer

    // The preview only reads. Uuids recorded as deleted change only which uuid an added alarm
    // gets, not what is added, so the preview does not need them.
    LaunchedEffect(request) {
        if (offer is ImportOffer.Ready) {
            val stored = repository.getAllStored()
            plan = ImportRule.plan(
                stored.map { it.alarm },
                offer.alarms,
                clock(),
                incomingUuids = offer.uuids,
                storedUuids = stored.mapTo(HashSet()) { it.identity.uuid },
            )
        }
    }
    LaunchedEffect(result) {
        if (result != null) {
            delay(RESULT_SHOWN_MILLIS)
            PendingImport.clear(request)
            onImported()
        }
    }

    fun leave() {
        PendingImport.clear(request)
        onLeave()
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.testTag(IMPORT_SCREEN_TAG)) {
            item { ListHeader { Text("Import alarms") } }
            val done = result
            val failed = failure
            val preview = plan
            when {
                done != null -> item { ResultLine("Added ${done.added}") }
                failed != null -> {
                    item { ResultLine("Import failed: $failed") }
                    item { BackButton(::leave) }
                }
                offer is ImportOffer.Refused -> {
                    item { ResultLine(offer.message) }
                    item { BackButton(::leave) }
                }
                offer is ImportOffer.Ready && preview == null -> item { Text("Reading…", modifier = Modifier.fillMaxWidth()) }
                offer is ImportOffer.Ready && preview != null -> {
                    item { Text("In the backup: ${offer.alarms.size}", modifier = Modifier.fillMaxWidth()) }
                    item { Text("To add: ${preview.toAdd.size}", modifier = Modifier.fillMaxWidth(), fontWeight = FontWeight.Bold) }
                    item { Text("Already on the watch: ${preview.alreadyPresent}", modifier = Modifier.fillMaxWidth()) }
                    if (preview.toAdd.isEmpty()) {
                        item { Note("Nothing to add: every alarm in the backup is already on the watch.") }
                        item { BackButton(::leave) }
                    } else {
                        item { ListHeader { Text("Will be added") } }
                        items(preview.toAdd) { alarm -> AddedName(alarmTitle(alarm), switchedOff = !alarm.enabled) }
                        item {
                            Button(
                                onClick = {
                                    if (!writing) {
                                        writing = true
                                        scope.launch {
                                            try {
                                                result = actions.importAlarms(offer.alarms, offer.uuids)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                failure = e.message ?: e.javaClass.simpleName
                                            } finally {
                                                writing = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                label = { Text("Import") },
                            )
                        }
                        item {
                            FilledTonalButton(onClick = ::leave, modifier = Modifier.fillMaxWidth(), label = { Text("Cancel") })
                        }
                    }
                }
            }
        }
    }
}

/** A name that would be added, in the alarm names' size and yellow. */
@Composable
private fun AddedName(name: String, switchedOff: Boolean) {
    val size = NameText.listSize()
    Text(
        name,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag(IMPORT_NAME_TAG),
        fontSize = size,
        lineHeight = size * 1.2f,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 6,
    )
    if (switchedOff) Note("Arrives switched off")
}

@Composable
private fun ResultLine(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun Note(text: String) {
    Text(text, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BackButton(onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(), label = { Text("Back") })
}
