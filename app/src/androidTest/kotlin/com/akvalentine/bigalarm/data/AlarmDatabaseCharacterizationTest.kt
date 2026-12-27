package com.akvalentine.bigalarm.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The database the installed app already has, recorded before the code is split into modules
 * (plan milestone 2): file name, schema version, Room's identity hash for the schema, the columns,
 * and what the DAO's hand-written UPDATE queries do. An update that changed any of these without a
 * migration would fail to open the owner's alarms.
 */
class AlarmDatabaseCharacterizationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val dao = db.alarmDao()

    @After
    fun close() {
        db.close()
    }

    private fun row(name: String, hour: Int = 7, minute: Int = 0) = AlarmEntity(
        name = name,
        hour = hour,
        minute = minute,
        enabled = true,
        repeatType = 1,
        daysMask = 0,
        intervalDays = 2,
        anchorEpochDay = null,
        vibrate = true,
        sound = false,
        snoozedUntil = null,
        createdAt = 1,
        // Schema version 3: every row has a uuid of its own, and the uuid is unique.
        uuid = java.util.UUID.randomUUID().toString(),
    )

    @Test
    fun fileNameVersionAndIdentityHashAreThoseOfTheInstalledApp() {
        val real = AlarmDatabase.build(context)
        try {
            // Reading the name does not open the file.
            assertEquals("file name", "alarms.db", real.openHelper.databaseName)
        } finally {
            real.close()
        }
        val sqlite = db.openHelper.readableDatabase
        // Plan milestone 3, item 1 ("Add explicit 2→3 migration"): version 3 adds the identity
        // columns and the deleted_alarms table, and (items 3 to 5, part B) the bookkeeping of rings:
        // four columns and the ring_attempts and ring_registrations tables. So the version, the
        // identity hash and the column list change. The installed app's version 2 is kept in
        // shared/schemas/.../2.json, and shared's AlarmMigrationTest migrates it. Version 4 (plan
        // milestone 5) adds the sync tables and leaves the alarms table as version 3 had it.
        assertEquals("schema version", 4, sqlite.version)
        sqlite.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { c ->
            assertTrue("room_master_table has the row", c.moveToFirst())
            assertEquals("identity hash", "9d2293876b1cb81d2c36c8d8bd026649", c.getString(0))
        }
        val columns = mutableListOf<String>()
        sqlite.query("PRAGMA table_info(`alarms`)").use { c ->
            val name = c.getColumnIndexOrThrow("name")
            while (c.moveToNext()) columns += c.getString(name)
        }
        assertEquals(
            "columns of the alarms table",
            listOf(
                "id", "name", "hour", "minute", "enabled", "repeatType", "daysMask", "intervalDays",
                "anchorEpochDay", "vibrate", "sound", "snoozedUntil", "createdAt", "snoozeMinutes",
                "ringUntilDismissed", "uuid", "revision", "generation", "origin", "pinnedEpochDay",
                "consumedGeneration", "consumedThrough", "snoozeRootAt", "snoozeRound",
            ),
            columns,
        )
    }

    @Test
    fun upsertReturnsTheNewIdOnInsertAndMinusOneOnUpdate() = runBlocking {
        val id = dao.upsert(row("First"))
        assertTrue("generated id", id > 0)
        assertEquals("update", -1L, dao.upsert(row("Renamed").copy(id = id)))
        assertEquals("Renamed", dao.get(id)!!.name)
    }

    @Test
    fun setSnoozedSwitchesOnAndSetEnabledClearsTheSnooze() = runBlocking {
        val id = dao.upsert(row("Snoozy").copy(enabled = false))
        dao.setSnoozed(id, 1_234L)
        dao.get(id)!!.let {
            // Plan milestone 3, item 5: "A one-off can appear off but still have a pending snooze";
            // a snooze is bookkeeping and no longer switches the alarm on.
            assertEquals("snooze leaves the switch as it was", false, it.enabled)
            assertEquals(1_234L, it.snoozedUntil)
        }
        dao.setEnabled(id, true)
        assertNull("switching clears the snooze", dao.get(id)!!.snoozedUntil)
    }

    @Test
    fun listOrderIsByTimeThenName() = runBlocking {
        dao.upsert(row("b", 7, 0))
        dao.upsert(row("a", 7, 0))
        dao.upsert(row("c", 6, 59))
        assertEquals(listOf("c", "a", "b"), dao.getAll().map { it.name })
    }
}
