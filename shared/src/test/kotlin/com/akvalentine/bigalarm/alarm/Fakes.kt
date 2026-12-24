package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.data.AlarmDao
import com.akvalentine.bigalarm.data.AlarmDefinition
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.DeletedAlarmEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [AlarmDao] that records every write, so tests can assert that a refused action wrote
 * nothing. Follows Room's contracts: `@Upsert` returns the new row id for an insert and -1 for an
 * update, and the UPDATE queries do what their SQL in [AlarmDao] says. The uuid is unique as in
 * the real table: an upsert of a new row whose uuid another row has writes nothing and returns -1
 * (Room's insert fails, and its fallback update finds no row), and an update to another row's
 * uuid throws. [deleteWithTombstone] runs as a transaction: if anything in it throws, every row
 * and tombstone is put back as it was.
 */
class FakeAlarmDao : AlarmDao {
    private val rows = MutableStateFlow<Map<Long, AlarmEntity>>(emptyMap())
    private val deleted = MutableStateFlow<Map<String, DeletedAlarmEntity>>(emptyMap())
    private var nextId = 1L

    /** Every write, in order, e.g. "upsert 1", "setEnabled 1 true". */
    val writes = mutableListOf<String>()

    /** The writes of each transaction that committed, in order. */
    val committedTransactions = mutableListOf<List<String>>()
    private var openTransaction: MutableList<String>? = null

    /** When set, the next [delete] throws this instead of deleting (a failure injected by a test). */
    var failNextDelete: Exception? = null

    private fun record(write: String) {
        writes += write
        openTransaction?.add(write)
    }

    /** Seeds a row without counting it as a write by the code under test. */
    fun seed(entity: AlarmEntity): Long {
        val id = if (entity.id == 0L) nextId++ else entity.id.also { nextId = maxOf(nextId, it + 1) }
        rows.value = rows.value + (id to entity.copy(id = id))
        return id
    }

    fun row(id: Long): AlarmEntity? = rows.value[id]

    val count: Int get() = rows.value.size

    /** The tombstones, oldest first, as [getTombstones] returns them. */
    val tombstones: List<DeletedAlarmEntity> get() = deleted.value.values.sortedWith(compareBy({ it.deletedAt }, { it.uuid }))

    private fun sorted(): List<AlarmEntity> =
        rows.value.values.sortedWith(compareBy({ it.hour }, { it.minute }, { it.name }))

    private fun uuidTakenByAnother(entity: AlarmEntity, id: Long): Boolean =
        rows.value.values.any { it.id != id && it.uuid == entity.uuid }

    override fun observeAll(): Flow<List<AlarmEntity>> = rows.map { sorted() }

    override suspend fun getAll(): List<AlarmEntity> = sorted()

    override suspend fun get(id: Long): AlarmEntity? = rows.value[id]

    override suspend fun upsert(entity: AlarmEntity): Long {
        record("upsert ${entity.id}")
        return if (entity.id == 0L || entity.id !in rows.value) {
            if (uuidTakenByAnother(entity, entity.id)) return -1L
            val id = if (entity.id == 0L) nextId++ else entity.id
            rows.value = rows.value + (id to entity.copy(id = id))
            id
        } else {
            check(!uuidTakenByAnother(entity, entity.id)) { "UNIQUE constraint failed: alarms.uuid" }
            rows.value = rows.value + (entity.id to entity)
            -1L
        }
    }

    override suspend fun updateDefinition(definition: AlarmDefinition): Int {
        record("updateDefinition ${definition.id}")
        val old = rows.value[definition.id] ?: return 0
        val d = definition
        val updated = old.copy(
            name = d.name, hour = d.hour, minute = d.minute, enabled = d.enabled, repeatType = d.repeatType,
            daysMask = d.daysMask, intervalDays = d.intervalDays, anchorEpochDay = d.anchorEpochDay,
            vibrate = d.vibrate, sound = d.sound, snoozedUntil = d.snoozedUntil, createdAt = d.createdAt,
            snoozeMinutes = d.snoozeMinutes, ringUntilDismissed = d.ringUntilDismissed,
        )
        rows.value = rows.value + (d.id to updated)
        return 1
    }

    override suspend fun delete(id: Long) {
        failNextDelete?.let {
            failNextDelete = null
            throw it
        }
        record("delete $id")
        rows.value = rows.value - id
    }

    override suspend fun setEnabled(id: Long, enabled: Boolean) {
        record("setEnabled $id $enabled")
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(enabled = enabled, snoozedUntil = null)) }
    }

    override suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) {
        record("setEnabledByUser $id $enabled")
        rows.value[id]?.let {
            val switched = it.copy(
                enabled = enabled,
                snoozedUntil = null,
                revision = it.revision + 1,
                generation = it.generation + 1,
                origin = origin,
                pinnedEpochDay = pinnedEpochDay,
            )
            rows.value = rows.value + (id to switched)
        }
    }

    override suspend fun setSnoozed(id: Long, until: Long) {
        record("setSnoozed $id")
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(enabled = true, snoozedUntil = until)) }
    }

    override fun observeNames(): Flow<List<String>> =
        rows.map { all -> all.values.map { it.name }.filter { it.isNotEmpty() }.distinct().sorted() }

    override suspend fun insertTombstone(tombstone: DeletedAlarmEntity) {
        record("tombstone ${tombstone.uuid}")
        if (tombstone.uuid !in deleted.value) deleted.value = deleted.value + (tombstone.uuid to tombstone)
    }

    override suspend fun getTombstones(): List<DeletedAlarmEntity> = tombstones

    override suspend fun deleteWithTombstone(id: Long, deletedAt: Long, origin: String) =
        transaction { super.deleteWithTombstone(id, deletedAt, origin) }

    private suspend fun <R> transaction(block: suspend () -> R): R {
        check(openTransaction == null) { "transactions do not nest here" }
        val rowsBefore = rows.value
        val deletedBefore = deleted.value
        val log = mutableListOf<String>()
        openTransaction = log
        try {
            val result = block()
            committedTransactions += log.toList()
            return result
        } catch (e: Throwable) {
            rows.value = rowsBefore
            deleted.value = deletedBefore
            throw e
        } finally {
            openTransaction = null
        }
    }
}

/** [SystemAlarms] that only counts calls, so tests can assert nothing was cancelled or rescheduled. */
class RecordingSystemAlarms : SystemAlarms {
    var reschedules = 0
        private set
    val cancels = mutableListOf<Long>()

    override suspend fun rescheduleAll() {
        reschedules++
    }

    override fun cancel(alarmId: Long) {
        cancels += alarmId
    }
}

/** The origin id the tests' [AlarmActions] record for this install. */
const val TEST_ORIGIN = "0f0e0d0c-0b0a-4908-8706-050403020100"
