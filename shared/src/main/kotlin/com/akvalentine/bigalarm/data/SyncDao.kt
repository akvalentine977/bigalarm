package com.akvalentine.bigalarm.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.withTransaction

/**
 * The sync tables of schema version 4 (see `SyncEntities.kt`). Only the sync runner
 * (`alarm/SyncRunner.kt`) writes them, inside one transaction per decision ([Transactions]),
 * together with the alarm rows the decision changes. A newer tombstone replaces an older one of
 * the same uuid here ([putTombstone]); the app's own deletes still go through
 * [AlarmDao.deleteWithTombstone] when there is no sync.
 */
@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_state WHERE id = 0")
    suspend fun state(): SyncStateEntity?

    @Upsert
    suspend fun putState(state: SyncStateEntity)

    @Query("SELECT * FROM sync_outbox ORDER BY entryKey")
    suspend fun outbox(): List<SyncOutboxEntity>

    @Upsert
    suspend fun enqueue(entry: SyncOutboxEntity)

    @Query("DELETE FROM sync_outbox WHERE entryKey = :key")
    suspend fun dequeue(key: String)

    @Query("DELETE FROM sync_outbox")
    suspend fun clearOutbox()

    @Query("SELECT * FROM sync_actions ORDER BY stampCounter, stampOrigin, eventId")
    suspend fun actions(): List<SyncActionEntity>

    @Upsert
    suspend fun putAction(action: SyncActionEntity)

    @Query("DELETE FROM sync_actions WHERE eventId = :eventId")
    suspend fun removeAction(eventId: String)

    @Query("SELECT * FROM sync_peer_views ORDER BY alarmUuid")
    suspend fun peerViews(): List<SyncPeerViewEntity>

    @Upsert
    suspend fun putPeerView(view: SyncPeerViewEntity)

    @Query("DELETE FROM sync_peer_views WHERE alarmUuid = :uuid")
    suspend fun removePeerView(uuid: String)

    @Query("DELETE FROM sync_peer_views")
    suspend fun clearPeerViews()

    @Query("SELECT * FROM sync_staged ORDER BY alarmUuid")
    suspend fun staged(): List<SyncStagedEntity>

    @Upsert
    suspend fun putStaged(staged: SyncStagedEntity)

    @Query("DELETE FROM sync_staged")
    suspend fun clearStaged()

    /** Writes [tombstone], replacing an older one of the same uuid (the conflict policy decided it wins). */
    @Upsert
    suspend fun putTombstone(tombstone: DeletedAlarmEntity)

    /** The highest revision of any alarm or tombstone; the counter starts above it. */
    @Query("SELECT MAX(m) FROM (SELECT MAX(revision) AS m FROM alarms UNION ALL SELECT MAX(revision) AS m FROM deleted_alarms)")
    suspend fun highestRevision(): Long?
}

/**
 * Runs a block as one transaction: either everything it wrote is kept or nothing is. Room's
 * ([RoomTransactions]) in the apps; tests pass one over their in-memory stores.
 */
interface Transactions {
    suspend fun <T> run(block: suspend () -> T): T

    companion object {
        /** No transaction of its own: for callers whose every write is already one (the default before sync). */
        val None: Transactions = object : Transactions {
            override suspend fun <T> run(block: suspend () -> T): T = block()
        }
    }
}

/** A transaction of [database]; nested ones join the outer one. */
class RoomTransactions(private val database: RoomDatabase) : Transactions {
    override suspend fun <T> run(block: suspend () -> T): T = database.withTransaction { block() }
}
