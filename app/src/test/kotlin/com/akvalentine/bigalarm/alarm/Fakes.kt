package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.data.AlarmDao
import com.akvalentine.bigalarm.data.AlarmEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [AlarmDao] that records every write, so tests can assert that a refused action wrote
 * nothing. Follows Room's contracts: `@Upsert` returns the new row id for an insert and -1 for an
 * update, and the two UPDATE queries do what their SQL in [AlarmDao] says.
 */
class FakeAlarmDao : AlarmDao {
    private val rows = MutableStateFlow<Map<Long, AlarmEntity>>(emptyMap())
    private var nextId = 1L

    /** Every write, in order, e.g. "upsert 1", "setEnabled 1 true". */
    val writes = mutableListOf<String>()

    /** Seeds a row without counting it as a write by the code under test. */
    fun seed(entity: AlarmEntity): Long {
        val id = if (entity.id == 0L) nextId++ else entity.id.also { nextId = maxOf(nextId, it + 1) }
        rows.value = rows.value + (id to entity.copy(id = id))
        return id
    }

    fun row(id: Long): AlarmEntity? = rows.value[id]

    val count: Int get() = rows.value.size

    private fun sorted(): List<AlarmEntity> =
        rows.value.values.sortedWith(compareBy({ it.hour }, { it.minute }, { it.name }))

    override fun observeAll(): Flow<List<AlarmEntity>> = rows.map { sorted() }

    override suspend fun getAll(): List<AlarmEntity> = sorted()

    override suspend fun get(id: Long): AlarmEntity? = rows.value[id]

    override suspend fun upsert(entity: AlarmEntity): Long {
        writes += "upsert ${entity.id}"
        return if (entity.id == 0L || entity.id !in rows.value) {
            val id = if (entity.id == 0L) nextId++ else entity.id
            rows.value = rows.value + (id to entity.copy(id = id))
            id
        } else {
            rows.value = rows.value + (entity.id to entity)
            -1L
        }
    }

    override suspend fun delete(id: Long) {
        writes += "delete $id"
        rows.value = rows.value - id
    }

    override suspend fun setEnabled(id: Long, enabled: Boolean) {
        writes += "setEnabled $id $enabled"
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(enabled = enabled, snoozedUntil = null)) }
    }

    override suspend fun setSnoozed(id: Long, until: Long) {
        writes += "setSnoozed $id"
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(enabled = true, snoozedUntil = until)) }
    }

    override fun observeNames(): Flow<List<String>> =
        rows.map { all -> all.values.map { it.name }.filter { it.isNotEmpty() }.distinct().sorted() }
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
