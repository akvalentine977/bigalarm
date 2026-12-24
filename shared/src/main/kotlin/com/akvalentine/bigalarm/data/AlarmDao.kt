package com.akvalentine.bigalarm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AlarmDao {
    @Query("SELECT * FROM alarms ORDER BY hour, minute, name")
    fun observeAll(): Flow<List<AlarmEntity>>

    @Query("SELECT * FROM alarms ORDER BY hour, minute, name")
    suspend fun getAll(): List<AlarmEntity>

    @Query("SELECT * FROM alarms WHERE id = :id")
    suspend fun get(id: Long): AlarmEntity?

    @Upsert
    suspend fun upsert(entity: AlarmEntity): Long

    /**
     * Writes the columns an alarm describes and leaves its identity columns as they are; returns
     * the number of rows changed (0 when there is no row [definition] `.id`).
     */
    @Update(entity = AlarmEntity::class)
    suspend fun updateDefinition(definition: AlarmDefinition): Int

    @Query("DELETE FROM alarms WHERE id = :id")
    suspend fun delete(id: Long)

    /** Bookkeeping: the scheduler switching off an expired one-off. Leaves the identity as it is. */
    @Query("UPDATE alarms SET enabled = :enabled, snoozedUntil = NULL WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    /**
     * The user's switch: on or off, any snooze cleared, as [setEnabled]; and, being a user change,
     * the next revision and a new generation, made on [origin], with the day [pinnedEpochDay].
     */
    @Query(
        "UPDATE alarms SET enabled = :enabled, snoozedUntil = NULL, revision = revision + 1, " +
            "generation = generation + 1, origin = :origin, pinnedEpochDay = :pinnedEpochDay WHERE id = :id",
    )
    suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?)

    /** Bookkeeping: a snooze. Leaves the identity as it is. */
    @Query("UPDATE alarms SET enabled = 1, snoozedUntil = :until WHERE id = :id")
    suspend fun setSnoozed(id: Long, until: Long)

    @Query("SELECT DISTINCT name FROM alarms WHERE name <> '' ORDER BY name")
    fun observeNames(): Flow<List<String>>

    /** A uuid that is already recorded as deleted keeps its first record. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTombstone(tombstone: DeletedAlarmEntity)

    @Query("SELECT * FROM deleted_alarms ORDER BY deletedAt, uuid")
    suspend fun getTombstones(): List<DeletedAlarmEntity>

    /**
     * Deletes alarm [id] and records its uuid as deleted, at [deletedAt] by [origin], in one
     * transaction: either both happen or neither does. No row, no tombstone.
     */
    @Transaction
    suspend fun deleteWithTombstone(id: Long, deletedAt: Long, origin: String) {
        val row = get(id) ?: return
        insertTombstone(DeletedAlarmEntity(uuid = row.uuid, deletedAt = deletedAt, revision = row.revision + 1, origin = origin))
        delete(id)
    }
}
