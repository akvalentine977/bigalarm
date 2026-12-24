package com.akvalentine.bigalarm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.akvalentine.bigalarm.core.RingEffect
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

    /**
     * Sets the switch and clears any snooze, leaving the identity as it is. The scheduler used it to
     * switch off an expired one-off; since schema version 3 that is recorded as consumed instead
     * ([markConsumed]), so nothing in the app calls this any more.
     */
    @Query("UPDATE alarms SET enabled = :enabled, snoozedUntil = NULL, snoozeRootAt = NULL, snoozeRound = 0 WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    /**
     * The user's switch: on or off, any snooze cleared, as [setEnabled]; and, being a user change,
     * the next revision and a new generation (so nothing is consumed in it yet), made on [origin],
     * with the day [pinnedEpochDay].
     */
    @Query(
        "UPDATE alarms SET enabled = :enabled, snoozedUntil = NULL, snoozeRootAt = NULL, snoozeRound = 0, " +
            "consumedGeneration = NULL, consumedThrough = NULL, revision = revision + 1, " +
            "generation = generation + 1, origin = :origin, pinnedEpochDay = :pinnedEpochDay WHERE id = :id",
    )
    suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?)

    /**
     * Bookkeeping: a snooze until [until], an occurrence of its own. Leaves the identity and the
     * user's switch as they are: a one-off that has rung shows as off and still rings its snooze.
     */
    @Query("UPDATE alarms SET snoozedUntil = :until, snoozeRootAt = :until, snoozeRound = 1 WHERE id = :id")
    suspend fun setSnoozed(id: Long, until: Long)

    // ---- The bookkeeping of rings (schema version 3); see core/RingReducer.kt ----

    /**
     * Records the occurrence at [nominalAt] of generation [generation] as consumed, unless a later
     * one already is. Only ever an update: an alarm deleted meanwhile is not brought back, and a
     * change made meanwhile (a new generation) is not touched.
     */
    @Query(
        "UPDATE alarms SET consumedGeneration = :generation, consumedThrough = :nominalAt WHERE uuid = :uuid " +
            "AND generation = :generation AND (consumedGeneration IS NOT :generation OR consumedThrough IS NULL OR consumedThrough < :nominalAt)",
    )
    suspend fun markConsumed(uuid: String, generation: Long, nominalAt: Long): Int

    /** Clears the pending snooze if it is still the attempt ([rootAt], [round]) of generation [generation]. */
    @Query(
        "UPDATE alarms SET snoozedUntil = NULL, snoozeRootAt = NULL, snoozeRound = 0 WHERE uuid = :uuid AND generation = :generation " +
            "AND snoozedUntil IS NOT NULL AND COALESCE(snoozeRootAt, snoozedUntil) = :rootAt AND MAX(snoozeRound, 1) = :round",
    )
    suspend fun consumeSnooze(uuid: String, generation: Long, rootAt: Long, round: Int): Int

    /** A pending snooze: the attempt ([rootAt], [round]) of generation [generation], due [until]. */
    @Query(
        "UPDATE alarms SET snoozedUntil = :until, snoozeRootAt = :rootAt, snoozeRound = :round " +
            "WHERE uuid = :uuid AND generation = :generation",
    )
    suspend fun putSnooze(uuid: String, generation: Long, rootAt: Long, round: Int, until: Long): Int

    @Query("UPDATE alarms SET snoozedUntil = NULL, snoozeRootAt = NULL, snoozeRound = 0 WHERE uuid = :uuid")
    suspend fun clearSnooze(uuid: String)

    @Query("SELECT * FROM ring_attempts ORDER BY seq")
    suspend fun getAttempts(): List<RingAttemptEntity>

    @Upsert
    suspend fun putAttempt(attempt: RingAttemptEntity)

    @Query("DELETE FROM ring_attempts WHERE alarmUuid = :uuid AND generation = :generation AND nominalAt = :nominalAt AND round = :round")
    suspend fun removeAttempt(uuid: String, generation: Long, nominalAt: Long, round: Int)

    @Query("SELECT * FROM ring_registrations ORDER BY alarmUuid")
    suspend fun getRegistrations(): List<RingRegistrationEntity>

    @Upsert
    suspend fun putRegistration(registration: RingRegistrationEntity)

    @Query("DELETE FROM ring_registrations WHERE alarmUuid = :uuid")
    suspend fun removeRegistration(uuid: String)

    /**
     * Carries out the persistent [effects] of one ringing decision in one transaction: either all
     * of them are written or none is. Registrations are left to the scheduler, which works them out
     * from what this writes.
     */
    @Transaction
    suspend fun applyRing(effects: List<RingEffect>) {
        for (effect in effects) {
            when (effect) {
                is RingEffect.PersistConsumed -> {
                    val root = effect.key.root
                    if (effect.key.round == 0) {
                        markConsumed(root.alarmUuid, root.generation, root.nominalAt)
                    } else {
                        consumeSnooze(root.alarmUuid, root.generation, root.nominalAt, effect.key.round)
                    }
                }
                is RingEffect.PersistAttempt -> putAttempt(RingAttemptEntity.from(effect.attempt))
                is RingEffect.RemoveAttempt -> effect.key.let { removeAttempt(it.root.alarmUuid, it.root.generation, it.root.nominalAt, it.round) }
                is RingEffect.PersistSnooze -> effect.key.let { putSnooze(it.root.alarmUuid, it.root.generation, it.root.nominalAt, it.round, effect.dueAt) }
                is RingEffect.ClearSnooze -> clearSnooze(effect.uuid)
                else -> Unit
            }
        }
    }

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
