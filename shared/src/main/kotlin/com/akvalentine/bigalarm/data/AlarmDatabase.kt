package com.akvalentine.bigalarm.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.Schedule
import java.time.DateTimeException
import java.time.ZonedDateTime

/**
 * The app's database, `alarms.db`. Every schema version since the first is in `shared/schemas/`,
 * and each step from one to the next is an explicit [Migration] here. There is no destructive
 * fallback anywhere: a database this code cannot migrate makes the app fail to open it, which
 * leaves the owner's alarms on disk, rather than being wiped.
 *
 * Version 3 is complete with both parts of plan milestone 3: the identity of each alarm and the
 * table of deleted alarms (part A), and the bookkeeping of rings (part B): what each alarm has
 * consumed, which attempt a pending snooze is, the attempts that are due and which attempt each
 * alarm is registered for.
 */
@Database(
    entities = [AlarmEntity::class, DeletedAlarmEntity::class, RingAttemptEntity::class, RingRegistrationEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class AlarmDatabase : RoomDatabase() {
    abstract fun alarmDao(): AlarmDao

    companion object {
        const val NAME = "alarms.db"

        /** Version 2 adds per-alarm snooze length and the ring-until-dismissed flag. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE alarms ADD COLUMN snoozeMinutes INTEGER")
                db.execSQL("ALTER TABLE alarms ADD COLUMN ringUntilDismissed INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * A random version-4 UUID in canonical lowercase form, made by SQLite itself. Each call of
         * `randomblob` and `random` is evaluated again for every row (they are not constant), so
         * every row gets 122 random bits of its own: two rows that look the same still get two
         * uuids. The version digit is the literal 4, the variant digit one of 8, 9, a or b.
         */
        private const val RANDOM_UUID_SQL =
            "lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || " +
                "substr(lower(hex(randomblob(2))), 2) || '-' || substr('89ab', 1 + (random() & 3), 1) || " +
                "substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))"

        /**
         * Version 3 gives every alarm an identity (plan milestone 3, items 1 and 2; see
         * [com.akvalentine.bigalarm.core.AlarmIdentity]), adds the table of deleted alarms, and
         * the bookkeeping of rings (items 3 to 5; see [com.akvalentine.bigalarm.core.RingPlan]).
         *
         * Only columns and tables are added: ALTER TABLE ADD COLUMN leaves every existing row,
         * value, id and the id sequence as they are, which rebuilding the table would have to
         * copy. Each row then gets its own random uuid (made in SQL), revision 1, generation 1 and
         * this install's [origin]; an undated one-off that is switched on is pinned to the day the
         * schedule rings it, by [Schedule.pinnedDay] at [clock]'s now. Only then is the uuid made
         * unique. Nothing is recorded as consumed: an alarm that version 2 switched off after it
         * rang stays off, as the user saw it. Every pending snooze, also one of a switched-off
         * one-off, becomes the first snooze of an occurrence of its own (its root is its own
         * instant), so it rings at the same instant under a key of its own; whether it is still due
         * is decided when it is registered, as for any snooze. Room runs a migration inside the
         * transaction that opens the database, so a failure anywhere leaves version 2 untouched.
         * The statements are those Room itself uses for version 3 (`schemas/.../3.json`), so a
         * migrated database is the same as a new one.
         *
         * Nothing here can fail but the database itself: the origin id is read with a fallback, a
         * row whose day cannot be worked out is left unpinned, and the clock the app passes
         * ([ZonedDateTime.now]) does not throw.
         */
        fun migration2To3(origin: () -> String, clock: () -> ZonedDateTime): Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `uuid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `revision` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `generation` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `origin` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `pinnedEpochDay` INTEGER")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `consumedGeneration` INTEGER")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `consumedThrough` INTEGER")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `snoozeRootAt` INTEGER")
                db.execSQL("ALTER TABLE `alarms` ADD COLUMN `snoozeRound` INTEGER NOT NULL DEFAULT 0")
                // The origin id lives in a file. If that file cannot be read or made, the rows get
                // no origin (as bookkeeping rows do) rather than the migration failing: a database
                // that will not open is an alarm that will not ring.
                val originId = try {
                    origin()
                } catch (e: Exception) {
                    ""
                }
                db.execSQL(
                    "UPDATE `alarms` SET `uuid` = $RANDOM_UUID_SQL, `revision` = 1, `generation` = 1, `origin` = ?",
                    arrayOf(originId),
                )
                // Pending snoozes, explicitly: each is the first snooze of an occurrence at its own instant.
                db.execSQL("UPDATE `alarms` SET `snoozeRootAt` = `snoozedUntil`, `snoozeRound` = 1 WHERE `snoozedUntil` IS NOT NULL")
                // The pins, worked out by the schedule's own rule. Read first, then written.
                val now = clock()
                val pins = mutableListOf<Pair<Long, Long>>()
                db.query("SELECT `id`, `hour`, `minute`, `repeatType` FROM `alarms` WHERE `enabled` = 1 AND `anchorEpochDay` IS NULL").use { c ->
                    while (c.moveToNext()) {
                        // A row with an hour or minute out of range has no day; it stays unpinned.
                        val alarm = Alarm(
                            hour = c.getInt(1),
                            minute = c.getInt(2),
                            enabled = true,
                            repeat = Repeat(type = AlarmEntity.repeatTypeOf(c.getInt(3))),
                        )
                        val day = try {
                            Schedule.pinnedDay(alarm, now)
                        } catch (e: DateTimeException) {
                            null
                        }
                        day?.let { pins += c.getLong(0) to it }
                    }
                }
                for ((id, day) in pins) {
                    db.execSQL("UPDATE `alarms` SET `pinnedEpochDay` = ? WHERE `id` = ?", arrayOf<Any>(day, id))
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_alarms_uuid` ON `alarms` (`uuid`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `deleted_alarms` (`uuid` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, " +
                        "`revision` INTEGER NOT NULL, `origin` TEXT NOT NULL, PRIMARY KEY(`uuid`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ring_attempts` (`alarmUuid` TEXT NOT NULL, `generation` INTEGER NOT NULL, " +
                        "`nominalAt` INTEGER NOT NULL, `round` INTEGER NOT NULL, `dueAt` INTEGER NOT NULL, `active` INTEGER NOT NULL, " +
                        "`startedAt` INTEGER, `seq` INTEGER NOT NULL, PRIMARY KEY(`alarmUuid`, `generation`, `nominalAt`, `round`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ring_registrations` (`alarmUuid` TEXT NOT NULL, `generation` INTEGER NOT NULL, " +
                        "`nominalAt` INTEGER NOT NULL, `round` INTEGER NOT NULL, `dueAt` INTEGER NOT NULL, PRIMARY KEY(`alarmUuid`))",
                )
            }
        }

        fun build(context: Context): AlarmDatabase = build(context, DeviceOrigin.of(context))

        /** The app's database, its origin id recorded on the rows a migration gives an identity. */
        fun build(context: Context, origin: DeviceOrigin): AlarmDatabase =
            Room.databaseBuilder(context.applicationContext, AlarmDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, migration2To3(origin::id, ZonedDateTime::now))
                .build()
    }
}
