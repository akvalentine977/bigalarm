package com.akvalentine.bigalarm.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bookkeeping of rings in real SQLite (schema version 3, part B of milestone 3): the writes a
 * ringing decision makes are updates by uuid and generation only, so they can never bring a deleted
 * alarm back or touch a changed one; they leave the user's switch and the identity alone; the
 * user's switch starts afresh with nothing consumed; and one decision's writes are one transaction.
 */
@RunWith(AndroidJUnit4::class)
class RingDaoTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val dao = db.alarmDao()
    private val repository = AlarmRepository(dao)

    @After
    fun close() {
        db.close()
    }

    private val identity = AlarmIdentity("6a7b8c9d-0e1f-4a2b-8c3d-4e5f6a7b8c9d", revision = 2, generation = 5, origin = "here", pinnedEpochDay = 20_000)
    private val nap = Alarm(name = "Nap", hour = 7, minute = 30, repeat = Repeat(RepeatType.ONCE), createdAt = 1)

    private fun storeNap(): Long = runBlocking { repository.store(nap, identity) }

    private fun key(at: Long, round: Int = 0, generation: Long = 5) = AttemptKey(OccurrenceKey(identity.uuid, generation, at), round)

    @Test
    fun consumingAOneOffShowsItOffButLeavesTheSwitchAndIdentity() = runBlocking {
        val id = storeNap()
        assertEquals(1, dao.markConsumed(identity.uuid, 5, 1_000L))
        val row = dao.get(id)!!
        assertTrue("the user's switch", row.enabled)
        assertFalse("shown off", row.toAlarm().enabled)
        assertEquals(identity, row.toIdentity())
        assertEquals("not for an older generation", 0, dao.markConsumed(identity.uuid, 4, 2_000L))
        assertEquals("never backwards", 0, dao.markConsumed(identity.uuid, 5, 500L))
        assertEquals(1_000L, dao.get(id)!!.consumedThrough)
    }

    @Test
    fun theWritesOfARingNeverBringBackADeletedAlarm() = runBlocking {
        val id = storeNap()
        repository.delete(id, deletedAt = 9L, origin = "here")
        assertEquals(0, dao.markConsumed(identity.uuid, 5, 1_000L))
        assertEquals(0, dao.putSnooze(identity.uuid, 5, 1_000L, 1, 2_000L))
        dao.applyRing(listOf(RingEffect.PersistConsumed(key(1_000L)), RingEffect.ClearSnooze(identity.uuid)))
        assertEquals("still deleted", 0, dao.getAll().size)
    }

    @Test
    fun aSnoozeKeepsItsRootAndIsConsumedOnlyAsThatAttempt() = runBlocking {
        val id = storeNap()
        dao.applyRing(listOf(RingEffect.PersistSnooze(key(1_000L, round = 2), 61_000L)))
        dao.get(id)!!.toRingDefinition().snooze!!.let {
            assertEquals(key(1_000L, round = 2), it.key)
            assertEquals(61_000L, it.dueAt)
        }
        assertEquals("another round is not this snooze", 0, dao.consumeSnooze(identity.uuid, 5, 1_000L, 1))
        assertEquals(1, dao.consumeSnooze(identity.uuid, 5, 1_000L, 2))
        assertNull(dao.get(id)!!.snoozedUntil)
    }

    @Test
    fun aSnoozeOfTheOldKindIsItsOwnOccurrenceAndLeavesTheSwitchAlone() = runBlocking {
        val id = repository.store(nap.copy(enabled = false), identity)
        dao.setSnoozed(id, 7_000L)
        val row = dao.get(id)!!
        assertFalse("the switch is left off", row.enabled)
        assertEquals(key(7_000L, round = 1), row.toRingDefinition().snooze!!.key)
    }

    @Test
    fun theUsersSwitchStartsAfreshWithNothingConsumedOrSnoozed() = runBlocking {
        val id = storeNap()
        dao.markConsumed(identity.uuid, 5, 1_000L)
        dao.putSnooze(identity.uuid, 5, 1_000L, 1, 2_000L)
        dao.setEnabledByUser(id, true, origin = "here", pinnedEpochDay = null)
        val row = dao.get(id)!!
        assertTrue(row.toAlarm().enabled)
        assertNull(row.consumedThrough)
        assertNull(row.toRingDefinition().snooze)
        assertEquals(6L, row.generation)
    }

    @Test
    fun oneDecisionsWritesAreOneTransaction() = runBlocking {
        val id = storeNap()
        val attempt = Attempt(key(1_000L), dueAt = 1_000L, active = true, startedAt = 1_001L, seq = 1)
        dao.applyRing(listOf(RingEffect.PersistConsumed(attempt.key), RingEffect.PersistAttempt(attempt)))
        assertEquals(listOf(attempt), dao.getAttempts().map { it.toAttempt() })
        // A second attempt that cannot be written (a trigger refuses it) undoes the whole decision.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_attempt BEFORE INSERT ON ring_attempts BEGIN SELECT RAISE(ABORT, 'refused (injected)'); END",
        )
        val second = Attempt(key(2_000L), dueAt = 2_000L, active = false, startedAt = null, seq = 2)
        try {
            dao.applyRing(listOf(RingEffect.PersistConsumed(second.key), RingEffect.RemoveAttempt(attempt.key), RingEffect.PersistAttempt(second)))
            fail("the decision should have failed")
        } catch (expected: SQLiteConstraintException) {
            // RAISE(ABORT) reports a constraint failure.
        }
        assertEquals("not consumed further", 1_000L, dao.get(id)!!.consumedThrough)
        assertEquals("the first attempt is still there", listOf(attempt), dao.getAttempts().map { it.toAttempt() })
    }
}
