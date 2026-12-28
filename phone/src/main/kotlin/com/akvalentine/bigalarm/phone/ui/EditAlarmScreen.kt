package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.core.NameFormat
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.PhoneGraph
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.CivilDates
import com.akvalentine.bigalarm.phone.logic.NextRing
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle as DayTextStyle

/** Which dialog the editor shows; kept in the saved state, so a rotation keeps it open. */
enum class EditorDialog { NONE, TIME, DATE, SNOOZE, DELETE, PAST_DATE, CHANGED, DELETED }

/**
 * The alarm editor. It edits [draft], which the caller keeps in the activity's saved state, and
 * writes nothing until Save or Duplicate, both through the shared write path ([PhoneGraph.writes]).
 * A refused write keeps the draft and the screen and says why: a one-off whose date has passed
 * (with a way to the date), or an alarm changed or deleted since the draft was opened (with the
 * choice to reload, or to keep the changes, which is an explicit second step). Delete asks first.
 * [openDateFirst] opens the date picker at once (the list's way to a refused one-off's date).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditAlarmScreen(
    graph: PhoneGraph,
    draft: AlarmDraft,
    onChange: (AlarmDraft) -> Unit,
    onDone: () -> Unit,
    openDateFirst: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf(if (openDateFirst) EditorDialog.DATE else EditorDialog.NONE) }
    // A write is in flight: further taps are ignored, so two quick taps store once.
    var busy by remember { mutableStateOf(false) }
    val defaultSnooze by graph.settings.snoozeMinutes.collectAsState()
    val names by remember(graph) { graph.repository.observeNames() }.collectAsState(initial = emptyList())
    val reuseNames by graph.settings.reuseNames.collectAsState()
    val is24h = LocalIs24Hour.current
    val uppercase = LocalUppercaseNames.current
    val locale = LocalConfiguration.current.locales[0]
    val alarm = draft.alarm
    val choice = RepeatChoice.of(alarm.repeat)
    val today = CivilDates.today(graph.clock())
    val nameSize = NameText.size()
    val focusManager = LocalFocusManager.current

    // Runs one write; only success leaves the editor. A typed name is stored without the spaces
    // around it, as the watch stores a typed name.
    fun write(action: suspend (AlarmDraft) -> SaveOutcome, of: AlarmDraft = draft) {
        if (busy) return
        busy = true
        val trimmed = of.update { it.copy(name = it.name.trim()) }
        scope.launch {
            try {
                when (action(trimmed)) {
                    is SaveOutcome.Saved -> onDone()
                    SaveOutcome.PastDate -> dialog = EditorDialog.PAST_DATE
                    is SaveOutcome.Changed -> dialog = EditorDialog.CHANGED
                    SaveOutcome.Deleted -> dialog = EditorDialog.DELETED
                }
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        containerColor = Color.Black,
        bottomBar = {
            Surface(color = Color.Black) {
                Button(
                    onClick = { write(graph.writes::save) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .heightIn(min = 56.dp)
                        .testTag(Tags.SAVE),
                ) { Text("Save", style = MaterialTheme.typography.titleLarge) }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(Tags.EDITOR),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onDone, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.BACK)) { Text("Back") }
                Text(
                    if (draft.isNew) "New alarm" else "Edit alarm",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
            }

            Text(
                NameFormat.display(alarm.name, uppercase, locale),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(Tags.NAME_PREVIEW),
                fontSize = nameSize,
                lineHeight = nameSize * 1.2f,
                fontWeight = FontWeight.Bold,
                color = Yellow,
            )
            OutlinedTextField(
                value = alarm.name,
                onValueChange = { typed -> onChange(draft.update { it.copy(name = typed) }) },
                modifier = Modifier.fillMaxWidth().testTag(Tags.NAME_FIELD),
                label = { Text("Name") },
                textStyle = TextStyle(fontSize = MaterialTheme.typography.titleLarge.fontSize, color = Color.White),
                singleLine = true,
                // Done puts the keyboard away, so the rest of the editor is in view again.
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            )
            val reusable = if (reuseNames) names.filter { it != alarm.name } else emptyList()
            if (reusable.isNotEmpty()) {
                Text("Use a name again", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (name in reusable) {
                        OutlinedButton(
                            onClick = { onChange(draft.update { it.copy(name = name) }) },
                            modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.REUSE_NAME + name),
                        ) { Text(NameFormat.display(name, uppercase, locale)) }
                    }
                }
            }

            SectionTitle("Time")
            val timeText = Format.time(alarm.hour, alarm.minute, is24h, locale)
            OutlinedButton(
                onClick = { dialog = EditorDialog.TIME },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .testTag(Tags.TIME)
                    .semantics { contentDescription = "Time, $timeText. Change" },
            ) { Text(timeText, style = MaterialTheme.typography.displaySmall, color = Color.White) }

            SectionTitle("Repeat")
            RadioRow("Once", choice == RepeatChoice.ONCE, { onChange(draft.choose(RepeatChoice.ONCE, today)) }, Tags.REPEAT + RepeatChoice.ONCE.name, "Next time it comes round")
            RadioRow(
                "Once, on a date",
                choice == RepeatChoice.ONCE_ON_DATE,
                {
                    onChange(draft.choose(RepeatChoice.ONCE_ON_DATE, today))
                    dialog = EditorDialog.DATE
                },
                Tags.REPEAT + RepeatChoice.ONCE_ON_DATE.name,
                alarm.repeat.anchorEpochDay?.takeIf { choice == RepeatChoice.ONCE_ON_DATE }?.let { Format.date(it, locale) } ?: "Pick a day",
            )
            RadioRow("Every day", choice == RepeatChoice.DAILY, { onChange(draft.choose(RepeatChoice.DAILY, today)) }, Tags.REPEAT + RepeatChoice.DAILY.name)
            RadioRow(
                "Days of the week",
                choice == RepeatChoice.WEEKLY,
                { onChange(draft.choose(RepeatChoice.WEEKLY, today)) },
                Tags.REPEAT + RepeatChoice.WEEKLY.name,
                if (choice == RepeatChoice.WEEKLY) Format.repeat(alarm.repeat, locale) else "Choose days",
            )
            RadioRow(
                "Every N days",
                choice == RepeatChoice.EVERY_N_DAYS,
                { onChange(draft.choose(RepeatChoice.EVERY_N_DAYS, today)) },
                Tags.REPEAT + RepeatChoice.EVERY_N_DAYS.name,
                if (choice == RepeatChoice.EVERY_N_DAYS) Format.repeat(alarm.repeat, locale) else "Pick an interval",
            )

            when (choice) {
                RepeatChoice.ONCE_ON_DATE -> DateButton("On", alarm.repeat.anchorEpochDay ?: today, locale) { dialog = EditorDialog.DATE }
                RepeatChoice.WEEKLY -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (day in DayOfWeek.entries) {
                            val full = day.getDisplayName(DayTextStyle.FULL, locale)
                            FilterChip(
                                selected = alarm.repeat.has(day),
                                onClick = { onChange(draft.toggleDay(day)) },
                                label = { Text(day.getDisplayName(DayTextStyle.SHORT, locale)) },
                                modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DAY + day.value).semantics { contentDescription = full },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onChange(draft.setDays(Repeat.MON_TO_FRI)) },
                            modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.WEEKDAYS),
                        ) { Text("Weekdays") }
                        OutlinedButton(
                            onClick = { onChange(draft.setDays(Repeat.ALL_DAYS)) },
                            modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.ALL_DAYS),
                        ) { Text("All days") }
                    }
                }
                RepeatChoice.EVERY_N_DAYS -> {
                    val n = alarm.repeat.intervalDays
                    Stepper(
                        valueText = "Every $n days",
                        lessDescription = "Fewer days",
                        moreDescription = "More days",
                        onLess = { onChange(draft.setInterval(n - 1)) },
                        onMore = { onChange(draft.setInterval(n + 1)) },
                        lessTag = Tags.INTERVAL_LESS,
                        moreTag = Tags.INTERVAL_MORE,
                        valueTag = Tags.INTERVAL_VALUE,
                        lessEnabled = n > AlarmDraft.INTERVAL_RANGE.first,
                        moreEnabled = n < AlarmDraft.INTERVAL_RANGE.last,
                    )
                    DateButton("Starting on", alarm.repeat.anchorEpochDay ?: today, locale) { dialog = EditorDialog.DATE }
                }
                RepeatChoice.ONCE, RepeatChoice.DAILY -> Unit
            }

            SectionTitle("Snooze")
            val snoozeText = alarm.snoozeMinutes?.let { "$it min" } ?: "App default ($defaultSnooze min)"
            OutlinedButton(
                onClick = { dialog = EditorDialog.SNOOZE },
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.SNOOZE),
            ) { Text("Snooze length: $snoozeText", modifier = Modifier.fillMaxWidth()) }

            SectionTitle("When it rings")
            SwitchRow("Ring until dismissed", alarm.ringUntilDismissed, { on -> onChange(draft.update { it.copy(ringUntilDismissed = on) }) }, Tags.RING_UNTIL_DISMISSED, "Never times out")
            SwitchRow("Vibrate", alarm.vibrate, { on -> onChange(draft.update { it.copy(vibrate = on) }) }, Tags.VIBRATE)
            SwitchRow("Sound", alarm.sound, { on -> onChange(draft.update { it.copy(sound = on) }) }, Tags.SOUND)

            Text(
                NextRing.editorHint(draft, graph.clock(), is24h, locale),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(Tags.NEXT_HINT),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
            )

            if (!draft.isNew) {
                OutlinedButton(
                    onClick = { write(graph.writes::duplicate) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.DUPLICATE),
                ) { Text("Duplicate") }
                OutlinedButton(
                    onClick = { dialog = EditorDialog.DELETE },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.DELETE),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Delete") }
            }
        }
    }

    val close = { dialog = EditorDialog.NONE }
    when (dialog) {
        EditorDialog.NONE -> Unit
        EditorDialog.TIME -> TimeDialog(alarm.hour, alarm.minute, is24h, onPicked = { h, m ->
            onChange(draft.update { it.copy(hour = h, minute = m) })
            close()
        }, onDismiss = close)
        EditorDialog.DATE -> CivilDateDialog(
            epochDay = alarm.repeat.anchorEpochDay ?: today,
            title = if (alarm.repeat.type == RepeatType.EVERY_N_DAYS) "Starting on" else "Date",
            onPicked = { day ->
                onChange(draft.setDate(day))
                close()
            },
            onDismiss = close,
        )
        EditorDialog.SNOOZE -> SnoozeDialog(alarm.snoozeMinutes, defaultSnooze, onPicked = { minutes ->
            onChange(draft.update { it.copy(snoozeMinutes = minutes) })
            close()
        }, onDismiss = close)
        EditorDialog.DELETE -> ChoiceDialog(
            title = "Delete ${NameFormat.display(alarm.name, uppercase, locale)}?",
            body = "The alarm is removed from this phone. This cannot be undone.",
            onDismiss = close,
            choices = listOf(
                DialogChoice("Delete", Tags.DIALOG_CONFIRM, primary = true) {
                    close()
                    scope.launch {
                        graph.writes.delete(alarm.id)
                        onDone()
                    }
                },
                DialogChoice("Cancel", Tags.DIALOG_CANCEL, onClick = close),
            ),
        )
        EditorDialog.PAST_DATE -> ChoiceDialog(
            title = Texts.PAST_DATE,
            body = Texts.PAST_DATE_BODY,
            onDismiss = close,
            choices = listOf(
                DialogChoice("Edit date", Tags.EDIT_DATE, primary = true) { dialog = EditorDialog.DATE },
                DialogChoice("Back to the alarm", Tags.DIALOG_CANCEL, onClick = close),
            ),
        )
        EditorDialog.CHANGED -> ChoiceDialog(
            title = Texts.CHANGED_TITLE,
            body = Texts.CHANGED_BODY,
            onDismiss = close,
            choices = listOf(
                DialogChoice("Reload", Tags.RELOAD, primary = true) {
                    scope.launch {
                        val fresh = graph.writes.open(alarm.id)
                        if (fresh == null) {
                            dialog = EditorDialog.DELETED
                        } else {
                            onChange(fresh)
                            close()
                        }
                    }
                },
                DialogChoice("Keep my changes and save", Tags.KEEP_MINE) {
                    scope.launch {
                        val current = graph.writes.current(alarm.id)
                        if (current == null) {
                            dialog = EditorDialog.DELETED
                        } else {
                            val rebased = draft.rebasedOnto(current)
                            onChange(rebased)
                            close()
                            write(graph.writes::save, rebased)
                        }
                    }
                },
                DialogChoice("Cancel", Tags.DIALOG_CANCEL, onClick = close),
            ),
        )
        EditorDialog.DELETED -> ChoiceDialog(
            title = Texts.DELETED_TITLE,
            body = Texts.DELETED_BODY,
            onDismiss = close,
            choices = listOf(
                DialogChoice("Save as a new alarm", Tags.SAVE_AS_NEW, primary = true) {
                    val fresh = draft.asNew()
                    onChange(fresh)
                    close()
                    write(graph.writes::save, fresh)
                },
                DialogChoice("Discard my changes", Tags.DISCARD) {
                    close()
                    onDone()
                },
                DialogChoice("Cancel", Tags.DIALOG_CANCEL, onClick = close),
            ),
        )
    }
}

@Composable
private fun DateButton(label: String, epochDay: Long, locale: java.util.Locale, onClick: () -> Unit) {
    val text = "$label ${Format.date(epochDay, locale)}"
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.DATE).semantics { contentDescription = "$text. Change" },
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

/** The alarm's own snooze length, or the app default (null). */
@Composable
private fun SnoozeDialog(current: Int?, appDefault: Int, onPicked: (Int?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Snooze length") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                for (minutes in PhoneSettingsRules.ALARM_SNOOZE_CHOICES) {
                    RadioRow(
                        minutes?.let { "$it min" } ?: "App default ($appDefault min)",
                        current == minutes,
                        { onPicked(minutes) },
                        Tags.SNOOZE_CHOICE + (minutes ?: 0),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.DIALOG_CANCEL)) { Text("Cancel") }
        },
    )
}
