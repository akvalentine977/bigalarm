package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.core.NameFormat
import com.akvalentine.bigalarm.phone.PhoneSettings
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules

/**
 * The phone's own settings (see [PhoneSettings]): the size of alarm names, capitals, the app-wide
 * snooze length, how long a ring lasts before it is missed, the alarm sound (the phone's own) and
 * what a new alarm starts with. The 12/24-hour display follows the phone's own setting, as the
 * watch's follows the watch's. Last comes a button that asks the home screen to add the app's icon:
 * [addToHome] makes the request and answers whether the home screen took it (the system then asks
 * the owner to confirm; nothing is added without that).
 */
@Composable
fun SettingsScreen(
    settings: PhoneSettings,
    onBack: () -> Unit,
    addToHome: () -> Boolean = { false },
    /** The sync's part ([SyncSection]), last on the screen. */
    sync: @Composable () -> Unit = {},
) {
    val scale by settings.textScale.collectAsState()
    val uppercase by settings.uppercaseNames.collectAsState()
    val reuseNames by settings.reuseNames.collectAsState()
    val extraInfo by settings.extraInfo.collectAsState()
    val snooze by settings.snoozeMinutes.collectAsState()
    val ringMinutes by settings.autoSilenceMinutes.collectAsState()
    val vibrate by settings.defaultVibrate.collectAsState()
    val sound by settings.defaultSound.collectAsState()
    val ringUntilDismissed by settings.defaultRingUntilDismissed.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    // null: not asked yet; true: the home screen took the request; false: it cannot.
    var homeAsked by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val previewSize = NameText.listBase * scale

    Scaffold(containerColor = Color.Black) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(Tags.SETTINGS),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.BACK)) { Text("Back") }
                Text(
                    "Settings",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
            }
            Text(
                "These settings are kept on this phone only.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("Text size of alarm names")
            Stepper(
                valueText = "${scale}x",
                lessDescription = "Smaller names",
                moreDescription = "Larger names",
                onLess = { settings.setTextScale(PhoneSettingsRules.stepScale(scale, up = false)) },
                onMore = { settings.setTextScale(PhoneSettingsRules.stepScale(scale, up = true)) },
                lessTag = Tags.TEXT_SMALLER,
                moreTag = Tags.TEXT_LARGER,
                valueTag = Tags.TEXT_SIZE_VALUE,
                lessEnabled = scale > PhoneSettingsRules.TEXT_SCALES.first(),
                moreEnabled = scale < PhoneSettingsRules.TEXT_SCALES.last(),
            )
            Text(
                NameFormat.display("Morning walk", uppercase, locale),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                fontSize = previewSize,
                lineHeight = previewSize * 1.2f,
                fontWeight = FontWeight.Bold,
                color = Yellow,
            )
            Text(
                "On top of the phone's own font size.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SwitchRow("Capital letters", uppercase, settings::setUppercaseNames, Tags.CAPITALS, "Show alarm names in capitals")
            SwitchRow("Reuse names", reuseNames, settings::setReuseNames, Tags.REUSE_NAMES, "Offer names already used when naming an alarm")
            SwitchRow("Extra info", extraInfo, settings::setExtraInfo, Tags.EXTRA_INFO, "Show each alarm's repeat, next ring time and status in the list")

            SectionTitle("Snooze")
            Stepper(
                valueText = "$snooze min",
                lessDescription = "Shorter snooze",
                moreDescription = "Longer snooze",
                onLess = { settings.setSnoozeMinutes(snooze - 1) },
                onMore = { settings.setSnoozeMinutes(snooze + 1) },
                lessTag = Tags.SNOOZE_LESS,
                moreTag = Tags.SNOOZE_MORE,
                valueTag = Tags.SNOOZE_VALUE,
                lessEnabled = snooze > PhoneSettingsRules.SNOOZE_RANGE.first,
                moreEnabled = snooze < PhoneSettingsRules.SNOOZE_RANGE.last,
            )
            Text(
                "For alarms without a snooze length of their own.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("Ringing")
            Stepper(
                valueText = "$ringMinutes min",
                lessDescription = "Ring for less time",
                moreDescription = "Ring for longer",
                onLess = { settings.setAutoSilenceMinutes(ringMinutes - 1) },
                onMore = { settings.setAutoSilenceMinutes(ringMinutes + 1) },
                lessTag = Tags.AUTO_SILENCE_LESS,
                moreTag = Tags.AUTO_SILENCE_MORE,
                valueTag = Tags.AUTO_SILENCE_VALUE,
                lessEnabled = ringMinutes > PhoneSettingsRules.AUTO_SILENCE_RANGE.first,
                moreEnabled = ringMinutes < PhoneSettingsRules.AUTO_SILENCE_RANGE.last,
            )
            Text(
                "How long an alarm rings before it stops and is reported as missed. An alarm set to ring until dismissed does not stop.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                Texts.ALARM_SOUND,
                modifier = Modifier.testTag(Tags.ALARM_SOUND),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
            )

            SectionTitle("New alarm defaults")
            SwitchRow("Vibrate", vibrate, settings::setDefaultVibrate, Tags.DEFAULT_VIBRATE)
            SwitchRow("Sound", sound, settings::setDefaultSound, Tags.DEFAULT_SOUND)
            SwitchRow("Ring until dismissed", ringUntilDismissed, settings::setDefaultRingUntilDismissed, Tags.DEFAULT_RING_UNTIL_DISMISSED)

            SectionTitle("Time format")
            Text(
                "Times follow the phone's 12-hour or 24-hour setting.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
            )

            SectionTitle("Home screen")
            OutlinedButton(
                onClick = { homeAsked = addToHome() },
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.ADD_TO_HOME),
            ) { Text(Texts.ADD_TO_HOME) }
            homeAsked?.let { taken ->
                Text(
                    if (taken) Texts.ADD_TO_HOME_ASKED else Texts.ADD_TO_HOME_REFUSED,
                    modifier = Modifier.testTag(Tags.ADD_TO_HOME_RESULT),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            sync()
        }
    }
}
