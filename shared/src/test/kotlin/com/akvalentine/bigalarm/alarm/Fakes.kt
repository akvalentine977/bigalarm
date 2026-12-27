package com.akvalentine.bigalarm.alarm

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
 * In-memory [AlarmDao] that records every write, so tests can assert that a refused action wrote
 * nothing. Follows Room's contracts: `@Upsert` returns the new row id for an insert and -1 for an
 * update, and the UPDATE queries do what their SQL in [AlarmDao] says. The uuid is unique as in
 * the real table: an upsert of a new row whose uuid another row has writes nothing and returns -1
 * (Room's insert fails, and its fallback update finds no row), and an update to another row's
 * uuid throws. [deleteWithTombstone] and [applyRing] run as transactions: if anything in them
 * throws, every row, tombstone, attempt and registration is put back as it was. The ring
 * bookkeeping queries do what their SQL in [AlarmDao] says.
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
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(enabled = enabled, snoozedUntil = null, snoozeRootAt = null, snoozeRound = 0)) }
    }

    override suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) {
        record("setEnabledByUser $id $enabled")
        rows.value[id]?.let {
            val switched = it.copy(
                enabled = enabled,
                snoozedUntil = null,
                snoozeRootAt = null,
                snoozeRound = 0,
                consumedGeneration = null,
                consumedThrough = null,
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
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(snoozedUntil = until, snoozeRootAt = until, snoozeRound = 1)) }
    }

    // ---- The bookkeeping of rings ----

    private val attempts = MutableStateFlow<Map<List<Any>, RingAttemptEntity>>(emptyMap())
    private val registrationRows = MutableStateFlow<Map<String, RingRegistrationEntity>>(emptyMap())

    /** The registrations recorded, by alarm uuid. */
    val registrations: Map<String, RingRegistrationEntity> get() = registrationRows.value

    /** The due attempts, in queue order. */
    val attemptRows: List<RingAttemptEntity> get() = attempts.value.values.sortedBy { it.seq }

    private fun RingAttemptEntity.id(): List<Any> = listOf(alarmUuid, generation, nominalAt, round)

    private fun updateWhere(uuid: String, write: String, change: (AlarmEntity) -> AlarmEntity?): Int {
        record(write)
        var n = 0
        rows.value = rows.value.mapValues { (_, row) ->
            if (row.uuid != uuid) row else change(row)?.also { n++ } ?: row
        }
        return n
    }

    override suspend fun markConsumed(uuid: String, generation: Long, nominalAt: Long): Int =
        updateWhere(uuid, "markConsumed ${uuid.take(8)} $generation $nominalAt") { row ->
            val later = row.consumedGeneration == generation && row.consumedThrough != null && row.consumedThrough!! >= nominalAt
            if (row.generation != generation || later) null else row.copy(consumedGeneration = generation, consumedThrough = nominalAt)
        }

    override suspend fun consumeSnooze(uuid: String, generation: Long, rootAt: Long, round: Int): Int =
        updateWhere(uuid, "consumeSnooze ${uuid.take(8)}") { row ->
            val until = row.snoozedUntil
            if (row.generation != generation || until == null || (row.snoozeRootAt ?: until) != rootAt || maxOf(row.snoozeRound, 1) != round) {
                null
            } else {
                row.copy(snoozedUntil = null, snoozeRootAt = null, snoozeRound = 0)
            }
        }

    override suspend fun putSnooze(uuid: String, generation: Long, rootAt: Long, round: Int, until: Long): Int =
        updateWhere(uuid, "putSnooze ${uuid.take(8)}") { row ->
            if (row.generation != generation) null else row.copy(snoozedUntil = until, snoozeRootAt = rootAt, snoozeRound = round)
        }

    override suspend fun clearSnooze(uuid: String) {
        updateWhere(uuid, "clearSnooze ${uuid.take(8)}") { it.copy(snoozedUntil = null, snoozeRootAt = null, snoozeRound = 0) }
    }

    override suspend fun getAttempts(): List<RingAttemptEntity> = attemptRows

    override suspend fun putAttempt(attempt: RingAttemptEntity) {
        record("putAttempt")
        attempts.value = attempts.value + (attempt.id() to attempt)
    }

    override suspend fun removeAttempt(uuid: String, generation: Long, nominalAt: Long, round: Int) {
        record("removeAttempt")
        val id = listOf<Any>(uuid, generation, nominalAt, round)
        attempts.value = attempts.value.filterKeys { it != id }
    }

    override suspend fun getRegistrations(): List<RingRegistrationEntity> = registrationRows.value.values.sortedBy { it.alarmUuid }

    override suspend fun putRegistration(registration: RingRegistrationEntity) {
        registrationRows.value = registrationRows.value + (registration.alarmUuid to registration)
    }

    override suspend fun removeRegistration(uuid: String) {
        registrationRows.value = registrationRows.value - uuid
    }

    /** When set, the next [applyRing] throws this after its writes (a failure injected by a test). */
    var failNextApplyRing: Exception? = null

    override suspend fun applyRing(effects: List<com.akvalentine.bigalarm.core.RingEffect>) {
        transaction {
            super.applyRing(effects)
            failNextApplyRing?.let {
                failNextApplyRing = null
                throw it
            }
        }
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

    /** What `SyncDao.putTombstone` does here: writes [tombstone] over any of its uuid. */
    fun replaceTombstone(tombstone: DeletedAlarmEntity) {
        record("putTombstone ${tombstone.uuid}")
        deleted.value = deleted.value + (tombstone.uuid to tombstone)
    }

    /** Everything stored, for a test's own transaction (`MemoryTransactions`) to put back. */
    fun snapshot(): List<Any> = listOf(rows.value, deleted.value, attempts.value, registrationRows.value, nextId)

    @Suppress("UNCHECKED_CAST")
    fun restore(snapshot: List<Any>) {
        rows.value = snapshot[0] as Map<Long, AlarmEntity>
        deleted.value = snapshot[1] as Map<String, DeletedAlarmEntity>
        attempts.value = snapshot[2] as Map<List<Any>, RingAttemptEntity>
        registrationRows.value = snapshot[3] as Map<String, RingRegistrationEntity>
        nextId = snapshot[4] as Long
    }

    private suspend fun <R> transaction(block: suspend () -> R): R {
        check(openTransaction == null) { "transactions do not nest here" }
        val rowsBefore = rows.value
        val deletedBefore = deleted.value
        val attemptsBefore = attempts.value
        val log = mutableListOf<String>()
        openTransaction = log
        try {
            val result = block()
            committedTransactions += log.toList()
            return result
        } catch (e: Throwable) {
            rows.value = rowsBefore
            deleted.value = deletedBefore
            attempts.value = attemptsBefore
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

    override suspend fun cancel(alarmId: Long) {
        cancels += alarmId
    }
}

/** The origin id the tests' [AlarmActions] record for this install. */
const val TEST_ORIGIN = "0f0e0d0c-0b0a-4908-8706-050403020100"
