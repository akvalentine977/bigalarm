package com.akvalentine.bigalarm.phone.ui

/** Test tags of the phone's screens, so instrumented tests find each control without its wording. */
object Tags {
    const val BANNER = "not-ringing-banner"
    const val LIST = "alarm-list"
    const val EMPTY = "alarm-list-empty"
    const val ADD = "add-alarm"
    const val OPEN_SETTINGS = "open-settings"
    const val ROW = "alarm-row-"
    const val ROW_NAME = "alarm-row-name-"
    const val ROW_SWITCH = "alarm-row-switch-"
    const val ROW_NEXT = "alarm-row-next-"

    const val EDITOR = "editor"
    const val BACK = "back"
    const val NAME_FIELD = "name-field"
    const val NAME_PREVIEW = "name-preview"
    const val REUSE_NAME = "reuse-name-"
    const val TIME = "time"
    const val REPEAT = "repeat-"
    const val DATE = "date"
    const val DAY = "day-"
    const val WEEKDAYS = "weekdays"
    const val ALL_DAYS = "all-days"
    const val INTERVAL_LESS = "interval-less"
    const val INTERVAL_MORE = "interval-more"
    const val INTERVAL_VALUE = "interval-value"
    const val SNOOZE = "snooze"
    const val SNOOZE_CHOICE = "snooze-choice-"
    const val RING_UNTIL_DISMISSED = "ring-until-dismissed"
    const val VIBRATE = "vibrate"
    const val SOUND = "sound"
    const val NEXT_HINT = "next-hint"
    const val SAVE = "save"
    const val DUPLICATE = "duplicate"
    const val DELETE = "delete"

    const val DIALOG_CONFIRM = "dialog-confirm"
    const val DIALOG_CANCEL = "dialog-cancel"
    const val RELOAD = "stale-reload"
    const val KEEP_MINE = "stale-keep-mine"
    const val SAVE_AS_NEW = "stale-save-as-new"
    const val DISCARD = "stale-discard"
    const val EDIT_DATE = "edit-date"
    const val TIME_MODE = "time-mode"

    const val SETTINGS = "settings"
    const val TEXT_SMALLER = "text-smaller"
    const val TEXT_LARGER = "text-larger"
    const val TEXT_SIZE_VALUE = "text-size-value"
    const val CAPITALS = "capitals"
    const val SNOOZE_LESS = "snooze-less"
    const val SNOOZE_MORE = "snooze-more"
    const val SNOOZE_VALUE = "snooze-value"
    const val DEFAULT_VIBRATE = "default-vibrate"
    const val DEFAULT_SOUND = "default-sound"
    const val DEFAULT_RING_UNTIL_DISMISSED = "default-ring-until-dismissed"
}

/** Words the tests also look for. */
object Texts {
    const val BANNER = "This phone app does not ring yet. It keeps a list of alarms on this phone only. " +
        "Alarms that must ring belong on the watch."
    const val EMPTY = "No alarms yet. Tap New alarm to add one."
    const val PAST_DATE = "Choose a future date and time"
    const val PAST_DATE_BODY = "This one-off alarm's date and time have already passed, so it was not saved. Your changes are kept."
    const val ROW_PAST_DATE = "Date has passed. Tap to choose a future date."
    const val CHANGED_TITLE = "This alarm was changed since you opened it"
    const val CHANGED_BODY = "Nothing was saved. Reload to see it as it is now (your changes here are dropped), " +
        "or keep your changes and save them over it."
    const val DELETED_TITLE = "This alarm was deleted since you opened it"
    const val DELETED_BODY = "Nothing was saved. Save your changes as a new alarm, or discard them."
}
