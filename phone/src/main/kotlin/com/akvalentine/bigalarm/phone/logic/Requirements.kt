package com.akvalentine.bigalarm.phone.logic

/** How the owner left one of the app's notification channels. */
enum class ChannelState {
    /** Pops up (high importance or above). */
    OK,

    /** Silenced or lowered: shown, but it does not pop up. */
    LOWERED,

    /** Switched off by the owner. */
    BLOCKED,

    /** Not there (the app makes it at start; seen only if something deleted it). */
    MISSING,
}

/**
 * What the system allows the app now, as far as ringing goes; read by
 * [com.akvalentine.bigalarm.phone.alarm.SystemChecks] each time the app comes to the front.
 */
data class SystemSnapshot(
    /** `AlarmManager.canScheduleExactAlarms`. */
    val exactAlarms: Boolean,
    /** The POST_NOTIFICATIONS runtime permission is granted. */
    val notificationsPermission: Boolean,
    /** `NotificationManager.areNotificationsEnabled`: the app's notifications are not switched off. */
    val notificationsEnabled: Boolean,
    val ringingChannel: ChannelState,
    val missedChannel: ChannelState,
    /** `NotificationManager.canUseFullScreenIntent` (API 34+). */
    val fullScreen: Boolean,
    /** `ActivityManager.isBackgroundRestricted`: the owner set the app's battery use to Restricted. */
    val backgroundRestricted: Boolean,
) {
    companion object {
        val ALL_GRANTED = SystemSnapshot(
            exactAlarms = true,
            notificationsPermission = true,
            notificationsEnabled = true,
            ringingChannel = ChannelState.OK,
            missedChannel = ChannelState.OK,
            fullScreen = true,
            backgroundRestricted = false,
        )
    }
}

/** One thing ringing needs from the system, in the order the status screen lists them. */
enum class Requirement { EXACT_ALARMS, NOTIFICATIONS, RINGING_CHANNEL, MISSED_CHANNEL, FULL_SCREEN, BATTERY }

/** One row of the status screen: whether [requirement] is met, what that means, and the [fix] button's label if it is not. */
data class RequirementRow(val requirement: Requirement, val ok: Boolean, val title: String, val detail: String, val fix: String?)

/** The status screen's rows, worded for the owner. Pure Kotlin. */
object Requirements {

    fun rows(s: SystemSnapshot): List<RequirementRow> = listOf(
        if (s.exactAlarms) {
            ok(Requirement.EXACT_ALARMS, "Exact alarms: allowed", "Alarms are registered to ring at their exact minute.")
        } else {
            missing(
                Requirement.EXACT_ALARMS,
                "Exact alarms: NOT allowed",
                "No alarm is scheduled on this phone until this is allowed. The app does not fall back to a less exact alarm.",
                "Open alarm settings",
            )
        },
        if (s.notificationsPermission && s.notificationsEnabled) {
            ok(Requirement.NOTIFICATIONS, "Notifications: allowed", "A ringing alarm shows its notification with Dismiss and Snooze.")
        } else {
            missing(
                Requirement.NOTIFICATIONS,
                "Notifications: NOT allowed",
                "Alarms still sound and vibrate, but no notification appears and the ringing screen cannot open over " +
                    "the lock screen. Open this app to stop a ringing alarm.",
                if (s.notificationsPermission) "Open notification settings" else "Allow notifications",
            )
        },
        channel(Requirement.RINGING_CHANNEL, "Ringing alarm notifications", s.ringingChannel, "Shown and popping up.", "the ringing alarm's notification does not pop up"),
        channel(Requirement.MISSED_CHANNEL, "Missed alarm notices", s.missedChannel, "Shown in the notification list.", "you are not told about an alarm nobody answered"),
        if (s.fullScreen) {
            ok(Requirement.FULL_SCREEN, "Full-screen alarm screen: allowed", "Over the lock screen a ringing alarm opens its big screen.")
        } else {
            missing(
                Requirement.FULL_SCREEN,
                "Full-screen alarm screen: NOT allowed",
                "A ringing alarm does not open its big screen and, with the screen off, does not turn the screen on: it " +
                    "sounds and vibrates, and its notification has Dismiss and Snooze.",
                "Open full-screen settings",
            )
        },
        if (!s.backgroundRestricted) {
            ok(Requirement.BATTERY, "Battery: not restricted", "The app's battery use is not set to Restricted.")
        } else {
            missing(
                Requirement.BATTERY,
                "Battery: Restricted",
                "Android may stop the app in the background. Set its battery use to Unrestricted or Optimised.",
                "Open app battery settings",
            )
        },
    )

    fun problems(s: SystemSnapshot): List<RequirementRow> = rows(s).filterNot { it.ok }

    private fun channel(r: Requirement, name: String, state: ChannelState, shown: String, loss: String): RequirementRow = when (state) {
        ChannelState.OK -> ok(r, "$name: on", shown)
        ChannelState.LOWERED -> missing(r, "$name: silenced or lowered", "Shown, but $loss.", "Open channel settings")
        ChannelState.BLOCKED -> missing(r, "$name: switched off", "Not shown: $loss.", "Open channel settings")
        ChannelState.MISSING -> missing(r, "$name: missing", "Not shown: $loss. Opening the app again makes it.", "Open channel settings")
    }

    private fun ok(r: Requirement, title: String, detail: String) = RequirementRow(r, true, title, detail, null)

    private fun missing(r: Requirement, title: String, detail: String, fix: String) = RequirementRow(r, false, title, detail, fix)
}
