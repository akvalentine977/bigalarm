package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.StoredAlarm
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whether a draft may be saved as it is, or its alarm changed or went away while it was open. */
class StaleCheckTest {

    private val alarm = Alarm(id = 3, name = "Feed the cat", hour = 8)
    private val identity = AlarmIdentity("123e4567-e89b-42d3-a456-426614174001", revision = 2, generation = 2, origin = "o", pinnedEpochDay = null)
    private val opened = AlarmDraft.opened(StoredAlarm(alarm, identity))

    @Test
    fun theSameRevisionIsFresh() {
        assertEquals(Freshness.Fresh, StaleCheck.of(opened, StoredAlarm(alarm, identity)))
    }

    @Test
    fun bookkeepingThatLeavesTheRevisionIsFresh() {
        // A snooze or a ring changes the row but not its revision: not a change by anyone.
        val snoozed = StoredAlarm(alarm.copy(snoozedUntil = 1L), identity)
        assertEquals(Freshness.Fresh, StaleCheck.of(opened, snoozed))
    }

    @Test
    fun aNewerRevisionIsAChange() {
        val current = StoredAlarm(alarm.copy(hour = 9), identity.copy(revision = 3))
        assertEquals(Freshness.Changed(current), StaleCheck.of(opened, current))
    }

    @Test
    fun anOlderRevisionIsAChangeToo() {
        // Never expected, but anything other than the revision the draft was opened on is not it.
        val current = StoredAlarm(alarm, identity.copy(revision = 1))
        assertEquals(Freshness.Changed(current), StaleCheck.of(opened, current))
    }

    @Test
    fun aMissingAlarmWasDeleted() {
        assertEquals(Freshness.Deleted, StaleCheck.of(opened, null))
    }

    @Test
    fun aNewDraftIsAlwaysFresh() {
        val draft = opened.asNew()
        assertEquals(Freshness.Fresh, StaleCheck.of(draft, null))
    }
}
