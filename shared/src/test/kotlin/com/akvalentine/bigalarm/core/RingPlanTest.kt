package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * [RingPlan]: which attempt each alarm is registered for, and the key it carries ([RingUri]).
 * Plan milestone 3, items 2, 3 and 5: the key is the registered instant; a due attempt that has not
 * been delivered is kept, so a reschedule during delivery cannot skip it; nothing consumed rings
 * again; a finished one-off registers nothing; expiry is consumption, not a switch-off; and the
 * three cases where an undated one-off's pinned day and today's ringing rule could disagree.
 */
class RingPlanTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, s, 0, zone)
    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()
    private val window = 5 * 60_000L
    private val uuid = "12345678-9abc-4def-8123-456789abcdef"

    private fun def(alarm: Alarm, generation: Long = 2, consumed: Long? = null, snooze: PendingSnooze? = null) =
        RingDefinition(id = 7, uuid = uuid, generation = generation, alarm = alarm, consumedThrough = consumed, snooze = snooze)

    private fun key(t: ZonedDateTime, round: Int = 0, generation: Long = 2) = AttemptKey(OccurrenceKey(uuid, generation, ms(t)), round)
    private fun register(t: ZonedDateTime, round: Int = 0, dueAt: ZonedDateTime = t) = RingPlan.Next.Register(key(t, round), ms(dueAt))

    private val daily = Alarm(hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY))
    private val undated = Alarm(hour = 7, minute = 30, repeat = Repeat(RepeatType.ONCE))

    // ---- The key ----

    @Test
    fun theUriCarriesTheKeyAndNothingElseParses() {
        val k = key(at(2026, 12, 23, 7, 30), round = 2)
        assertEquals("bigalarm://ring/$uuid/2/${ms(at(2026, 12, 23, 7, 30))}/2", RingUri.of(k))
        assertEquals(k, RingUri.parse(RingUri.of(k)))
        for (bad in listOf(null, "", "bigalarm://ring/", "bigalarm://ring/$uuid/2/1", "bigalarm://ring/not-a-uuid/2/1/0",
            "bigalarm://ring/$uuid/0/1/0", "bigalarm://ring/$uuid/2/x/0", "bigalarm://ring/$uuid/2/1/-1", "bigalarm://ring/$uuid/2/1/0/9",
            "http://ring/$uuid/2/1/0")) {
            assertNull("$bad", RingUri.parse(bad))
        }
    }

    @Test
    fun twoAlarmsInTheSameMinuteHaveTwoKeysAndTwoUris() {
        val other = "fedcba98-7654-4321-8fed-cba987654321"
        val a = AttemptKey(OccurrenceKey(uuid, 1, 1_000), 0)
        val b = AttemptKey(OccurrenceKey(other, 1, 1_000), 0)
        assertNotEquals(RingUri.of(a), RingUri.of(b))
    }

    // ---- Registration ----

    @Test
    fun theNextRegularOccurrenceIsRegisteredUnderItsOwnInstant() {
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(def(daily), null, at(2026, 12, 22, 10, 15), window))
    }

    @Test
    fun aPendingSnoozeWinsAndKeepsItsRootAndRound() {
        val snooze = PendingSnooze(key(at(2026, 12, 22, 7, 30), round = 3), ms(at(2026, 12, 22, 10, 25)))
        assertEquals(
            RingPlan.Next.Register(snooze.key, snooze.dueAt),
            RingPlan.next(def(daily, consumed = ms(at(2026, 12, 22, 7, 30)), snooze = snooze), null, at(2026, 12, 22, 10, 15), window),
        )
    }

    @Test
    fun aDueAttemptThatIsNotDeliveredYetStaysRegisteredWithinItsTime() {
        // Registered for 07:30; the reschedule runs at 07:30:00.4, before the receiver has it.
        val registered = Registration(key(at(2026, 12, 22, 7, 30)), ms(at(2026, 12, 22, 7, 30)))
        val d = def(daily, consumed = ms(at(2026, 12, 21, 7, 30)))
        assertEquals(register(at(2026, 12, 22, 7, 30)), RingPlan.next(d, registered, at(2026, 12, 22, 7, 30).plusNanos(400_000_000), window))
        assertEquals("still at 07:34", register(at(2026, 12, 22, 7, 30)), RingPlan.next(d, registered, at(2026, 12, 22, 7, 34), window))
        assertEquals("over at 07:35: the next one", register(at(2026, 12, 23, 7, 30)), RingPlan.next(d, registered, at(2026, 12, 22, 7, 35), window))
        // Once delivered it is consumed and the next one is registered.
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(def(daily, consumed = ms(at(2026, 12, 22, 7, 30))), registered, at(2026, 12, 22, 7, 30, 1), window))
        // A registration of an older generation is never kept.
        val older = Registration(key(at(2026, 12, 22, 7, 30), generation = 1), ms(at(2026, 12, 22, 7, 30)))
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(d, older, at(2026, 12, 22, 7, 31), window))
    }

    @Test
    fun aSnoozeDueButNotDeliveredStaysRegisteredWithinItsTime() {
        val snooze = PendingSnooze(key(at(2026, 12, 22, 7, 30), round = 1), ms(at(2026, 12, 22, 7, 40)))
        val d = def(daily, consumed = ms(at(2026, 12, 22, 7, 30)), snooze = snooze)
        assertEquals(RingPlan.Next.Register(snooze.key, snooze.dueAt), RingPlan.next(d, null, at(2026, 12, 22, 7, 42), window))
        assertEquals("over: back to the regular schedule", register(at(2026, 12, 23, 7, 30)), RingPlan.next(d, null, at(2026, 12, 22, 7, 46), window))
    }

    @Test
    fun aNewAlarmWhoseTimeHasJustPassedDoesNotRingRetroactively() {
        // Saved at 07:31 for 07:30: nothing was registered, so nothing is due; tomorrow.
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(def(daily), null, at(2026, 12, 22, 7, 31), window))
    }

    @Test
    fun aClockSetBackAcrossARingDoesNotRingItAgain() {
        // 07:30 rang; the clock is set back to 07:00.
        val d = def(daily, consumed = ms(at(2026, 12, 22, 7, 30)))
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(d, null, at(2026, 12, 22, 7, 0), window))
    }

    @Test
    fun aFinishedOneOffRegistersNothingButItsSnoozeAndKeepsTheUsersSwitch() {
        val fired = def(undated, consumed = ms(at(2026, 12, 22, 7, 30)))
        assertEquals(RingPlan.Next.None, RingPlan.next(fired, null, at(2026, 12, 22, 7, 31), window))
        assertEquals("the switch is still the user's", true, fired.alarm.enabled)
        val snooze = PendingSnooze(key(at(2026, 12, 22, 7, 30), round = 1), ms(at(2026, 12, 22, 7, 40)))
        assertEquals(RingPlan.Next.Register(snooze.key, snooze.dueAt), RingPlan.next(fired.copy(snooze = snooze), null, at(2026, 12, 22, 7, 31), window))
        // Consumed in an older generation (a later switch-on or edit) counts for nothing: the
        // definition maps it to null, so it rings again.
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(def(undated), null, at(2026, 12, 22, 7, 31), window))
    }

    @Test
    fun anExpiredDatedOneOffIsExpiredNotSwitchedOff() {
        val dentist = Alarm(hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 12, 21).toEpochDay()))
        assertEquals(RingPlan.Next.Expire(ms(at(2026, 12, 21, 8, 0))), RingPlan.next(def(dentist), null, at(2026, 12, 22, 10, 15), window))
        assertEquals("once consumed, nothing more", RingPlan.Next.None, RingPlan.next(def(dentist, consumed = ms(at(2026, 12, 21, 8, 0))), null, at(2026, 12, 22, 10, 15), window))
        val off = def(dentist.copy(enabled = false))
        assertEquals("a switched-off one is left alone", RingPlan.Next.None, RingPlan.next(off, null, at(2026, 12, 22, 10, 15), window))
    }

    // ---- The three cases of an undated one-off's pinned day (plan item 2) ----

    @Test
    fun watchOffAcrossThePinnedTimeRingsAtTheNextOccurrenceAsBeforeOrLateWithinItsTime() {
        // Pinned (saved) for 22 Dec 07:30. The watch was off from 07:00.
        val registered = Registration(key(at(2026, 12, 22, 7, 30)), ms(at(2026, 12, 22, 7, 30)))
        // Back on at 07:32: still within its ring time, so it rings now, late, once.
        assertEquals(register(at(2026, 12, 22, 7, 30)), RingPlan.next(def(undated), registered, at(2026, 12, 22, 7, 32), window))
        // Back on at 09:00: as the app always did, the next 07:30, tomorrow. Nothing is replayed.
        assertEquals(register(at(2026, 12, 23, 7, 30)), RingPlan.next(def(undated), registered, at(2026, 12, 22, 9, 0), window))
    }

    @Test
    fun aTimeZoneChangeAfterPinningRingsAtTheWallClockTimeInTheNewZone() {
        // Saved in New York on 22 Dec at 06:00 for 07:30 (pinned 22 Dec). At 06:10 New York time the
        // watch moves to London (11:10 there): 07:30 has passed there today, so 07:30 London tomorrow,
        // as the schedule has always worked it out.
        val london = ZoneId.of("Europe/London")
        val now = at(2026, 12, 22, 6, 10).withZoneSameInstant(london)
        val next = RingPlan.next(def(undated), null, now, window) as RingPlan.Next.Register
        assertEquals(ZonedDateTime.of(2026, 12, 23, 7, 30, 0, 0, london).toInstant().toEpochMilli(), next.key.root.nominalAt)
        // The other way, to Honolulu (01:10 there): 07:30 Honolulu the same day.
        val honolulu = ZoneId.of("Pacific/Honolulu")
        val west = RingPlan.next(def(undated), null, at(2026, 12, 22, 6, 10).withZoneSameInstant(honolulu), window) as RingPlan.Next.Register
        assertEquals(ZonedDateTime.of(2026, 12, 22, 7, 30, 0, 0, honolulu).toInstant().toEpochMilli(), west.key.root.nominalAt)
    }

    @Test
    fun aSnoozePastMidnightBelongsToItsDayAndNeverArmsTomorrow() {
        // 23:55 one-off on 22 Dec rings, is snoozed 10 minutes: the snooze rings at 00:05 on 23 Dec
        // under the 22 Dec root. After it, the one-off is finished: nothing on 23 Dec at 23:55.
        val root = at(2026, 12, 22, 23, 55)
        val late = undated.copy(hour = 23, minute = 55)
        val snooze = PendingSnooze(key(root, round = 1), ms(at(2026, 12, 23, 0, 5)))
        val snoozed = def(late, consumed = ms(root), snooze = snooze)
        assertEquals(RingPlan.Next.Register(snooze.key, snooze.dueAt), RingPlan.next(snoozed, null, at(2026, 12, 23, 0, 1), window))
        assertEquals("after the snooze rang", RingPlan.Next.None, RingPlan.next(snoozed.copy(snooze = null), null, at(2026, 12, 23, 0, 6), window))
        assertEquals(
            "and if the snooze's delivery were lost, still nothing tomorrow",
            RingPlan.Next.None,
            RingPlan.next(snoozed, null, at(2026, 12, 23, 1, 0), window),
        )
    }

    // ---- Registrations of the releases before version 3 ----

    @Test
    fun aLegacyRegistrationArrivingAtItsTimeIsMatchedToTheScheduledAttempt() {
        assertEquals(key(at(2026, 12, 22, 7, 30)), RingPlan.legacy(def(daily), at(2026, 12, 22, 7, 30, 1), window))
        assertEquals("a moment early", key(at(2026, 12, 22, 7, 30)), RingPlan.legacy(def(daily), at(2026, 12, 22, 7, 29, 30), window))
        assertNull("nothing due", RingPlan.legacy(def(daily), at(2026, 12, 22, 10, 0), window))
        assertNull("already consumed", RingPlan.legacy(def(daily, consumed = ms(at(2026, 12, 22, 7, 30))), at(2026, 12, 22, 7, 30, 5), window))
        val snooze = PendingSnooze(key(at(2026, 12, 22, 7, 30), round = 1), ms(at(2026, 12, 22, 7, 40)))
        assertEquals(snooze.key, RingPlan.legacy(def(daily, snooze = snooze), at(2026, 12, 22, 7, 40), window))
    }
}
