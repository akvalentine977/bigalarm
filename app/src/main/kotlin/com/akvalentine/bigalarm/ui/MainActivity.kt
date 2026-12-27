package com.akvalentine.bigalarm.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.akvalentine.bigalarm.alarm.AlarmRingService
import com.akvalentine.bigalarm.alarm.RingingState
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalTime

class MainActivity : ComponentActivity() {

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* status shown in Settings */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Only a fresh start reads an import extra: a recreated activity (rotation, process
        // recreation) gets its original intent back and must not prompt a second time.
        if (savedInstanceState == null) takeImportExtra(intent)
        setContent {
            BigAlarmTheme {
                AppScaffold {
                    BigAlarmNavHost()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeImportExtra(intent)
    }

    /**
     * The adb route for an import: JSON in [ImportOffers.EXTRA_JSON] or
     * [ImportOffers.EXTRA_JSON_BASE64] opens the import confirmation screen, which writes nothing
     * until Import is tapped. This is the launcher activity, so any app can send these extras: they
     * are read once and removed from the intent, a start from Recents (which replays the original
     * intent) is ignored, and anything unreadable is dropped or refused with a message.
     */
    private fun takeImportExtra(intent: Intent?) {
        if (intent == null) return
        val offer = try {
            val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
            val read = if (fromHistory) {
                null
            } else {
                ImportOffers.fromExtras(
                    intent.getStringExtra(ImportOffers.EXTRA_JSON),
                    intent.getStringExtra(ImportOffers.EXTRA_JSON_BASE64),
                )
            }
            intent.removeExtra(ImportOffers.EXTRA_JSON)
            intent.removeExtra(ImportOffers.EXTRA_JSON_BASE64)
            read
        } catch (e: RuntimeException) {
            // Extras another app built so that they cannot be unparcelled: not an import request.
            null
        }
        offer?.let(PendingImport::open)
    }

    override fun onResume() {
        super.onResume()
        // Cheap self-healing: make sure the system alarms always match the database (this is also
        // where exact-alarm access that came back is used again), and pick up a ring a process that
        // died left behind: the ringing service resumes it or reports it missed.
        val graph = appGraph
        activityScope.launch {
            graph.scheduler.rescheduleAll()
            if (graph.coordinator.hasAttempts() && RingingState.active.value == null) AlarmRingService.resume(this@MainActivity)
        }
        // Look for the phone again and send what waits (nothing when sync is off).
        graph.link.kick()
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }
}

object Routes {
    const val ALARMS = "alarms"
    const val EDIT = "edit"
    const val EDIT_NAME = "edit/name"
    const val EDIT_TIME = "edit/time"
    const val EDIT_SNOOZE = "edit/snooze"
    const val EDIT_REPEAT = "edit/repeat"
    const val EDIT_REPEAT_DAYS = "edit/repeat/days"
    const val EDIT_REPEAT_INTERVAL = "edit/repeat/interval"
    const val EDIT_REPEAT_ANCHOR = "edit/repeat/anchor"
    const val EDIT_ONCE_DATE = "edit/once/date"
    const val SETTINGS = "settings"
    const val SETTINGS_TEXT = "settings/text"
    const val SETTINGS_SNOOZE = "settings/snooze"
    const val SETTINGS_SILENCE = "settings/silence"
    const val SETTINGS_VOICE_TEST = "settings/voice-test"
    const val SETTINGS_EXPORT = "settings/export"
    const val SETTINGS_SYNC = "settings/sync"
    const val IMPORT = "import"
}

@Composable
fun BigAlarmNavHost() {
    val navController = rememberSwipeDismissableNavController()
    val graph = LocalContext.current.appGraph
    val scope = rememberCoroutineScope()

    SwipeDismissableNavHost(navController = navController, startDestination = Routes.ALARMS) {
        composable(Routes.ALARMS) {
            AlarmListScreen(
                onAdd = {
                    val start = LocalTime.now().plusHours(1).withSecond(0)
                    EditDraft.start(
                        Alarm(
                            hour = start.hour,
                            minute = (start.minute / 5) * 5,
                            vibrate = graph.settings.defaultVibrate.value,
                            sound = graph.settings.defaultSound.value,
                            ringUntilDismissed = graph.settings.defaultRingUntilDismissed.value,
                        ),
                    )
                    navController.navigate(Routes.EDIT)
                },
                onEdit = { id ->
                    scope.launch {
                        graph.repository.get(id)?.let { alarm ->
                            EditDraft.start(alarm)
                            navController.navigate(Routes.EDIT)
                        }
                    }
                },
                // A refused switch-on: open the editor with its date picker on top, so Back from
                // the picker lands in the editor where the new date is saved.
                onEditDate = { id ->
                    scope.launch {
                        graph.repository.get(id)?.let { alarm ->
                            EditDraft.start(alarm)
                            navController.navigate(Routes.EDIT)
                            navController.navigate(Routes.EDIT_ONCE_DATE)
                        }
                    }
                },
                onSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.EDIT) {
            EditAlarmScreen(
                onName = { navController.navigate(Routes.EDIT_NAME) },
                onTime = { navController.navigate(Routes.EDIT_TIME) },
                onRepeat = { navController.navigate(Routes.EDIT_REPEAT) },
                onSnooze = { navController.navigate(Routes.EDIT_SNOOZE) },
                onOnceDate = { navController.navigate(Routes.EDIT_ONCE_DATE) },
                onDone = { navController.popBackStack(Routes.ALARMS, inclusive = false) },
            )
        }
        composable(Routes.EDIT_SNOOZE) { SnoozeScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.EDIT_NAME) { NameScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.EDIT_TIME) { TimeScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.EDIT_REPEAT) {
            RepeatScreen(
                onDays = { navController.navigate(Routes.EDIT_REPEAT_DAYS) },
                onInterval = { navController.navigate(Routes.EDIT_REPEAT_INTERVAL) },
                onOnceDate = { navController.navigate(Routes.EDIT_ONCE_DATE) },
                onDone = { navController.popBackStack() },
            )
        }
        composable(Routes.EDIT_REPEAT_DAYS) { WeekdaysScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.EDIT_REPEAT_INTERVAL) {
            IntervalScreen(
                onAnchor = { navController.navigate(Routes.EDIT_REPEAT_ANCHOR) },
                onDone = { navController.popBackStack() },
            )
        }
        composable(Routes.EDIT_REPEAT_ANCHOR) { AnchorDateScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.EDIT_ONCE_DATE) { OnceDateScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onTextSize = { navController.navigate(Routes.SETTINGS_TEXT) },
                onSnooze = { navController.navigate(Routes.SETTINGS_SNOOZE) },
                onAutoSilence = { navController.navigate(Routes.SETTINGS_SILENCE) },
                onVoiceTest = { navController.navigate(Routes.SETTINGS_VOICE_TEST) },
                onExport = { navController.navigate(Routes.SETTINGS_EXPORT) },
                onSyncDetails = { navController.navigate(Routes.SETTINGS_SYNC) },
                onImport = {
                    scope.launch {
                        val offer = withContext(Dispatchers.IO) {
                            try {
                                ImportOffers.fromFileText(graph.backupFile.read())
                            } catch (e: IOException) {
                                ImportOffers.unreadable(e.message)
                            } catch (e: SecurityException) {
                                ImportOffers.unreadable(e.message)
                            }
                        }
                        PendingImport.open(offer)
                    }
                },
            )
        }
        composable(Routes.SETTINGS_EXPORT) { ExportScreen(onDone = { navController.popBackStack() }) }
        composable(Routes.IMPORT) {
            ImportScreen(
                onLeave = { navController.popBackStack() },
                onImported = { navController.popBackStack(Routes.ALARMS, inclusive = false) },
            )
        }
        composable(Routes.SETTINGS_VOICE_TEST) { VoiceTestScreen() }
        composable(Routes.SETTINGS_SYNC) { SyncDetailsScreen() }
        composable(Routes.SETTINGS_TEXT) { TextSizeScreen() }
        composable(Routes.SETTINGS_SNOOZE) { SnoozeMinutesScreen() }
        composable(Routes.SETTINGS_SILENCE) { AutoSilenceScreen() }
    }

    // An import offered from Settings or from an intent's extra opens the confirmation screen,
    // once per offer.
    val openImport by PendingImport.openRequested.collectAsState()
    LaunchedEffect(openImport) {
        if (openImport && PendingImport.takeOpenRequest()) {
            navController.navigate(Routes.IMPORT) { launchSingleTop = true }
        }
    }
}
