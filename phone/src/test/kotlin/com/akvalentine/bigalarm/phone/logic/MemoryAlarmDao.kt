package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.data.AlarmDao
import com.akvalentine.bigalarm.data.AlarmDefinition
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.DeletedAlarmEntity
import com.akvalentine.bigalarm.data.RingAttemptEntity
import com.akvalentine.bigalarm.data.RingRegistrationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * An in-memory [AlarmDao] for the phone's JVM tests: the alarm rows and tombstones, following the
 * SQL in [AlarmDao] for every query the phone's writes reach (Room's upsert returns the new id for
 * an insert and -1 for an update). The ring bookkeeping is never reached by the phone in part A,
 * so those calls fail the test. [writes] records every write, so a test can assert that a refused
 * save wrote nothing.
 */
class MemoryAlarmDao : AlarmDao {
    private val rows = MutableStateFlow<Map<Long, AlarmEntity>>(emptyMap())
    private val deleted = mutableMapOf<String, DeletedAlarmEntity>()
    private var nextId = 1L

    val writes = mutableListOf<String>()

    fun row(id: Long): AlarmEntity? = rows.value[id]

    /** Replaces row [id] as another writer would, raising its revision as a user change does. */
    fun changeUnderneath(id: Long, transform: (AlarmEntity) -> AlarmEntity) {
        val row = rows.value.getValue(id)
        rows.value = rows.value + (id to transform(row).copy(revision = row.revision + 1, generation = row.generation + 1))
    }

    /** Removes row [id] as another writer would. */
    fun deleteUnderneath(id: Long) {
        rows.value = rows.value - id
    }

    private fun sorted() = rows.value.values.sortedWith(compareBy({ it.hour }, { it.minute }, { it.name }))

    override fun observeAll(): Flow<List<AlarmEntity>> = rows.map { sorted() }

    override suspend fun getAll(): List<AlarmEntity> = sorted()

    override suspend fun get(id: Long): AlarmEntity? = rows.value[id]

    override suspend fun upsert(entity: AlarmEntity): Long {
        writes += "upsert ${entity.id}"
        if (entity.id != 0L && entity.id in rows.value) {
            check(rows.value.values.none { it.id != entity.id && it.uuid == entity.uuid }) { "UNIQUE constraint failed: alarms.uuid" }
            rows.value = rows.value + (entity.id to entity)
            return -1L
        }
        if (rows.value.values.any { it.uuid == entity.uuid }) return -1L
        val id = if (entity.id == 0L) nextId++ else entity.id.also { nextId = maxOf(nextId, it + 1) }
        rows.value = rows.value + (id to entity.copy(id = id))
        return id
    }

    override suspend fun updateDefinition(definition: AlarmDefinition): Int {
        writes += "updateDefinition ${definition.id}"
        val row = rows.value[definition.id] ?: return 0
        rows.value = rows.value + (row.id to row.copy(
            name = definition.name, hour = definition.hour, minute = definition.minute, enabled = definition.enabled,
            repeatType = definition.repeatType, daysMask = definition.daysMask, intervalDays = definition.intervalDays,
            anchorEpochDay = definition.anchorEpochDay, vibrate = definition.vibrate, sound = definition.sound,
            snoozedUntil = definition.snoozedUntil, createdAt = definition.createdAt, snoozeMinutes = definition.snoozeMinutes,
            ringUntilDismissed = definition.ringUntilDismissed,
        ))
        return 1
    }

    override suspend fun delete(id: Long) {
        writes += "delete $id"
        rows.value = rows.value - id
    }

    override suspend fun setEnabled(id: Long, enabled: Boolean) {
        writes += "setEnabled $id $enabled"
        val row = rows.value[id] ?: return
        rows.value = rows.value + (id to row.copy(enabled = enabled, snoozedUntil = null, snoozeRootAt = null, snoozeRound = 0))
    }

    override suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) {
        writes += "setEnabledByUser $id $enabled"
        val row = rows.value[id] ?: return
        rows.value = rows.value + (id to row.copy(
            enabled = enabled, snoozedUntil = null, snoozeRootAt = null, snoozeRound = 0,
            consumedGeneration = null, consumedThrough = null, revision = row.revision + 1,
            generation = row.generation + 1, origin = origin, pinnedEpochDay = pinnedEpochDay,
        ))
    }

    override suspend fun setSnoozed(id: Long, until: Long) = unexpected("setSnoozed")

    override suspend fun markConsumed(uuid: String, generation: Long, nominalAt: Long): Int = unexpected("markConsumed")

    override suspend fun consumeSnooze(uuid: String, generation: Long, rootAt: Long, round: Int): Int = unexpected("consumeSnooze")

    override suspend fun putSnooze(uuid: String, generation: Long, rootAt: Long, round: Int, until: Long): Int = unexpected("putSnooze")

    override suspend fun clearSnooze(uuid: String) = unexpected("clearSnooze")

    override suspend fun getAttempts(): List<RingAttemptEntity> = unexpected("getAttempts")

    override suspend fun putAttempt(attempt: RingAttemptEntity) = unexpected("putAttempt")

    override suspend fun removeAttempt(uuid: String, generation: Long, nominalAt: Long, round: Int) = unexpected("removeAttempt")

    override suspend fun getRegistrations(): List<RingRegistrationEntity> = unexpected("getRegistrations")

    override suspend fun putRegistration(registration: RingRegistrationEntity) = unexpected("putRegistration")

    override suspend fun removeRegistration(uuid: String) = unexpected("removeRegistration")

    override fun observeNames(): Flow<List<String>> = rows.map { r -> r.values.map { it.name }.filter { it.isNotEmpty() }.distinct().sorted() }

    override suspend fun insertTombstone(tombstone: DeletedAlarmEntity) {
        writes += "insertTombstone ${tombstone.uuid}"
        deleted.putIfAbsent(tombstone.uuid, tombstone)
    }

    override suspend fun getTombstones(): List<DeletedAlarmEntity> = deleted.values.sortedWith(compareBy({ it.deletedAt }, { it.uuid }))

    /** The phone registers nothing with the system in part A, so nothing may reach ring bookkeeping. */
    private fun unexpected(call: String): Nothing = throw AssertionError("the phone reached ring bookkeeping: $call")
}
