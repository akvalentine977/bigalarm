package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.data.DeletedAlarmEntity
import com.akvalentine.bigalarm.data.SyncActionEntity
import com.akvalentine.bigalarm.data.SyncDao
import com.akvalentine.bigalarm.data.SyncOutboxEntity
import com.akvalentine.bigalarm.data.SyncPeerViewEntity
import com.akvalentine.bigalarm.data.SyncStagedEntity
import com.akvalentine.bigalarm.data.SyncStateEntity
import com.akvalentine.bigalarm.data.Transactions

/**
 * In-memory [SyncDao] over the sync tables, beside a [FakeAlarmDao] for the alarm table (whose
 * tombstones [putTombstone] writes, as the real query writes `deleted_alarms`). Follows the SQL
 * of [SyncDao]: upserts replace by primary key, the lists come back in the queries' order.
 */
class MemorySyncDao(private val alarms: FakeAlarmDao) : SyncDao {
    var stateRow: SyncStateEntity? = null
    val outboxRows = sortedMapOf<String, SyncOutboxEntity>()
    val actionRows = linkedMapOf<String, SyncActionEntity>()
    val viewRows = sortedMapOf<String, SyncPeerViewEntity>()
    val stagedRows = sortedMapOf<String, SyncStagedEntity>()

    override suspend fun state(): SyncStateEntity? = stateRow
    override suspend fun putState(state: SyncStateEntity) {
        stateRow = state
    }

    override suspend fun outbox(): List<SyncOutboxEntity> = outboxRows.values.toList()
    override suspend fun enqueue(entry: SyncOutboxEntity) {
        outboxRows[entry.entryKey] = entry
    }
    override suspend fun dequeue(key: String) {
        outboxRows.remove(key)
    }
    override suspend fun clearOutbox() = outboxRows.clear()

    override suspend fun actions(): List<SyncActionEntity> =
        actionRows.values.sortedWith(compareBy({ it.stampCounter }, { it.stampOrigin }, { it.eventId }))
    override suspend fun putAction(action: SyncActionEntity) {
        actionRows[action.eventId] = action
    }
    override suspend fun removeAction(eventId: String) {
        actionRows.remove(eventId)
    }

    override suspend fun peerViews(): List<SyncPeerViewEntity> = viewRows.values.toList()
    override suspend fun putPeerView(view: SyncPeerViewEntity) {
        viewRows[view.alarmUuid] = view
    }
    override suspend fun removePeerView(uuid: String) {
        viewRows.remove(uuid)
    }
    override suspend fun clearPeerViews() = viewRows.clear()

    override suspend fun staged(): List<SyncStagedEntity> = stagedRows.values.toList()
    override suspend fun putStaged(staged: SyncStagedEntity) {
        stagedRows[staged.alarmUuid] = staged
    }
    override suspend fun clearStaged() = stagedRows.clear()

    override suspend fun putTombstone(tombstone: DeletedAlarmEntity) = alarms.replaceTombstone(tombstone)

    override suspend fun highestRevision(): Long? =
        (alarms.getAll().map { it.revision } + alarms.getTombstones().map { it.revision }).maxOrNull()

    fun snapshot(): List<Any?> = listOf(stateRow, outboxRows.toMap(), actionRows.toMap(), viewRows.toMap(), stagedRows.toMap())

    @Suppress("UNCHECKED_CAST")
    fun restore(snapshot: List<Any?>) {
        stateRow = snapshot[0] as SyncStateEntity?
        outboxRows.clear(); outboxRows.putAll(snapshot[1] as Map<String, SyncOutboxEntity>)
        actionRows.clear(); actionRows.putAll(snapshot[2] as Map<String, SyncActionEntity>)
        viewRows.clear(); viewRows.putAll(snapshot[3] as Map<String, SyncPeerViewEntity>)
        stagedRows.clear(); stagedRows.putAll(snapshot[4] as Map<String, SyncStagedEntity>)
    }
}

/** Thrown by a test to stand for the process dying at that point: nothing after it runs. */
class ProcessDeath(where: String) : RuntimeException("process died: $where")

/**
 * [Transactions] over one device's in-memory stores: everything written inside a block is put
 * back if it throws. A nested block joins the outer one, as Room's do. [failNextCommit], when
 * set, makes the next outermost block throw it after all its writes, before it would commit.
 */
class MemoryTransactions(private val alarms: FakeAlarmDao, private val sync: MemorySyncDao) : Transactions {
    private var depth = 0
    var failNextCommit: Exception? = null
    var commits = 0
        private set

    override suspend fun <T> run(block: suspend () -> T): T {
        if (depth > 0) return block()
        val alarmsBefore = alarms.snapshot()
        val syncBefore = sync.snapshot()
        depth++
        try {
            val result = block()
            failNextCommit?.let {
                failNextCommit = null
                throw it
            }
            commits++
            return result
        } catch (e: Throwable) {
            alarms.restore(alarmsBefore)
            sync.restore(syncBefore)
            throw e
        } finally {
            depth--
        }
    }
}
