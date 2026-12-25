package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.StoredAlarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** The editor's draft: its saved form, the repeat choices (as the watch makes them) and its rebasing. */
class AlarmDraftTest {

    private val zone = ZoneId.of("America/Denver")
    private val now = ZonedDateTime.of(2026, 12, 22, 10, 17, 0, 0, zone)
    private val today = LocalDate.of(2026, 12, 22).toEpochDay()

    private val stored = Alarm(
        id = 7,
        name = "Water the ferns",
        hour = 6,
        minute = 45,
        enabled = false,
        repeat = Repeat(RepeatType.EVERY_N_DAYS, daysMask = 0b0101010, intervalDays = 3, anchorEpochDay = 20_000),
        vibrate = false,
        sound = true,
        snoozedUntil = 1_800_000_000_000,
        createdAt = 1_700_000_000_000,
        snoozeMinutes = 15,
        ringUntilDismissed = true,
    )
    private val identity = AlarmIdentity("123e4567-e89b-42d3-a456-426614174000", revision = 4, generation = 4, origin = "o", pinnedEpochDay = null)

    @Test
    fun anOpenedDraftRoundTripsThroughItsSavedForm() {
        val draft = AlarmDraft.opened(StoredAlarm(stored, identity))
            .update { it.copy(name = "Water the ferns again", hour = 7) }
        val restored = AlarmDraft.fromSaved(draft.toSaved())
        assertEquals(draft, restored)
        assertEquals(stored, restored!!.original)
        assertEquals(4L, restored.baseRevision)
    }

    @Test
    fun aNewDraftRoundTripsThroughItsSavedFormWithItsNulls() {
        val draft = AlarmDraft.new(now, NewAlarmDefaults(vibrate = true, sound = false, ringUntilDismissed = false))
            .update { it.copy(name = "", snoozeMinutes = null, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = null)) }
        val restored = AlarmDraft.fromSaved(draft.toSaved())
        assertEquals(draft, restored)
        assertNull(restored!!.original)
        assertNull(restored.baseRevision)
        assertTrue(restored.isNew)
    }

    @Test
    fun theSavedFormHoldsOnlyValuesABundleCanCarry() {
        val saved = AlarmDraft.opened(StoredAlarm(stored, identity)).toSaved()
        for (value in saved) {
            assertTrue("$value", value == null || value is String || value is Long || value is Int || value is Boolean)
        }
    }

    @Test
    fun aSavedFormThatIsNotADraftIsRefused() {
        assertNull(AlarmDraft.fromSaved(emptyList()))
        assertNull(AlarmDraft.fromSaved(listOf("something else", 1, 2)))
        val good = AlarmDraft.opened(StoredAlarm(stored, identity)).toSaved()
        assertNull(AlarmDraft.fromSaved(good.dropLast(1)))
        assertNull(AlarmDraft.fromSaved(good.toMutableList().also { it[2] = "not a number" }))
    }

    @Test
    fun aNewAlarmStartsAnHourFromNowOnAFiveMinuteStepWithTheDefaults() {
        val draft = AlarmDraft.new(now, NewAlarmDefaults(vibrate = false, sound = true, ringUntilDismissed = true))
        assertEquals(11, draft.alarm.hour)
        assertEquals(15, draft.alarm.minute)
        assertFalse(draft.alarm.vibrate)
        assertTrue(draft.alarm.sound)
        assertTrue(draft.alarm.ringUntilDismissed)
        assertEquals(0L, draft.alarm.id)
        assertTrue(draft.alarm.enabled)
        assertEquals(RepeatType.ONCE, draft.alarm.repeat.type)
        assertNull(draft.alarm.repeat.anchorEpochDay)
    }

    @Test
    fun theRepeatChoiceIsReadFromTheRepeat() {
        assertEquals(RepeatChoice.ONCE, RepeatChoice.of(Repeat(RepeatType.ONCE)))
        assertEquals(RepeatChoice.ONCE_ON_DATE, RepeatChoice.of(Repeat(RepeatType.ONCE, anchorEpochDay = today)))
        assertEquals(RepeatChoice.DAILY, RepeatChoice.of(Repeat(RepeatType.DAILY)))
        assertEquals(RepeatChoice.WEEKLY, RepeatChoice.of(Repeat(RepeatType.WEEKLY, daysMask = 1)))
        assertEquals(RepeatChoice.EVERY_N_DAYS, RepeatChoice.of(Repeat(RepeatType.EVERY_N_DAYS)))
        assertEquals("every repeat type the watch has, once with and once without a date", 5, RepeatChoice.entries.size)
    }

    @Test
    fun choosingEachRepeatModeChangesTheRepeatAsTheWatchDoes() {
        val base = AlarmDraft.new(now, NewAlarmDefaults(true, false, false))

        val once = base.choose(RepeatChoice.ONCE_ON_DATE, today).choose(RepeatChoice.ONCE, today)
        assertEquals(Repeat(RepeatType.ONCE, anchorEpochDay = null), once.alarm.repeat)

        val dated = base.choose(RepeatChoice.ONCE_ON_DATE, today)
        assertEquals(RepeatType.ONCE, dated.alarm.repeat.type)
        assertEquals("an undated one-off gets today", today, dated.alarm.repeat.anchorEpochDay)

        val daily = base.choose(RepeatChoice.DAILY, today)
        assertEquals(RepeatType.DAILY, daily.alarm.repeat.type)

        val weekly = base.choose(RepeatChoice.WEEKLY, today)
        assertEquals(RepeatType.WEEKLY, weekly.alarm.repeat.type)
        assertEquals("no days yet means Monday to Friday", Repeat.MON_TO_FRI, weekly.alarm.repeat.daysMask)
        val weekend = base.update { it.copy(repeat = it.repeat.copy(daysMask = Repeat.WEEKEND)) }.choose(RepeatChoice.WEEKLY, today)
        assertEquals("days already chosen are kept", Repeat.WEEKEND, weekend.alarm.repeat.daysMask)

        val everyN = base.choose(RepeatChoice.EVERY_N_DAYS, today)
        assertEquals(RepeatType.EVERY_N_DAYS, everyN.alarm.repeat.type)
        assertEquals("no start date yet means today", today, everyN.alarm.repeat.anchorEpochDay)
        val kept = base.update { it.copy(repeat = it.repeat.copy(anchorEpochDay = today - 9)) }.choose(RepeatChoice.EVERY_N_DAYS, today)
        assertEquals("a start date already set is kept", today - 9, kept.alarm.repeat.anchorEpochDay)
    }

    @Test
    fun daysIntervalAndDateAreEdited() {
        val weekly = AlarmDraft.new(now, NewAlarmDefaults(true, false, false)).choose(RepeatChoice.WEEKLY, today)
        val noMonday = weekly.toggleDay(DayOfWeek.MONDAY)
        assertFalse(noMonday.alarm.repeat.has(DayOfWeek.MONDAY))
        assertTrue(noMonday.toggleDay(DayOfWeek.MONDAY).alarm.repeat.has(DayOfWeek.MONDAY))
        assertEquals(Repeat.ALL_DAYS, weekly.setDays(Repeat.ALL_DAYS).alarm.repeat.daysMask)

        val everyN = weekly.choose(RepeatChoice.EVERY_N_DAYS, today)
        assertEquals(5, everyN.setInterval(5).alarm.repeat.intervalDays)
        assertEquals("at least 1", 1, everyN.setInterval(0).alarm.repeat.intervalDays)
        assertEquals("at most 90, as on the watch", 90, everyN.setInterval(400).alarm.repeat.intervalDays)
        assertEquals(today + 3, everyN.setDate(today + 3).alarm.repeat.anchorEpochDay)
        assertEquals("the start date does not change the mode", RepeatType.EVERY_N_DAYS, everyN.setDate(today + 3).alarm.repeat.type)

        val dated = weekly.choose(RepeatChoice.ONCE_ON_DATE, today).setDate(today + 30)
        assertEquals(Repeat(RepeatType.ONCE, daysMask = Repeat.MON_TO_FRI, anchorEpochDay = today + 30), dated.alarm.repeat)
    }

    @Test
    fun aChangedSwitchedOffAlarmTurnsOnWhenSaved() {
        val opened = AlarmDraft.opened(StoredAlarm(stored, identity))
        assertTrue(opened.wasOff)
        assertFalse("untouched", opened.turnsOnWhenSaved)
        assertTrue("changed", opened.update { it.copy(minute = 50) }.turnsOnWhenSaved)
        val fresh = AlarmDraft.new(now, NewAlarmDefaults(true, false, false))
        assertFalse(fresh.wasOff)
        assertFalse(fresh.turnsOnWhenSaved)
    }

    @Test
    fun rebasingKeepsTheEditsAndTakesTheCurrentRevision() {
        val draft = AlarmDraft.opened(StoredAlarm(stored, identity)).update { it.copy(name = "Mine") }
        val theirs = stored.copy(name = "Theirs", hour = 9, enabled = true)
        val rebased = draft.rebasedOnto(StoredAlarm(theirs, identity.copy(revision = 6)))
        assertEquals("Mine", rebased.alarm.name)
        assertEquals(6, rebased.alarm.hour)
        assertEquals(theirs, rebased.original)
        assertEquals(6L, rebased.baseRevision)
    }

    @Test
    fun aDraftOfADeletedAlarmBecomesANewOne() {
        val draft = AlarmDraft.opened(StoredAlarm(stored, identity)).update { it.copy(name = "Mine") }
        val fresh = draft.asNew()
        assertTrue(fresh.isNew)
        assertEquals(0L, fresh.alarm.id)
        assertEquals(0L, fresh.alarm.createdAt)
        assertNull(fresh.alarm.snoozedUntil)
        assertEquals("Mine", fresh.alarm.name)
        assertTrue("stored switched on, as a changed alarm and a duplicate are", fresh.alarm.enabled)
        assertNull(fresh.baseRevision)
    }
}
