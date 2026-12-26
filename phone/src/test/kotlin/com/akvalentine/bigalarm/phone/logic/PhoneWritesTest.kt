package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.WriteResult
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The phone's write path: every save goes through the shared [com.akvalentine.bigalarm.alarm.AlarmActions]
 * (and so through SaveValidation), after the draft's revision is checked against the stored one.
 * Runs against an in-memory DAO and the system's alarm clock kept in memory ([FakeAlarmClock]), wired
 * as the app wires them ([PhoneAlarms]).
 */
class PhoneWritesTest {

    private val dao = MemoryAlarmDao()
    private val repository = AlarmRepository(dao)
    private val now = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.of(CivilDatesTest.WEST))
    private var uuids = 0
    private val system = FakeAlarmClock()
    private val writes = PhoneAlarms(
        repository,
        system,
        origin = { "phone-test-origin" },
        ringMillis = { 5 * 60_000L },
        clock = { now },
        newUuid = { "123e4567-e89b-42d3-a456-42661417%04d".format(++uuids) },
    ).writes
    private val defaults = NewAlarmDefaults(vibrate = true, sound = false, ringUntilDismissed = false)

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private suspend fun stored(name: String, hour: Int = 7): Long {
        val outcome = writes.save(AlarmDraft.new(now, defaults).update { it.copy(name = name, hour = hour, repeat = Repeat(RepeatType.DAILY)) })
        return (outcome as SaveOutcome.Saved).id
    }

    @Test
    fun aNewAlarmIsStoredWithAnIdentityOfItsOwn() = runTest {
        val id = stored("Morning stretch")
        val row = repository.getStored(id)!!
        assertEquals("Morning stretch", row.alarm.name)
        assertEquals(1L, row.identity.revision)
        assertEquals("phone-test-origin", row.identity.origin)
        assertTrue(row.identity.uuid.isNotEmpty())
    }

    @Test
    fun aPastDatedOneOffIsRefusedByTheSharedValidationAndNothingIsWritten() = runTest {
        val draft = AlarmDraft.new(now, defaults)
            .choose(RepeatChoice.ONCE_ON_DATE, CivilDates.today(now))
            .setDate(day(2026, 12, 21))
            .update { it.copy(name = "Yesterday's errand") }
        assertEquals(SaveOutcome.PastDate, writes.save(draft))
        assertEquals("no write at all", emptyList<String>(), dao.writes)

        // The same draft with a future date is accepted.
        val later = draft.setDate(day(2027, 1, 10))
        assertTrue(writes.save(later) is SaveOutcome.Saved)
    }

    @Test
    fun todayAtAMinuteThatHasPassedIsRefusedToo() = runTest {
        // 10:15 now; 10:14 and 10:15 today have passed (strictly after now is required), 10:16 has not.
        val today = AlarmDraft.new(now, defaults).choose(RepeatChoice.ONCE_ON_DATE, CivilDates.today(now))
        assertEquals(SaveOutcome.PastDate, writes.save(today.update { it.copy(hour = 10, minute = 14) }))
        assertEquals(SaveOutcome.PastDate, writes.save(today.update { it.copy(hour = 10, minute = 15) }))
        assertTrue(writes.save(today.update { it.copy(hour = 10, minute = 16) }) is SaveOutcome.Saved)
    }

    @Test
    fun anEditOfTheRevisionItWasOpenedOnIsSaved() = runTest {
        val id = stored("Tea break")
        val draft = writes.open(id)!!.update { it.copy(name = "Tea break, later", hour = 16) }
        assertEquals(SaveOutcome.Saved(id), writes.save(draft))
        val row = repository.getStored(id)!!
        assertEquals("Tea break, later", row.alarm.name)
        assertEquals(2L, row.identity.revision)
    }

    @Test
    fun anAlarmChangedUnderneathIsRefusedUntilTheUserKeepsTheirChanges() = runTest {
        val id = stored("Call the plumber")
        val draft = writes.open(id)!!.update { it.copy(name = "Call the plumber, again") }
        dao.changeUnderneath(id) { it.copy(hour = 9) }
        dao.writes.clear()

        val refused = writes.save(draft)
        assertTrue("refused as changed: $refused", refused is SaveOutcome.Changed)
        assertEquals("nothing written", emptyList<String>(), dao.writes)
        assertEquals("theirs is untouched", "Call the plumber", repository.get(id)!!.name)

        // Keep my changes: an explicit choice, which rebases the draft on what is stored now.
        val current = (refused as SaveOutcome.Changed).current
        assertEquals(SaveOutcome.Saved(id), writes.save(draft.rebasedOnto(current)))
        assertEquals("Call the plumber, again", repository.get(id)!!.name)
    }

    @Test
    fun reloadingTakesWhatIsStoredNow() = runTest {
        val id = stored("Water the tomatoes")
        writes.open(id)!!.update { it.copy(name = "Mine") }
        dao.changeUnderneath(id) { it.copy(name = "Theirs") }
        val reloaded = writes.open(id)!!
        assertEquals("Theirs", reloaded.alarm.name)
        assertEquals(SaveOutcome.Saved(id), writes.save(reloaded.update { it.copy(minute = 10) }))
    }

    @Test
    fun anAlarmDeletedUnderneathIsRefusedUntilTheUserSavesItAsANewOne() = runTest {
        val id = stored("Pick up parcel")
        val uuid = repository.getStored(id)!!.identity.uuid
        val draft = writes.open(id)!!.update { it.copy(name = "Pick up parcel at noon") }
        dao.deleteUnderneath(id)
        dao.writes.clear()

        assertEquals(SaveOutcome.Deleted, writes.save(draft))
        assertEquals("nothing written, nothing brought back", emptyList<String>(), dao.writes)
        assertNull(repository.get(id))

        val saved = writes.save(draft.asNew())
        assertTrue(saved is SaveOutcome.Saved)
        val again = repository.getStored((saved as SaveOutcome.Saved).id)!!
        assertNotEquals("a new row", id, again.alarm.id)
        assertNotEquals("a new identity", uuid, again.identity.uuid)
        assertEquals("Pick up parcel at noon", again.alarm.name)
    }

    @Test
    fun aDuplicateIsAnIndependentCopyWithItsOwnIdentity() = runTest {
        val id = stored("Stretch")
        val source = repository.getStored(id)!!
        val copy = writes.duplicate(writes.open(id)!!)
        assertTrue(copy is SaveOutcome.Saved)
        val dup = repository.getStored((copy as SaveOutcome.Saved).id)!!
        assertNotEquals(id, dup.alarm.id)
        assertNotEquals(source.identity.uuid, dup.identity.uuid)
        assertEquals("Stretch", dup.alarm.name)

        // Changing the copy leaves the source as it was.
        writes.save(writes.open(dup.alarm.id)!!.update { it.copy(name = "Stretch twice") })
        assertEquals("Stretch", repository.get(id)!!.name)
        assertEquals(source, repository.getStored(id))
    }

    @Test
    fun aDuplicateOfAPastOneOffIsRefused() = runTest {
        val draft = AlarmDraft.new(now, defaults).choose(RepeatChoice.ONCE_ON_DATE, CivilDates.today(now)).setDate(day(2026, 12, 1))
        assertEquals(SaveOutcome.PastDate, writes.duplicate(draft))
        assertEquals(emptyList<String>(), dao.writes)
    }

    @Test
    fun deleteRemovesTheAlarmAndRecordsIt() = runTest {
        val id = stored("Old reminder")
        val uuid = repository.getStored(id)!!.identity.uuid
        writes.delete(id)
        assertNull(repository.get(id))
        assertEquals(listOf(uuid), repository.tombstones().map { it.uuid })
    }

    @Test
    fun theSwitchGoesThroughTheSharedRule() = runTest {
        val id = stored("Walk the dog")
        assertEquals(WriteResult.Saved(id), writes.setEnabled(id, false))
        assertFalse(repository.get(id)!!.enabled)
        assertEquals(WriteResult.Saved(id), writes.setEnabled(id, true))
        assertTrue(repository.get(id)!!.enabled)

        // A one-off whose date has passed cannot be switched on.
        val pastId = repository.store(
            Alarm(name = "Expired", enabled = false, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2026, 12, 1))),
            com.akvalentine.bigalarm.core.AlarmIdentity.first("123e4567-e89b-42d3-a456-426614179999", "x", null),
        )
        dao.writes.clear()
        assertEquals(WriteResult.PastDate, writes.setEnabled(pastId, true))
        assertEquals(emptyList<String>(), dao.writes)
    }

    @Test
    fun openingAMissingAlarmGivesNoDraft() = runTest {
        assertNull(writes.open(42))
        assertNotNull(writes.open(stored("Here")))
    }
}
