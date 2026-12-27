package com.akvalentine.bigalarm.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.net.toUri
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.phone.alarm.PhoneNotifications
import com.akvalentine.bigalarm.phone.logic.Requirement
import com.akvalentine.bigalarm.phone.ui.PhoneAppContent
import com.akvalentine.bigalarm.phone.ui.PhoneTheme
import com.akvalentine.bigalarm.phone.ui.SystemActions
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The phone app's one activity: the alarm list, the editor, settings and the ringing status.
 *
 * Each time it comes to the front it reads the system's permission state again and reconciles the
 * registrations (so a permission given back in the system's settings takes effect at once, without
 * a reinstall). The notification permission is asked for when the list first holds an alarm that
 * is on and the permission is not granted, at most once per start of the activity (not at first
 * launch, before the owner has made an alarm); after that the status screen's button asks, or opens
 * the app's notification settings once Android no longer shows the question.
 *
 * Test tags are exposed as resource ids so the release build can be driven from outside by them.
 */
class MainActivity : ComponentActivity() {

    /** The phone's 12/24-hour setting; read again on every resume, since changing it does not recreate the activity. */
    private var is24h by mutableStateOf(false)

    private val scope = MainScope()
    private var askedForNotifications = false

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        phoneGraph.refreshSystem()
    }

    private val actions = SystemActions(::fix)

    /**
     * Asks the home screen to add this app's icon (a pinned shortcut that opens the app). The
     * system shows its own confirmation; nothing is added without the owner's tap. False when the
     * home screen does not take such requests.
     */
    private fun addToHome(): Boolean = try {
        val shortcuts = getSystemService(ShortcutManager::class.java)
        val open = packageManager.getLaunchIntentForPackage(packageName)
        if (shortcuts == null || open == null || !shortcuts.isRequestPinShortcutSupported) {
            false
        } else {
            val info = ShortcutInfo.Builder(this, HOME_SHORTCUT_ID)
                .setShortLabel(getString(applicationInfo.labelRes))
                .setIcon(Icon.createWithResource(this, applicationInfo.icon))
                .setIntent(open)
                .build()
            shortcuts.requestPinShortcut(info, null)
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "The home screen refused the shortcut request", e)
        false
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        askedForNotifications = savedInstanceState?.getBoolean(KEY_ASKED) ?: false
        is24h = DateFormat.is24HourFormat(this)
        val graph = phoneGraph
        setContent {
            val alarms by remember(graph) { graph.repository.observeAll() }.collectAsState(initial = null)
            LaunchedEffect(alarms) { alarms?.let(::askForNotificationsIfNeeded) }
            PhoneTheme(graph.settings, is24h) {
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    PhoneAppContent(graph, actions, ::addToHome)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        is24h = DateFormat.is24HourFormat(this)
        val graph = phoneGraph
        PhoneNotifications.createChannels(this)
        graph.refreshSystem()
        scope.launch {
            runCatching { graph.scheduler.rescheduleAll() }.onFailure { Log.e(TAG, "Reconcile on resume failed", it) }
        }
        // Look for the watch again and send what waits (nothing when sync is off).
        graph.link.kick()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_ASKED, askedForNotifications)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notificationsGranted() =
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun askForNotificationsIfNeeded(alarms: List<Alarm>) {
        if (askedForNotifications || notificationsGranted() || alarms.none { it.enabled }) return
        askedForNotifications = true
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Opens the system screen where [requirement] is granted. */
    private fun fix(requirement: Requirement) {
        val pkg = "package:$packageName".toUri()
        when (requirement) {
            Requirement.EXACT_ALARMS -> open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
            Requirement.NOTIFICATIONS ->
                if (!notificationsGranted() && (!askedForNotifications || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                    askedForNotifications = true
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            Requirement.RINGING_CHANNEL -> open(channelSettings(PhoneNotifications.CHANNEL_RINGING))
            Requirement.MISSED_CHANNEL -> open(channelSettings(PhoneNotifications.CHANNEL_MISSED))
            Requirement.FULL_SCREEN -> open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            Requirement.BATTERY -> open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }

    private fun channelSettings(channel: String) =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channel)

    /** Opens [intent]; where this phone has no such screen, the app's own settings page instead. */
    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
    }

    private companion object {
        const val TAG = "MainActivity"
        const val KEY_ASKED = "asked_for_notifications"
        const val HOME_SHORTCUT_ID = "open-big-alarm"
    }
}
