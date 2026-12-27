package com.akvalentine.bigalarm.data

import android.database.Cursor
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.ExactAlarms
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingPlan
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The step to schema version 4 (plan milestone 5: the sync tables) on real SQLite, from real
 * version-3 data built from the checked-in `3.json`: alarms of every kind with their identities
 * (an empty origin too), what each has consumed, pending snoozes of every round, tombstones, ring
 * attempts and registrations. Every row of every version-3 table and the id sequence come through
 * unchanged, value for value; the sync tables are there, empty but for the one state row, whose
 * counter starts at the highest revision stored; the result is the schema of a new install; the
 * app's own build opens it; and the registrations the scheduler works out after the migration are
 * exactly the ones version 3 recorded and would have made. The watch holds the owner's real
 * alarms: a migration that lost or altered one would be the worst outcome there is.
 */
@RunWith(AndroidJUnit4::class)
class AlarmMigration4Test {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, AlarmDatabase::class.java)

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)
    private fun millis(t: ZonedDateTime) = t.toInstant().toEpochMilli()
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private val test = "migration4-test.db"
    private val fresh = "fresh-v4.db"

    @Before
    @After
    fun deleteDatabases() {
        listOf(test, fresh, AlarmDatabase.NAME).forEach { context.deleteDatabase(it) }
    }

    private val here = "a1b2c3d4-e5f6-4789-9abc-def012345678"
    private val there = "0f0e0d0c-0b0a-4908-8706-050403020100"
    private fun uuid(n: Int) = "%08x-1111-4111-8111-111111111111".format(n)

    /** One version-3 alarm row, every column (names invented). */
    private data class Row(
        val id: Long, val name: String, val hour: Int, val minute: Int, val enabled: Boolean, val repeatType: Int,
        val daysMask: Int = 0, val intervalDays: Int = 2, val anchorEpochDay: Long? = null, val vibrate: Boolean = true,
        val sound: Boolean = false, val snoozedUntil: Long? = null, val createdAt: Long, val snoozeMinutes: Int? = null,
        val ringUntilDismissed: Boolean = false, val uuid: String, val revision: Long = 1, val generation: Long = 1,
        val origin: String, val pinnedEpochDay: Long? = null, val consumedGeneration: Long? = null, val consumedThrough: Long? = null,
        val snoozeRootAt: Long? = null, val snoozeRound: Int = 0,
    )

    private val rows = listOf(
        Row(3, "Morning walk", 7, 30, true, 1, createdAt = 1_700_000_000_003, uuid = uuid(3), revision = 4, generation = 4, origin = here, consumedGeneration = 4, consumedThrough = millis(now.withHour(7).withMinute(30))),
        Row(4, "Weekday pills", 8, 0, true, 2, daysMask = 0b0011111, vibrate = false, sound = true, createdAt = 1_700_000_000_004, snoozeMinutes = 7, ringUntilDismissed = true, uuid = uuid(4), origin = here),
        Row(6, "Water the ferns", 9, 0, true, 3, intervalDays = 3, anchorEpochDay = day(2026, 12, 1), createdAt = 1_700_000_000_006, uuid = uuid(6), revision = 9, generation = 2, origin = there),
        Row(7, "Twin", 6, 0, true, 1, createdAt = 1_700_000_000_777, uuid = uuid(7), origin = here),
        Row(8, "Twin", 6, 0, true, 1, createdAt = 1_700_000_000_777, uuid = uuid(8), origin = here),
        Row(9, "Off daily", 22, 0, false, 1, createdAt = 1_700_000_000_009, uuid = uuid(9), revision = 2, generation = 2, origin = here),
        Row(10, "Snoozed daily", 10, 0, true, 1, snoozedUntil = millis(now.plusMinutes(5)), createdAt = 1_700_000_000_010, uuid = uuid(10), origin = here, consumedGeneration = 1, consumedThrough = millis(now.withMinute(0)), snoozeRootAt = millis(now.withMinute(0)), snoozeRound = 2),
        Row(11, "Snoozed off one-off", 10, 0, false, 0, snoozedUntil = millis(now.plusMinutes(8)), createdAt = 1_700_000_000_011, uuid = uuid(11), origin = here, snoozeRootAt = millis(now.plusMinutes(8)), snoozeRound = 1),
        Row(13, "Flight", 5, 45, true, 0, anchorEpochDay = day(2027, 3, 1), createdAt = 1_700_000_000_013, uuid = uuid(13), origin = here),
        Row(14, "Rang one-off", 8, 0, true, 0, createdAt = 1_700_000_000_014, uuid = uuid(14), origin = here, pinnedEpochDay = day(2026, 12, 22), consumedGeneration = 1, consumedThrough = millis(now.withHour(8).withMinute(0))),
        Row(16, "Nap later today", 11, 0, true, 0, createdAt = 1_700_000_000_016, uuid = uuid(16), origin = here, pinnedEpochDay = day(2026, 12, 22)),
        Row(21, "", 12, 0, true, 1, createdAt = 1_700_000_000_021, uuid = uuid(21), origin = ""),
        Row(22, "Say \"hi\" & 'bye' \\ ; -- DROP TABLE alarms", 12, 5, true, 2, daysMask = 0b1100000, createdAt = 1_700_000_000_022, uuid = uuid(22), revision = 30, generation = 30, origin = here),
        Row(23, "Coffee \u2615 and \uD83D\uDC8A pills", 12, 10, true, 1, createdAt = 1_700_000_000_023, uuid = uuid(23), origin = here),
        Row(24, "Very long ".repeat(60), 12, 15, true, 1, createdAt = 1_700_000_000_024, uuid = uuid(24), origin = here),
        Row(26, "Every other day, no anchor", 12, 25, true, 3, createdAt = 1_700_000_000_026, uuid = uuid(26), origin = here),
    )

    private fun Boolean.bit() = if (this) 1 else 0

    private fun seed(name: String, seeded: List<Row> = rows) {
        helper.createDatabase(name, 3).use { db ->
            for (r in seeded) {
                db.execSQL(
                    "INSERT INTO alarms (id, name, hour, minute, enabled, repeatType, daysMask, intervalDays, anchorEpochDay, vibrate, sound, " +
                        "snoozedUntil, createdAt, snoozeMinutes, ringUntilDismissed, uuid, revision, generation, origin, pinnedEpochDay, " +
                        "consumedGeneration, consumedThrough, snoozeRootAt, snoozeRound) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        r.id, r.name, r.hour, r.minute, r.enabled.bit(), r.repeatType, r.daysMask, r.intervalDays, r.anchorEpochDay, r.vibrate.bit(),
                        r.sound.bit(), r.snoozedUntil, r.createdAt, r.snoozeMinutes, r.ringUntilDismissed.bit(), r.uuid, r.revision, r.generation,
                        r.origin, r.pinnedEpochDay, r.consumedGeneration, r.consumedThrough, r.snoozeRootAt, r.snoozeRound,
                    ),
                )
            }
            if (seeded.isNotEmpty()) {
                db.execSQL("UPDATE sqlite_sequence SET seq = 40 WHERE name = 'alarms'")
                db.execSQL("INSERT INTO deleted_alarms (uuid, deletedAt, revision, origin) VALUES (?, ?, ?, ?)", arrayOf<Any?>(uuid(90), 1_799_000_000_000, 41, here))
                db.execSQL("INSERT INTO deleted_alarms (uuid, deletedAt, revision, origin) VALUES (?, ?, ?, ?)", arrayOf<Any?>(uuid(91), 1_799_000_000_001, 2, ""))
                // A ring in progress and one queued behind it, and what each alarm is registered for.
                db.execSQL("INSERT INTO ring_attempts VALUES (?, ?, ?, ?, ?, ?, ?, ?)", arrayOf<Any?>(uuid(3), 4, millis(now.withHour(7).withMinute(30)), 0, millis(now.withHour(7).withMinute(30)), 1, millis(now) - 1_000, 5))
                db.execSQL("INSERT INTO ring_attempts VALUES (?, ?, ?, ?, ?, ?, ?, ?)", arrayOf<Any?>(uuid(10), 1, millis(now.withMinute(0)), 1, millis(now.withMinute(0)) + 300_000, 0, null, 6))
            }
        }
    }

    private fun value(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_STRING -> c.getString(i)
        else -> c.getBlob(i).toList()
    }

    /** Every row of [table], every column, in a fixed order. */
    private fun table(db: SupportSQLiteDatabase, table: String, order: String): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        db.query("SELECT * FROM $table ORDER BY $order").use { c ->
            while (c.moveToNext()) out += (0 until c.columnCount).associate { c.getColumnName(it) to value(c, it) }
        }
        return out
    }

    private val version3Tables = listOf("alarms" to "id", "deleted_alarms" to "uuid", "ring_attempts" to "seq", "ring_registrations" to "alarmUuid", "sqlite_sequence" to "name")

    private fun everything(db: SupportSQLiteDatabase) = version3Tables.associate { (t, o) -> t to table(db, t, o) }

    private fun count(db: SupportSQLiteDatabase, table: String): Long = db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getLong(0) }

    private fun schema(db: SupportSQLiteDatabase): List<String> {
        val out = mutableListOf<String>()
        db.query("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY type, name").use { c ->
            while (c.moveToNext()) {
                val sql = c.getString(3)?.replace("`", "")?.replace("IF NOT EXISTS ", "")?.replace(Regex("\\s+"), " ")?.trim()
                out += "${c.getString(0)} ${c.getString(1)} on ${c.getString(2)}: $sql"
            }
        }
        return out
    }

    /** Registers what [db]'s scheduler works out at [now], into a recording registry; returns it by alarm uuid. */
    private fun registrations(db: AlarmDatabase): Map<String, Pair<AttemptKey, Long>> {
        val registered = linkedMapOf<String, Pair<AttemptKey, Long>>()
        val exact = object : ExactAlarms {
            override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
                registered[key.alarmUuid] = key to at.toInstant().toEpochMilli()
            }
            override fun cancel(key: AttemptKey) {
                if (registered[key.alarmUuid]?.first == key) registered.remove(key.alarmUuid)
            }
            override fun retireLegacy(alarmIds: Collection<Long>): Int = 0
        }
        runBlocking { AlarmScheduler(AlarmRepository(db.alarmDao()), exact) { now }.rescheduleAll() }
        return registered
    }

    @Test
    fun version3To4KeepsEveryRowOfEveryTableAndStartsTheCounterAtTheHighestRevision() {
        seed(test)
        val before = helper.runMigrationsAndValidate(test, 3, false).use { everything(it) }
        assertEquals("rows seeded", rows.size, before.getValue("alarms").size)
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db ->
            assertEquals("every row of every version-3 table, every value, and the id sequence", before, everything(db))
            assertEquals("one state row", 1L, count(db, "sync_state"))
            val state = table(db, "sync_state", "id").single()
            assertEquals("the counter starts at the highest revision (a tombstone's here)", 41L, state["counter"])
            assertEquals("no peer yet", null, state["peerOrigin"])
            assertEquals(0L, state["peerBootstrapped"])
            for (t in listOf("sync_outbox", "sync_actions", "sync_peer_views", "sync_staged")) assertEquals("$t is there and empty", 0L, count(db, t))
        }
    }

    @Test
    fun anEmptyVersion3DatabaseMigratesWithTheCounterAtZero() {
        seed(test, emptyList())
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db ->
            assertEquals(0L, count(db, "alarms"))
            assertEquals(0L, table(db, "sync_state", "id").single()["counter"])
        }
    }

    @Test
    fun theMigratedSchemaIsTheSchemaOfANewInstall() {
        val newInstall = Room.databaseBuilder(context, AlarmDatabase::class.java, fresh).build()
        val expected = try {
            schema(newInstall.openHelper.writableDatabase)
        } finally {
            newInstall.close()
        }
        seed(test)
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db -> assertEquals(expected, schema(db)) }
    }

    @Test
    fun registrationsAfterTheMigrationAreThoseOfVersion3() {
        seed(test)
        // What version 3's own code (the same scheduler, unchanged by this milestone) registers.
        val v3 = run {
            // The version-3 file, opened by nothing newer: the plan worked out from its rows directly.
            helper.runMigrationsAndValidate(test, 3, false).use { db ->
                table(db, "alarms", "id").associate { r ->
                    val entity = AlarmEntity(
                        id = r["id"] as Long, name = r["name"] as String, hour = (r["hour"] as Long).toInt(), minute = (r["minute"] as Long).toInt(),
                        enabled = r["enabled"] == 1L, repeatType = (r["repeatType"] as Long).toInt(), daysMask = (r["daysMask"] as Long).toInt(),
                        intervalDays = (r["intervalDays"] as Long).toInt(), anchorEpochDay = r["anchorEpochDay"] as Long?, vibrate = r["vibrate"] == 1L,
                        sound = r["sound"] == 1L, snoozedUntil = r["snoozedUntil"] as Long?, createdAt = r["createdAt"] as Long,
                        snoozeMinutes = (r["snoozeMinutes"] as Long?)?.toInt(), ringUntilDismissed = r["ringUntilDismissed"] == 1L,
                        uuid = r["uuid"] as String, revision = r["revision"] as Long, generation = r["generation"] as Long, origin = r["origin"] as String,
                        pinnedEpochDay = r["pinnedEpochDay"] as Long?, consumedGeneration = r["consumedGeneration"] as Long?,
                        consumedThrough = r["consumedThrough"] as Long?, snoozeRootAt = r["snoozeRootAt"] as Long?, snoozeRound = (r["snoozeRound"] as Long).toInt(),
                    )
                    entity.uuid to RingPlan.next(entity.toRingDefinition(), null, now, AlarmScheduler.DEFAULT_LATE_WINDOW_MILLIS)
                }.mapNotNull { (u, next) -> (next as? RingPlan.Next.Register)?.let { u to (it.key to it.dueAt) } }.toMap()
            }
        }
        assertTrue("the fixture registers something", v3.size >= 10)
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).close()
        val db = Room.databaseBuilder(context, AlarmDatabase::class.java, test).addMigrations(AlarmDatabase.MIGRATION_3_4).build()
        try {
            assertEquals("the same attempt, at the same instant, for every alarm", v3, registrations(db))
        } finally {
            db.close()
        }
    }

    @Test
    fun theAppsOwnBuildMigratesAVersion3FileAndKeepsItsAlarms() {
        seed(AlarmDatabase.NAME)
        val before = helper.runMigrationsAndValidate(AlarmDatabase.NAME, 3, false).use { everything(it) }
        val db = AlarmDatabase.build(context)
        try {
            val sqlite = db.openHelper.writableDatabase
            assertEquals(4, sqlite.version)
            assertEquals(before, everything(sqlite))
            assertEquals(41L, runBlocking { db.syncDao().state() }!!.counter)
        } finally {
            db.close()
        }
    }

    @Test
    fun everyVersionFromTheFirstReachesVersion4() {
        helper.createDatabase(test, 1).use { db ->
            db.execSQL(
                "INSERT INTO alarms (id, name, hour, minute, enabled, repeatType, daysMask, intervalDays, anchorEpochDay, vibrate, sound, snoozedUntil, createdAt) " +
                    "VALUES (5, 'From version 1', 6, 45, 1, 1, 0, 2, NULL, 1, 0, NULL, 1700000000005)",
            )
        }
        helper.runMigrationsAndValidate(test, 2, true, AlarmDatabase.MIGRATION_1_2).close()
        helper.runMigrationsAndValidate(test, 3, true, AlarmDatabase.migration2To3({ here }, { now })).close()
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db ->
            val row = table(db, "alarms", "id").single()
            assertEquals("From version 1", row["name"])
            assertEquals(5L, row["id"])
            assertEquals(1L, table(db, "sync_state", "id").single()["counter"])
        }
    }
}
