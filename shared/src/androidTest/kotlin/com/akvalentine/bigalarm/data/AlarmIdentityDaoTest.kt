package com.akvalentine.bigalarm.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The identity writes of [AlarmDao] and [AlarmRepository] on real SQLite: the user's switch raises
 * the revision and starts a generation in SQL; the bookkeeping writes leave the identity columns
 * alone; a delete and its tombstone are one transaction, so a delete that fails leaves no
 * tombstone; and a new row with a uuid already stored is refused, not silently dropped.
 */
@RunWith(AndroidJUnit4::class)
class AlarmIdentityDaoTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val dao = db.alarmDao()
    private val repository = AlarmRepository(dao)

    @After
    fun close() {
        db.close()
    }

    private val identity = AlarmIdentity("5d1e2f3a-4b5c-4d6e-8f70-8192a3b4c5d6", revision = 3, generation = 2, origin = "elsewhere", pinnedEpochDay = 20_000)
    private val walk = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    private fun storeWalk(): Long = runBlocking { repository.store(walk, identity) }

    @Test
    fun theUsersSwitchRaisesTheRevisionAndStartsAGenerationInSql() = runBlocking {
        val id = storeWalk()
        dao.setEnabledByUser(id, false, origin = "here", pinnedEpochDay = null)
        assertEquals(AlarmIdentity(identity.uuid, 4, 3, "here", null), dao.get(id)!!.toIdentity())
        assertEquals(false, dao.get(id)!!.enabled)
    }

    @Test
    fun bookkeepingWritesLeaveTheIdentityColumnsAlone() = runBlocking {
        val id = storeWalk()
        dao.setSnoozed(id, 1_234L)
        dao.setEnabled(id, false)
        repository.upsert(walk.copy(id = id, name = "Walk, fired"))
        val row = dao.get(id)!!
        assertEquals("Walk, fired", row.name)
        assertEquals(identity, row.toIdentity())
    }

    @Test
    fun aDeleteAndItsTombstoneAreOneTransaction() = runBlocking {
        val id = storeWalk()
        // Make the delete itself fail, after the tombstone has been written in the same transaction.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_delete BEFORE DELETE ON alarms BEGIN SELECT RAISE(ABORT, 'delete refused (injected)'); END",
        )
        try {
            repository.delete(id, deletedAt = 99L, origin = "here")
            fail("the delete should have failed")
        } catch (expected: SQLiteConstraintException) {
            // RAISE(ABORT) reports a constraint failure.
        }
        assertNotNull("the row is still there", dao.get(id))
        assertEquals("and no tombstone was kept", emptyList<DeletedAlarmEntity>(), dao.getTombstones())

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_delete")
        repository.delete(id, deletedAt = 99L, origin = "here")
        assertNull("deleted", dao.get(id))
        assertEquals(listOf(DeletedAlarmEntity(identity.uuid, 99L, revision = 4, origin = "here")), dao.getTombstones())
    }

    @Test
    fun aNewRowWithAStoredUuidIsRefusedNotDropped() = runBlocking {
        storeWalk()
        try {
            repository.store(walk.copy(name = "Other"), identity)
            fail("Room's upsert would have dropped this row without a word")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains(identity.uuid))
        }
        assertEquals(1, dao.getAll().size)
    }
}
