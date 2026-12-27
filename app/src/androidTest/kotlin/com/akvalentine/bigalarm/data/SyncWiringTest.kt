package com.akvalentine.bigalarm.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.WriteResult
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The watch app's own graph writes every edit, and records every Dismiss, through the sync
 * (plan milestone 5, part A): a saved alarm's revision is the sync counter's value; a Dismiss
 * through the app's ringing coordinator is logged for the other device; with no transport the
 * alarm is "only on this device" and nothing is queued. Runs against the app's own database in
 * this test install (an emulator), and deletes what it made.
 */
@RunWith(AndroidJUnit4::class)
class SyncWiringTest {

    private val graph = InstrumentationRegistry.getInstrumentation().targetContext.appGraph

    @Test
    fun anEditAndADismissGoThroughTheSyncAndNothingIsQueued() = runBlocking {
        val saved = graph.actions.save(null, Alarm(name = "Sync wiring", hour = 3, minute = 33, repeat = Repeat(RepeatType.DAILY)))
        val id = (saved as WriteResult.Saved).id
        try {
            val row = graph.database.alarmDao().get(id)!!
            assertEquals("the revision is the counter's value", graph.database.syncDao().state()!!.counter, row.revision)
            assertEquals(AlarmSyncStatus.OnlyHere, graph.sync.statusOf(row.uuid))
            // A ring of it a minute ago, as the ringing decisions store one, dismissed through the
            // app's coordinator. (Recent: an action more than two days old is forgotten at once.)
            val at = System.currentTimeMillis() / 60_000 * 60_000 - 60_000
            val key = AttemptKey(OccurrenceKey(row.uuid, row.generation, at), 0)
            graph.database.alarmDao().putAttempt(RingAttemptEntity.from(Attempt(key, at, active = true, startedAt = at, seq = 999)))
            val before = graph.database.syncDao().actions().size
            graph.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
            val logged = graph.database.syncDao().actions()
            assertEquals("the Dismiss is logged", before + 1, logged.size)
            assertTrue(logged.any { it.alarmUuid == row.uuid && it.nominalAt == at })
            assertTrue("no transport, no peer: nothing queued", graph.database.syncDao().outbox().isEmpty())
        } finally {
            graph.actions.delete(id)
        }
    }
}
