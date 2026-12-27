package com.akvalentine.bigalarm.phone

import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.data.RingAttemptEntity
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone app's graph writes every edit, and records every Dismiss, through the sync (plan
 * milestone 5, part A), as the watch's does: a saved alarm's revision is the sync counter's value,
 * a Dismiss through the phone's ringing coordinator is logged for the other device, and with no
 * transport the alarm is "only on this device" with nothing queued. An in-memory database.
 */
class SyncWiringTest {

    private val graph = testGraph()

    @After
    fun close() {
        graph.database.close()
    }

    @Test
    fun anEditAndADismissGoThroughTheSyncAndNothingIsQueued() = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(vibrate = true, sound = false, ringUntilDismissed = false))
            .update { it.copy(name = "Sync wiring", hour = 11, minute = 0, repeat = Repeat(RepeatType.DAILY)) }
        val id = (graph.writes.save(draft) as SaveOutcome.Saved).id
        val row = graph.database.alarmDao().get(id)!!
        assertEquals("the revision is the counter's value", graph.database.syncDao().state()!!.counter, row.revision)
        assertEquals(AlarmSyncStatus.OnlyHere, graph.sync.statusOf(row.uuid))
        // A ring of it a minute before the test's clock (an action more than two days old is forgotten at once).
        val at = fixedNow().toInstant().toEpochMilli() - 60_000
        val key = AttemptKey(OccurrenceKey(row.uuid, row.generation, at), 0)
        graph.database.alarmDao().putAttempt(RingAttemptEntity.from(Attempt(key, at, active = true, startedAt = at, seq = 1)))
        graph.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        assertEquals("the Dismiss is logged", listOf(row.uuid), graph.database.syncDao().actions().map { it.alarmUuid })
        assertTrue("no transport, no peer: nothing queued", graph.database.syncDao().outbox().isEmpty())
    }
}
