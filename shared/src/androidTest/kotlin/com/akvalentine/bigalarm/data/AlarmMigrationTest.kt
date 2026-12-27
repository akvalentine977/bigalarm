package com.akvalentine.bigalarm.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.ExactAlarms
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The step to schema version 3 on real SQLite (plan milestone 3, item 1, and row M1 as far as this
 * part reaches), from the checked-in schemas of versions 1 and 2: every row and every value of
 * every column that was there is kept, ids and the id sequence included; every row gets its own
 * well-formed uuid, revision 1, generation 1 and this install's origin; an undated one-off that is
 * switched on is pinned to the day the schedule rings it; the deleted-alarms table is there and
 * empty; the uuid is unique; the result is the same schema a new install gets; it opens through the
 * app's own [AlarmDatabase.build] and keeps its uuids from one opening to the next; a migration that
 * fails part-way leaves version 2 as it was; and a database this code cannot migrate is refused,
 * never emptied. Since part B of milestone 3 version 3 also holds the bookkeeping of rings: nothing
 * is consumed after the migration, every pending snooze (also that of a switched-off one-off) is
 * the first snooze of an occurrence at its own instant and is registered there under its own key,
 * and the tables of due attempts and registrations are there and empty.
 *
 * Runs in this module's own test app, so its databases are not the watch app's.
 */
@RunWith(AndroidJUnit4::class)
class AlarmMigrationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, AlarmDatabase::class.java)

    private val zone: ZoneId = ZoneId.of("America/New_York")

    /** Tuesday 22 Dec 2026, 10:15 in New York: the "now" the migration is given. */
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)
    private fun millis(t: ZonedDateTime) = t.toInstant().toEpochMilli()
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private val origin = "a1b2c3d4-e5f6-4789-9abc-def012345678"
    private val test = "migration-test.db"
    private val fresh = "fresh-v3.db"
    private val names = listOf(test, fresh, AlarmDatabase.NAME)

    @Before
    @After
    fun deleteDatabases() {
        names.forEach { context.deleteDatabase(it) }
    }

    // ---- The rows: every kind the watch can hold (names invented) ----

    private val once = 0
    private val daily = 1
    private val weekly = 2
    private val everyN = 3

    /** One row of version 2, every column given. */
    private data class Row(
        val id: Long,
        val name: String,
        val hour: Int,
        val minute: Int,
        val enabled: Boolean,
        val repeatType: Int,
        val daysMask: Int = 0,
        val intervalDays: Int = 2,
        val anchorEpochDay: Long? = null,
        val vibrate: Boolean = true,
        val sound: Boolean = false,
        val snoozedUntil: Long? = null,
        val createdAt: Long,
        val snoozeMinutes: Int? = null,
        val ringUntilDismissed: Boolean = false,
    )

    private val rows = listOf(
        Row(3, "Morning walk", 7, 30, true, daily, createdAt = 1_700_000_000_003),
        Row(4, "Weekday pills", 8, 0, true, weekly, daysMask = 0b0011111, vibrate = false, sound = true, createdAt = 1_700_000_000_004, snoozeMinutes = 7, ringUntilDismissed = true),
        Row(6, "Water the ferns", 9, 0, true, everyN, intervalDays = 3, anchorEpochDay = day(2026, 12, 1), createdAt = 1_700_000_000_006),
        Row(7, "Twin", 6, 0, true, daily, createdAt = 1_700_000_000_777),
        Row(8, "Twin", 6, 0, true, daily, createdAt = 1_700_000_000_777),
        Row(9, "Off daily", 22, 0, false, daily, createdAt = 1_700_000_000_009),
        Row(10, "Snoozed daily", 10, 0, true, daily, snoozedUntil = millis(now.plusMinutes(5)), createdAt = 1_700_000_000_010),
        Row(11, "Snoozed off one-off", 10, 0, false, once, snoozedUntil = millis(now.plusMinutes(8)), createdAt = 1_700_000_000_011),
        Row(12, "Stale snooze", 7, 0, true, daily, snoozedUntil = millis(now.minusDays(1)), createdAt = 1_700_000_000_012),
        Row(13, "Flight", 5, 45, true, once, anchorEpochDay = day(2027, 3, 1), createdAt = 1_700_000_000_013),
        Row(14, "Dentist", 8, 0, true, once, anchorEpochDay = day(2026, 1, 10), createdAt = 1_700_000_000_014),
        Row(15, "Dentist, cancelled", 8, 0, false, once, anchorEpochDay = day(2026, 1, 10), createdAt = 1_700_000_000_015),
        Row(16, "Nap later today", 11, 0, true, once, createdAt = 1_700_000_000_016),
        Row(17, "Nap earlier", 9, 0, true, once, createdAt = 1_700_000_000_017),
        Row(18, "Nap right now", 10, 15, true, once, createdAt = 1_700_000_000_018),
        Row(19, "Nap off", 11, 0, false, once, createdAt = 1_700_000_000_019),
        Row(20, "Snoozed on one-off", 10, 0, true, once, snoozedUntil = millis(now.plusMinutes(5)), createdAt = 1_700_000_000_020),
        Row(21, "", 12, 0, true, daily, createdAt = 1_700_000_000_021),
        Row(22, "Say \"hi\" & 'bye' \\ ; -- DROP TABLE alarms", 12, 5, true, weekly, daysMask = 0b1100000, createdAt = 1_700_000_000_022),
        Row(23, "Coffee \u2615 and \uD83D\uDC8A pills", 12, 10, true, daily, createdAt = 1_700_000_000_023),
        Row(24, "Very long ".repeat(60), 12, 15, true, daily, createdAt = 1_700_000_000_024),
        Row(25, "No days", 12, 20, true, weekly, daysMask = 0, createdAt = 1_700_000_000_025),
        Row(26, "Every other day, no anchor", 12, 25, true, everyN, intervalDays = 2, createdAt = 1_700_000_000_026),
    )

    /** The day each switched-on undated one-off is pinned to at [now] (10:15); none for the rest. */
    private val expectedPins = mapOf(
        16L to day(2026, 12, 22), // 11:00 is still ahead today
        17L to day(2026, 12, 23), // 09:00 has passed: tomorrow
        18L to day(2026, 12, 23), // 10:15 is now, not after it: tomorrow
        20L to day(2026, 12, 23), // the snooze is ignored: the regular time is tomorrow
    )

    private val v1Columns = listOf(
        "id", "name", "hour", "minute", "enabled", "repeatType", "daysMask", "intervalDays",
        "anchorEpochDay", "vibrate", "sound", "snoozedUntil", "createdAt",
    )
    private val v2Columns = v1Columns + listOf("snoozeMinutes", "ringUntilDismissed")

    private fun Boolean.bit() = if (this) 1 else 0

    private fun insert(db: SupportSQLiteDatabase, row: Row, version: Int) {
        val values = mutableListOf<Any?>(
            row.id, row.name, row.hour, row.minute, row.enabled.bit(), row.repeatType, row.daysMask, row.intervalDays,
            row.anchorEpochDay, row.vibrate.bit(), row.sound.bit(), row.snoozedUntil, row.createdAt,
        )
        val columns = if (version == 1) v1Columns else v2Columns
        if (version >= 2) values.addAll(listOf(row.snoozeMinutes, row.ringUntilDismissed.bit()))
        db.execSQL(
            "INSERT INTO alarms (${columns.joinToString()}) VALUES (${columns.joinToString { "?" }})",
            values.toTypedArray(),
        )
    }

    /** Every row's values in [columns], typed as SQLite holds them, in id order. */
    private fun snapshot(db: SupportSQLiteDatabase, columns: List<String>): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        db.query("SELECT ${columns.joinToString { "`$it`" }} FROM alarms ORDER BY id").use { c ->
            while (c.moveToNext()) {
                out += columns.indices.associate { i ->
                    columns[i] to when (c.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> null
                        android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        android.database.Cursor.FIELD_TYPE_STRING -> c.getString(i)
                        else -> c.getBlob(i).toList()
                    }
                }
            }
        }
        return out
    }

    private fun sequence(db: SupportSQLiteDatabase): Long =
        db.query("SELECT seq FROM sqlite_sequence WHERE name = 'alarms'").use { c -> if (c.moveToFirst()) c.getLong(0) else -1 }

    private fun count(db: SupportSQLiteDatabase, table: String): Long =
        db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getLong(0) }

    private fun schema(db: SupportSQLiteDatabase): List<String> {
        val out = mutableListOf<String>()
        db.query("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY type, name").use { c ->
            while (c.moveToNext()) {
                // SQLite keeps each statement as written; the forms differ only in quoting.
                val sql = c.getString(3)?.replace("`", "")?.replace("IF NOT EXISTS ", "")?.replace(Regex("\\s+"), " ")?.trim()
                out += "${c.getString(0)} ${c.getString(1)} on ${c.getString(2)}: $sql"
            }
        }
        return out
    }

    private val uuidV4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    /** Seeds [name] at [version] with [seeded] and a sequence past the highest id, as after deletes. */
    private fun seed(name: String, version: Int, seeded: List<Row> = rows): Pair<List<Map<String, Any?>>, Long> {
        helper.createDatabase(name, version).use { db ->
            seeded.forEach { insert(db, it, version) }
            if (seeded.isNotEmpty()) db.execSQL("UPDATE sqlite_sequence SET seq = 40 WHERE name = 'alarms'")
            return snapshot(db, if (version == 1) v1Columns else v2Columns) to sequence(db)
        }
    }

    private fun migration(at: ZonedDateTime = now) = AlarmDatabase.migration2To3({ origin }, { at })

    /** Everything a migrated database must show; [before] holds the old columns' values. */
    private fun assertMigrated(db: SupportSQLiteDatabase, before: List<Map<String, Any?>>, sequenceBefore: Long, columns: List<String>) {
        assertEquals("same ids, same values in every column that was there", before, snapshot(db, columns))
        assertEquals("the id sequence, so no deleted id is ever reused", sequenceBefore, sequence(db))
        val identities = snapshot(db, listOf("id", "uuid", "revision", "generation", "origin", "pinnedEpochDay"))
        val uuids = identities.map { it["uuid"] as String }
        for (row in identities) {
            assertTrue("row ${row["id"]}: a well-formed version-4 uuid, was ${row["uuid"]}", uuidV4.matches(row["uuid"] as String))
            assertEquals("row ${row["id"]}: revision", 1L, row["revision"])
            assertEquals("row ${row["id"]}: generation", 1L, row["generation"])
            assertEquals("row ${row["id"]}: origin", origin, row["origin"])
            assertEquals("row ${row["id"]}: pinned day", expectedPins[row["id"]], row["pinnedEpochDay"])
        }
        assertEquals("pairwise distinct uuids", uuids.size, uuids.toSet().size)
        assertEquals("deleted_alarms exists and is empty", 0L, count(db, "deleted_alarms"))
        // Part B: the bookkeeping of rings.
        val rings = snapshot(db, listOf("id", "snoozedUntil", "consumedGeneration", "consumedThrough", "snoozeRootAt", "snoozeRound"))
        for (row in rings) {
            assertNull("row ${row["id"]}: nothing consumed", row["consumedGeneration"])
            assertNull("row ${row["id"]}: nothing consumed", row["consumedThrough"])
            assertEquals("row ${row["id"]}: a snooze is its own occurrence", row["snoozedUntil"], row["snoozeRootAt"])
            assertEquals("row ${row["id"]}: the first snooze of it", if (row["snoozedUntil"] != null) 1L else 0L, row["snoozeRound"])
        }
        assertEquals("ring_attempts exists and is empty", 0L, count(db, "ring_attempts"))
        assertEquals("ring_registrations exists and is empty", 0L, count(db, "ring_registrations"))
        if (uuids.size >= 2) {
            try {
                db.execSQL("UPDATE alarms SET uuid = ? WHERE id = ?", arrayOf(uuids[0], identities[1]["id"]))
                fail("a second row with the same uuid was accepted")
            } catch (expected: SQLiteConstraintException) {
                // The unique index on uuid.
            }
        }
    }

    // ---- 2 to 3 ----

    @Test
    fun version2To3KeepsEveryRowAndValueAndGivesEachItsOwnIdentity() {
        val (before, seq) = seed(test, 2)
        assertEquals("rows seeded", rows.size, before.size)
        helper.runMigrationsAndValidate(test, 3, true, migration()).use { db ->
            assertMigrated(db, before, seq, v2Columns)
            val twins = snapshot(db, listOf("id", "uuid")).filter { it["id"] == 7L || it["id"] == 8L }.map { it["uuid"] }
            assertEquals("the twins have two uuids", 2, twins.toSet().size)
        }
    }

    @Test
    fun version1To2To3KeepsEveryRowAndValue() {
        val (before, seq) = seed(test, 1)
        helper.runMigrationsAndValidate(test, 2, true, AlarmDatabase.MIGRATION_1_2).use { db ->
            val atTwo = snapshot(db, v2Columns)
            assertEquals("version 1's columns unchanged by 1 to 2", before, snapshot(db, v1Columns))
            assertTrue("the new columns at their defaults", atTwo.all { it["snoozeMinutes"] == null && it["ringUntilDismissed"] == 0L })
        }
        helper.runMigrationsAndValidate(test, 3, true, migration()).use { db ->
            assertMigrated(db, before, seq, v1Columns)
        }
    }

    @Test
    fun anEmptyTableMigrates() {
        val (before, seq) = seed(test, 2, seeded = emptyList())
        helper.runMigrationsAndValidate(test, 3, true, migration()).use { db ->
            assertMigrated(db, before, seq, v2Columns)
            assertEquals(0L, count(db, "alarms"))
        }
    }

    @Test
    fun undatedOneOffsArePinnedAcrossMidnightAndInASpringForwardGap() {
        val newYearsEve = ZonedDateTime.of(2026, 12, 31, 23, 50, 0, 0, zone)
        val pinned = listOf(
            Row(1, "Before midnight", 23, 55, true, once, createdAt = 1),
            Row(2, "After midnight", 0, 5, true, once, createdAt = 2),
            Row(3, "At now", 23, 50, true, once, createdAt = 3),
        )
        seed(test, 2, pinned)
        helper.runMigrationsAndValidate(test, 3, true, migration(newYearsEve)).use { db ->
            assertEquals(
                listOf(day(2026, 12, 31), day(2027, 1, 1), day(2027, 1, 1)),
                snapshot(db, listOf("pinnedEpochDay")).map { it["pinnedEpochDay"] },
            )
        }
        context.deleteDatabase(test)
        // 14 Mar 2027 in New York: 02:00 to 03:00 does not exist; 02:30 rings at 03:30 that day.
        seed(test, 2, listOf(Row(1, "In the gap", 2, 30, true, once, createdAt = 1)))
        helper.runMigrationsAndValidate(test, 3, true, migration(ZonedDateTime.of(2027, 3, 14, 1, 30, 0, 0, zone))).use { db ->
            assertEquals(day(2027, 3, 14), snapshot(db, listOf("pinnedEpochDay")).single()["pinnedEpochDay"])
        }
    }

    // ---- Same schema as a new install ----

    @Test
    fun theMigratedSchemaIsTheSchemaOfANewInstall() {
        val newInstall = Room.databaseBuilder(context, AlarmDatabase::class.java, fresh).build()
        val expected = try {
            schema(newInstall.openHelper.writableDatabase)
        } finally {
            newInstall.close()
        }
        // Since schema version 4 a new install is at version 4: the path goes on through 3 to 4.
        seed(test, 2)
        helper.runMigrationsAndValidate(test, 3, true, migration()).close()
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db ->
            assertEquals("from version 2", expected, schema(db))
        }
        context.deleteDatabase(test)
        seed(test, 1)
        helper.runMigrationsAndValidate(test, 2, true, AlarmDatabase.MIGRATION_1_2).close()
        helper.runMigrationsAndValidate(test, 3, true, migration()).close()
        helper.runMigrationsAndValidate(test, 4, true, AlarmDatabase.MIGRATION_3_4).use { db ->
            assertEquals("from version 1", expected, schema(db))
        }
    }

    // ---- Through the app's own build path ----

    private fun identities(db: AlarmDatabase): List<Pair<Long, AlarmIdentity>> =
        runBlocking { db.alarmDao().getAll() }.map { it.id to it.toIdentity() }.sortedBy { it.first }

    @Test
    fun theAppsOwnBuildMigratesValidatesAndKeepsTheUuidsFromOneOpeningToTheNext() {
        val (before, _) = seed(AlarmDatabase.NAME, 2)
        val first = AlarmDatabase.build(context)
        val opened = try {
            identities(first).also {
                // Room checks the migrated schema against the entities when it opens the file.
                assertEquals("values kept", before, snapshot(first.openHelper.writableDatabase, v2Columns))
            }
        } finally {
            first.close()
        }
        assertEquals("every row", rows.map { it.id }, opened.map { it.first })
        assertTrue("origin is this install's", opened.all { it.second.origin == DeviceOrigin.of(context).id() })
        val second = AlarmDatabase.build(context)
        try {
            assertEquals("same identities after closing and opening again", opened, identities(second))
            assertEquals("schema version (through 3 to 4)", 4, second.openHelper.readableDatabase.version)
        } finally {
            second.close()
        }
    }

    // ---- Failure is safe ----

    @Test
    fun aMigrationThatFailsPartWayLeavesVersion2AsItWas() {
        val (before, seq) = seed(test, 2)
        val failing = Room.databaseBuilder(context, AlarmDatabase::class.java, test)
            .addMigrations(AlarmDatabase.MIGRATION_1_2, AlarmDatabase.migration2To3({ origin }, { throw IllegalStateException("no clock (injected)") }), AlarmDatabase.MIGRATION_3_4)
            .build()
        try {
            failing.openHelper.writableDatabase
            fail("the migration should have failed")
        } catch (e: Exception) {
            assertTrue("the injected failure, was $e", generateSequence<Throwable>(e) { it.cause }.any { it.message == "no clock (injected)" })
        } finally {
            failing.close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(test).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals("still version 2", 2, raw.version)
            raw.rawQuery("PRAGMA table_info(alarms)", null).use { c ->
                val columns = mutableListOf<String>()
                while (c.moveToNext()) columns += c.getString(c.getColumnIndexOrThrow("name"))
                assertEquals("version 2's columns only: the ALTERs were rolled back", v2Columns, columns)
            }
            raw.rawQuery("SELECT name FROM sqlite_master WHERE name IN ('deleted_alarms', 'index_alarms_uuid', 'ring_attempts', 'ring_registrations')", null).use { c ->
                assertFalse("no new table or index", c.moveToFirst())
            }
        }
        helper.runMigrationsAndValidate(test, 3, true, migration()).use { db ->
            assertMigrated(db, before, seq, v2Columns)
        }
    }

    /** An origin id that cannot be stored must not stop the database opening: the rows get none. */
    @Test
    fun anOriginThatCannotBeStoredDoesNotStopTheMigration() {
        seed(test, 2)
        val noOrigin = AlarmDatabase.migration2To3({ throw IOException("no origin (injected)") }, { now })
        helper.runMigrationsAndValidate(test, 3, true, noOrigin).use { db ->
            db.query("SELECT COUNT(*), SUM(`origin` = ''), COUNT(DISTINCT `uuid`), MIN(`revision`), MIN(`generation`) FROM `alarms`").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue("the fixture has rows", c.getInt(0) > 0)
                assertEquals("every row migrated, with no origin", c.getInt(0), c.getInt(1))
                assertEquals("every row its own uuid", c.getInt(0), c.getInt(2))
                assertEquals("revision 1", 1, c.getInt(3))
                assertEquals("generation 1", 1, c.getInt(4))
            }
        }
    }

    @Test
    fun aDatabaseThisCodeCannotMigrateIsRefusedAndKept() {
        // A file from a later version (or any version without a migration path) must make the app
        // fail to open it. Were a destructive fallback ever added, it would be emptied instead.
        helper.createDatabase(AlarmDatabase.NAME, 3).use { db ->
            db.execSQL(
                "INSERT INTO alarms (id, name, hour, minute, enabled, repeatType, daysMask, intervalDays, vibrate, sound, createdAt, uuid, revision, generation, origin) " +
                    "VALUES (5, 'Keep me', 7, 0, 1, 1, 0, 2, 1, 0, 1, '${"0".repeat(8)}-0000-4000-8000-${"0".repeat(12)}', 1, 1, '')",
            )
            db.version = 99
        }
        val real = AlarmDatabase.build(context)
        try {
            real.openHelper.writableDatabase
            fail("a database of version 99 was opened by version 3's code")
        } catch (expected: IllegalStateException) {
            // Room: "A migration from 99 to 3 was required but not found."
        } finally {
            real.close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(AlarmDatabase.NAME).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals("version untouched", 99, raw.version)
            raw.rawQuery("SELECT name FROM alarms", null).use { c ->
                assertTrue("the row is still there", c.moveToFirst())
                assertEquals("Keep me", c.getString(0))
            }
        }
    }

    /**
     * Plan item 2, "Migrate valid pending snoozes explicitly, including disabled one-offs with
     * future snoozes": after the migration each pending snooze is registered at its own instant
     * under a key of its own, the switched-off one-off's too; a stale one is not, and a one-off that
     * version 2 switched off after it rang stays off and registers nothing.
     */
    @Test
    fun pendingSnoozesAreRegisteredAtTheirInstantAfterTheMigration() {
        seed(test, 2)
        helper.runMigrationsAndValidate(test, 3, true, migration()).close()
        val db = Room.databaseBuilder(context, AlarmDatabase::class.java, test).addMigrations(AlarmDatabase.MIGRATION_3_4).build()
        try {
            val repository = AlarmRepository(db.alarmDao())
            val registered = mutableMapOf<Long, Pair<AttemptKey, Long>>()
            val exact = object : ExactAlarms {
                override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
                    registered[alarmId] = key to at.toInstant().toEpochMilli()
                }
                override fun cancel(key: AttemptKey) {
                    registered.values.removeAll { it.first == key }
                }
                override fun retireLegacy(alarmIds: Collection<Long>): Int = 0
            }
            runBlocking { AlarmScheduler(repository, exact) { now }.rescheduleAll() }
            val uuids = runBlocking { db.alarmDao().getAll() }.associate { it.id to it.uuid }
            for (id in listOf(10L, 11L, 20L)) {
                val until = rows.single { it.id == id }.snoozedUntil!!
                assertEquals("row $id", AttemptKey(OccurrenceKey(uuids.getValue(id), 1, until), 1) to until, registered[id])
            }
            assertEquals("the stale snooze's alarm rings at its time tomorrow", millis(now.withHour(7).withMinute(0).plusDays(1)), registered[12L]!!.second)
            assertNull("an off one-off without a snooze registers nothing", registered[19L])
            assertNull("nor the cancelled past one", registered[15L])
            assertEquals("and the registrations are recorded", registered.size, runBlocking { db.alarmDao().getRegistrations() }.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun theOldColumnsKeepTheirMeaningForAlarm() {
        // The migrated rows read back as the same alarms the app read before.
        seed(test, 2)
        helper.runMigrationsAndValidate(test, 3, true, migration()).close()
        val db = Room.databaseBuilder(context, AlarmDatabase::class.java, test).addMigrations(AlarmDatabase.MIGRATION_3_4).build()
        try {
            val read = runBlocking { db.alarmDao().getAll() }.associateBy { it.id }
            for (row in rows) {
                val alarm = read.getValue(row.id).toAlarm()
                assertEquals(row.name, alarm.name)
                assertEquals(row.snoozedUntil, alarm.snoozedUntil)
                assertEquals(row.enabled, alarm.enabled)
                assertEquals(row.anchorEpochDay, alarm.repeat.anchorEpochDay)
            }
            assertNull("no stray row", read[1L])
        } finally {
            db.close()
        }
    }
}
