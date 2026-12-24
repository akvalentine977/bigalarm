package com.akvalentine.bigalarm.data

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.StoredAlarm
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * Thin mapping layer between Room and the pure-Kotlin [Alarm] model. No limit on the number of alarms.
 *
 * Every row has an identity ([AlarmIdentity]). The user's writes give it explicitly ([store],
 * [setEnabledByUser], [delete]); `AlarmActions` decides what it is. The writes that know only an
 * [Alarm] ([upsert], [setEnabled], [setSnoozed]) are bookkeeping and leave it as it is.
 */
class AlarmRepository(private val dao: AlarmDao) {

    fun observeAll(): Flow<List<Alarm>> = dao.observeAll().map { rows -> rows.map { it.toAlarm() } }

    fun observeNames(): Flow<List<String>> = dao.observeNames()

    suspend fun getAll(): List<Alarm> = dao.getAll().map { it.toAlarm() }

    suspend fun get(id: Long): Alarm? = dao.get(id)?.toAlarm()

    /** Every alarm with its identity, in the list's order. */
    suspend fun getAllStored(): List<StoredAlarm> = dao.getAll().map { it.toStored() }

    suspend fun getStored(id: Long): StoredAlarm? = dao.get(id)?.toStored()

    /**
     * Writes [alarm] and leaves the stored identity as it is: the bookkeeping write after an alarm
     * fires. Returns the id. A row that does not exist (a new alarm, or one deleted meanwhile) is
     * inserted, as it always was, and then needs an identity of its own: it gets a new uuid at
     * revision 1, with no origin, since no user made it. The app's own new alarms go through
     * [store] instead.
     */
    suspend fun upsert(alarm: Alarm): Long {
        val stamped = stamped(alarm)
        if (stamped.id != 0L && dao.updateDefinition(AlarmEntity.from(stamped).definition()) > 0) return stamped.id
        return store(stamped, AlarmIdentity.first(UUID.randomUUID().toString(), origin = "", pinnedEpochDay = null))
    }

    /**
     * Inserts or updates [alarm] with exactly [identity]; returns the id (new rows get a generated
     * id). A new row whose uuid is already stored is refused with an exception instead of being
     * silently dropped, which is what Room's upsert would do with it.
     */
    suspend fun store(alarm: Alarm, identity: AlarmIdentity): Long {
        val rowId = dao.upsert(AlarmEntity.from(stamped(alarm), identity))
        if (alarm.id != 0L) return alarm.id
        check(rowId != -1L) { "an alarm with uuid ${identity.uuid} is already stored" }
        return rowId
    }

    private fun stamped(alarm: Alarm): Alarm =
        if (alarm.createdAt == 0L) alarm.copy(createdAt = System.currentTimeMillis()) else alarm

    /** Deletes alarm [id] and records its uuid as deleted, in one transaction. */
    suspend fun delete(id: Long, deletedAt: Long, origin: String) = dao.deleteWithTombstone(id, deletedAt, origin)

    /** The deleted definitions, oldest first. */
    suspend fun tombstones(): List<DeletedAlarmEntity> = dao.getTombstones()

    /** Bookkeeping: the scheduler switching off an expired one-off. */
    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    /** The user's switch; see [AlarmDao.setEnabledByUser]. */
    suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) =
        dao.setEnabledByUser(id, enabled, origin, pinnedEpochDay)

    suspend fun setSnoozed(id: Long, untilEpochMillis: Long) = dao.setSnoozed(id, untilEpochMillis)
}
