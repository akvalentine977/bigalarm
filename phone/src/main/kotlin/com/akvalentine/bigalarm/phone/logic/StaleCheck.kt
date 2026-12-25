package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.StoredAlarm

/** Whether a draft may be saved as it stands, by [StaleCheck]. */
sealed interface Freshness {
    /** The stored alarm is at the revision the draft was opened on (or the draft is a new alarm). */
    data object Fresh : Freshness

    /** Someone changed the alarm since the draft was opened; [current] is what is stored now. */
    data class Changed(val current: StoredAlarm) : Freshness

    /** The alarm the draft edits was deleted since it was opened. */
    data object Deleted : Freshness
}

/**
 * The stale-draft rule (plan milestone 4, item 1): a draft may be saved only over the revision it
 * was opened on. Revisions count user changes only (see `core/AlarmIdentity.kt`), so bookkeeping
 * such as a ring or a snooze does not make a draft stale. Pure Kotlin.
 */
object StaleCheck {
    fun of(draft: AlarmDraft, current: StoredAlarm?): Freshness = when {
        draft.isNew -> Freshness.Fresh
        current == null -> Freshness.Deleted
        current.identity.revision != draft.baseRevision -> Freshness.Changed(current)
        else -> Freshness.Fresh
    }
}
