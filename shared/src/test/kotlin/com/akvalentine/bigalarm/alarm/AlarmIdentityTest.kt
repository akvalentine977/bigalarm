package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Schedule
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeletedAlarmEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * An alarm's identity ([AlarmIdentity]) through every write (plan milestone 3, items 1 and 2): a new
 * alarm, a Duplicate and an import without a usable uuid get a new uuid; a Save that changes
 * something and the list's switch raise the revision, start a new generation and record this
 * install as the origin; a Save that changes nothing writes nothing; a delete leaves a tombstone in
 * the same transaction; and the bookkeeping writes (snooze, the scheduler's expiry, after firing)
 * leave the identity as it is. Runs against the recording DAO behind the real [AlarmRepository], a
 * uuid source that counts, and a clock pinned at Tuesday 22 Dec 2026 10:15.
 */
class AlarmIdentityTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)
    private val today: LocalDate = LocalDate.of(2026, 12, 22)

    private val dao = FakeAlarmDao()
    private val events: MutableList<String> = dao.writes
    private val system = SequencedSystemAlarms(events)
    private val repository = AlarmRepository(dao)
    private var uuidsGiven = 0
    private val actions = AlarmActions(repository, system, origin = { TEST_ORIGIN }, newUuid = { uuid(++uuidsGiven) }) { now }

    /** The [n]th uuid the test's source gives out. */
    private fun uuid(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private val otherOrigin = "99999999-9999-4999-8999-999999999999"

    /** An identity as an earlier change on another install left it. */
    private val earlier = AlarmIdentity(uuid = "11111111-2222-4333-8444-555555555555", revision = 4, generation = 7, origin = otherOrigin, pinnedEpochDay = null)

    private fun stored(alarm: Alarm, identity: AlarmIdentity = earlier): Alarm {
        val id = dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1), identity))
        return dao.row(id)!!.toAlarm()
    }

    private fun identity(id: Long): AlarmIdentity = dao.row(id)!!.toIdentity()

    private fun day(date: LocalDate) = date.toEpochDay()

    private val daily = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY))
    private val undated = Alarm(name = "Nap", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))

    // ---- A new alarm ----

    @Test
    fun aNewAlarmGetsANewUuidAtRevisionOneGenerationOneMadeHere() = runTest {
        val id = (actions.save(null, daily) as WriteResult.Saved).id
        assertEquals(AlarmIdentity(uuid(1), revision = 1, generation = 1, origin = TEST_ORIGIN, pinnedEpochDay = null), identity(id))
        val second = (actions.save(null, daily) as WriteResult.Saved).id
        assertEquals("a second, identical-looking alarm has its own uuid", uuid(2), identity(second).uuid)
    }

    @Test
    fun aNewUndatedOneOffIsPinnedToTheDayItWillRing() = runTest {
        val earlierInTheDay = (actions.save(null, undated) as WriteResult.Saved).id
        val laterInTheDay = (actions.save(null, undated.copy(hour = 11)) as WriteResult.Saved).id
        val dated = (actions.save(null, undated.copy(repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(today.plusDays(9))))) as WriteResult.Saved).id
        val repeating = (actions.save(null, daily) as WriteResult.Saved).id
        assertEquals("08:00 at 10:15 rings tomorrow", day(today.plusDays(1)), identity(earlierInTheDay).pinnedEpochDay)
        assertEquals("11:00 at 10:15 rings today", day(today), identity(laterInTheDay).pinnedEpochDay)
        assertNull("a dated one-off has its date, no pin", identity(dated).pinnedEpochDay)
        assertNull("a repeating alarm has no pin", identity(repeating).pinnedEpochDay)
    }

    // ---- Save of an existing alarm ----

    @Test
    fun aSaveThatChangesSomethingKeepsTheUuidRaisesTheRevisionAndStartsAGeneration() = runTest {
        val original = stored(daily)
        actions.save(original, original.copy(name = "Walk the dog"))
        assertEquals(earlier.copy(revision = 5, generation = 8, origin = TEST_ORIGIN), identity(original.id))
        assertEquals("sequence as before", listOf("upsert ${original.id}", "rescheduleAll"), events)
    }

    @Test
    fun aSaveThatChangesNothingWritesNothingAndReschedulesNothing() = runTest {
        val original = stored(daily)
        val before = dao.row(original.id)
        val result = actions.save(original, original.copy())
        assertEquals("the editor still gets its result", WriteResult.Saved(original.id), result)
        assertEquals("no write and no reschedule", emptyList<String>(), events)
        assertEquals("row untouched, identity included", before, dao.row(original.id))
    }

    @Test
    fun anUntouchedSaveOfASwitchedOffAlarmChangesNothing() = runTest {
        val off = stored(daily.copy(enabled = false))
        actions.save(off, off.copy())
        assertEquals(emptyList<String>(), events)
        assertEquals(earlier, identity(off.id))
    }

    @Test
    fun anUntouchedSaveThatClearsAPendingSnoozeIsAChange() = runTest {
        // Today's Save clears a snooze even when nothing else was edited; that is still a write.
        val snoozed = stored(daily.copy(snoozedUntil = now.plusMinutes(5).toInstant().toEpochMilli()))
        actions.save(snoozed, snoozed.copy())
        assertEquals(listOf("upsert ${snoozed.id}", "rescheduleAll"), events)
        assertNull("snooze cleared", dao.row(snoozed.id)!!.snoozedUntil)
        assertEquals(earlier.copy(revision = 5, generation = 8, origin = TEST_ORIGIN), identity(snoozed.id))
    }

    @Test
    fun savingAnUndatedOneOffPinsItAgainFromTheMomentOfTheSave() = runTest {
        val nap = stored(undated, earlier.copy(pinnedEpochDay = day(today.minusDays(3))))
        actions.save(nap, nap.copy(hour = 11))
        assertEquals(day(today), identity(nap.id).pinnedEpochDay)
    }

    @Test
    fun aRowWithoutAUuidGetsOneOnItsNextSave() = runTest {
        val legacy = dao.seed(AlarmEntity.from(daily.copy(createdAt = 1)))
        actions.save(dao.row(legacy)!!.toAlarm(), daily.copy(id = legacy, createdAt = 1, hour = 9))
        assertEquals(AlarmIdentity(uuid(1), 1, 1, TEST_ORIGIN, null), identity(legacy))
    }

    // ---- Duplicate ----

    @Test
    fun duplicateGetsANewUuidAndStartsAtRevisionOne() = runTest {
        val source = stored(daily)
        val copy = (actions.duplicate(source) as WriteResult.Saved).id
        assertEquals(AlarmIdentity(uuid(1), 1, 1, TEST_ORIGIN, null), identity(copy))
        assertNotEquals("never the source's uuid", earlier.uuid, identity(copy).uuid)
        assertEquals("the source is untouched", earlier, identity(source.id))
        val again = (actions.duplicate(source) as WriteResult.Saved).id
        assertEquals("each copy is a new alarm", uuid(2), identity(again).uuid)
    }

    // ---- The list's switch ----

    @Test
    fun switchingOffAndOnRaisesTheRevisionAndStartsAGenerationEachTime() = runTest {
        val walk = stored(daily)
        actions.setEnabled(walk.id, false)
        assertEquals(earlier.copy(revision = 5, generation = 8, origin = TEST_ORIGIN), identity(walk.id))
        actions.setEnabled(walk.id, true)
        assertEquals(earlier.copy(revision = 6, generation = 9, origin = TEST_ORIGIN), identity(walk.id))
    }

    @Test
    fun switchingOnAnUndatedOneOffPinsItToItsNextDayAndSwitchingOffClearsThePin() = runTest {
        val nap = stored(undated.copy(enabled = false), earlier.copy(pinnedEpochDay = day(today.minusDays(5))))
        actions.setEnabled(nap.id, true)
        assertEquals("08:00 switched on at 10:15 is for tomorrow", day(today.plusDays(1)), identity(nap.id).pinnedEpochDay)
        now = ZonedDateTime.of(2026, 12, 23, 7, 0, 0, 0, zone)
        actions.setEnabled(nap.id, false)
        assertNull("off: no pin", identity(nap.id).pinnedEpochDay)
        actions.setEnabled(nap.id, true)
        assertEquals("on again at 07:00 the next day: that day", day(today.plusDays(1)), identity(nap.id).pinnedEpochDay)
    }

    @Test
    fun aRefusedSwitchOnChangesNoIdentity() = runTest {
        val expired = stored(Alarm(name = "Dentist", hour = 8, minute = 0, enabled = false, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(LocalDate.of(2026, 1, 10)))))
        assertEquals(WriteResult.PastDate, actions.setEnabled(expired.id, true))
        assertEquals(earlier, identity(expired.id))
        assertEquals(emptyList<String>(), events)
    }

    // ---- Delete ----

    @Test
    fun deleteLeavesATombstoneAndTheRowIsGoneInOneTransaction() = runTest {
        val gone = stored(daily)
        actions.delete(gone.id)
        assertNull("row gone", dao.row(gone.id))
        assertEquals(
            "tombstone: the uuid, when, the revision the deletion is, and who deleted it",
            listOf(DeletedAlarmEntity(earlier.uuid, deletedAt = now.toInstant().toEpochMilli(), revision = 5, origin = TEST_ORIGIN)),
            dao.tombstones,
        )
        assertEquals("both writes in one transaction", listOf(listOf("tombstone ${earlier.uuid}", "delete ${gone.id}")), dao.committedTransactions)
    }

    @Test
    fun aFailureBetweenTheTombstoneAndTheDeleteLeavesNeither() = runTest {
        val kept = stored(daily)
        dao.failNextDelete = IllegalStateException("disk full (injected)")
        try {
            actions.delete(kept.id)
            fail("the delete should have failed")
        } catch (e: IllegalStateException) {
            assertEquals("disk full (injected)", e.message)
        }
        assertEquals("row still there, identity and all", earlier, identity(kept.id))
        assertEquals("no tombstone", emptyList<DeletedAlarmEntity>(), dao.tombstones)
        assertEquals("nothing committed", emptyList<List<String>>(), dao.committedTransactions)
    }

    // ---- Bookkeeping leaves the identity as it is ----

    @Test
    fun snoozeLeavesTheIdentityAsItIs() = runTest {
        val fired = stored(undated.copy(enabled = false), earlier.copy(pinnedEpochDay = day(today)))
        actions.snooze(fired.id, 5)
        assertEquals(earlier.copy(pinnedEpochDay = day(today)), identity(fired.id))
        assertEquals(listOf("setSnoozed ${fired.id}", "rescheduleAll"), events)
    }

    @Test
    fun theSchedulersExpiryOfAPastOneOffLeavesTheIdentityAsItIs() = runTest {
        val expired = stored(Alarm(name = "Dentist", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(today.minusDays(1)))))
        AlarmScheduler(repository, FakeExactAlarms()) { now }.rescheduleAll()
        // Plan milestone 3, item 5: the expiry is recorded as consumed, apart from the user's switch;
        // the list still shows it off, as before.
        assertEquals("shown off as before", false, dao.row(expired.id)!!.toAlarm().enabled)
        val nominal = ZonedDateTime.of(today.minusDays(1).atTime(8, 0), zone).toInstant().toEpochMilli()
        assertEquals(listOf("markConsumed ${earlier.uuid.take(8)} ${earlier.generation} $nominal"), events)
        assertEquals(earlier, identity(expired.id))
    }

    @Test
    fun theWriteAfterFiringLeavesTheIdentityAsItIs() = runTest {
        // What AlarmRingService.markFired does: read the alarm, store Schedule.afterFiring of it.
        val pinned = earlier.copy(pinnedEpochDay = day(today))
        val nap = stored(undated.copy(hour = 10, minute = 15), pinned)
        repository.upsert(Schedule.afterFiring(repository.get(nap.id)!!))
        assertEquals("a fired one-off is switched off, as before", false, dao.row(nap.id)!!.enabled)
        assertEquals(pinned, identity(nap.id))
    }

    @Test
    fun aBookkeepingWriteOfARowThatIsGoneInsertsItWithANewIdentity() = runTest {
        // Plan milestone 3 (row S1, "no resurrection"): a row deleted between the read and a
        // bookkeeping write is no longer brought back, under any uuid. (Before, it came back with a
        // new one.) A new alarm (id 0) is still inserted with an identity of its own.
        val id = repository.upsert(daily.copy(id = 41, createdAt = 1))
        assertEquals("nothing written", 0L, id)
        assertNull("not brought back", dao.row(41))
        assertEquals(0, dao.count)
        val added = repository.upsert(daily.copy(createdAt = 1))
        val identity = identity(added)
        assertTrue("a well-formed uuid, was ${identity.uuid}", AlarmIdentity.isUuid(identity.uuid))
        assertEquals(1L, identity.revision)
    }

    @Test
    fun aNewRowWhoseUuidIsAlreadyStoredIsRefusedNotDropped() = runTest {
        stored(daily)
        try {
            repository.store(daily.copy(name = "Other"), earlier)
            fail("a second row with the same uuid must not be stored or silently dropped")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!, e.message!!.contains(earlier.uuid))
        }
        assertEquals(1, dao.count)
    }

    // ---- Import ----

    private val fileUuid = "abcdefab-cdef-4abc-9def-abcdefabcdef"

    @Test
    fun anImportedAlarmKeepsItsUuidWhenNoAlarmHereHasIt() = runTest {
        actions.importAlarms(listOf(daily), listOf(fileUuid))
        val row = dao.getAll().single()
        assertEquals(AlarmIdentity(fileUuid, 1, 1, TEST_ORIGIN, null), row.toIdentity())
    }

    @Test
    fun anImportedAlarmWhoseUuidIsStoredIsSkippedEvenIfItDiffers() = runTest {
        val kept = stored(daily)
        val before = dao.row(kept.id)
        val result = actions.importAlarms(listOf(daily.copy(name = "Renamed elsewhere", hour = 9)), listOf(earlier.uuid))
        assertEquals("never a duplicate, never an overwrite", ImportResult(added = 0, alreadyPresent = 1), result)
        assertEquals(before, dao.row(kept.id))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun anImportedAlarmWithoutAUuidOrWithADeletedOneGetsANewUuid() = runTest {
        val gone = stored(daily.copy(name = "Deleted here"))
        actions.delete(gone.id)
        events.clear()
        actions.importAlarms(listOf(daily.copy(name = "No uuid"), daily.copy(name = "Deleted here")), listOf(null, earlier.uuid))
        val byName = dao.getAll().associateBy { it.name }
        assertEquals(uuid(1), byName.getValue("No uuid").uuid)
        assertEquals("a deleted uuid is never brought back", uuid(2), byName.getValue("Deleted here").uuid)
        assertEquals("the same sequence as before", listOf("upsert 0", "upsert 0", "rescheduleAll"), events)
    }

    @Test
    fun anImportedUndatedOneOffIsPinnedAtTheImport() = runTest {
        actions.importAlarms(listOf(undated), listOf(fileUuid))
        assertEquals(day(today.plusDays(1)), dao.getAll().single().pinnedEpochDay)
    }

    @Test
    fun theVersionOneBackupImportsWithNewUuidsAndASecondImportAddsNothing() = runTest {
        // A file as the build on the watch writes it, with no uuids.
        val ok = AlarmBackup.decode(javaClass.getResource("/backup-v1.json")!!.readText()) as AlarmBackup.Decoded.Ok
        assertEquals(ImportResult(added = 6, alreadyPresent = 0), actions.importAlarms(ok.alarms, ok.uuids))
        assertEquals(
            "every alarm as in the file, less its snooze (an import clears snoozes)",
            ok.alarms.map { it.copy(snoozedUntil = null) },
            dao.getAll().sortedBy { it.createdAt }.map { it.toAlarm().copy(id = 0) },
        )
        assertEquals("a new uuid each", (1..6).map(::uuid).toSet(), dao.getAll().map { it.uuid }.toSet())
        val after = dao.getAll()
        assertEquals(ImportResult(added = 0, alreadyPresent = 6), actions.importAlarms(ok.alarms, ok.uuids))
        assertEquals(after, dao.getAll())
    }
}
