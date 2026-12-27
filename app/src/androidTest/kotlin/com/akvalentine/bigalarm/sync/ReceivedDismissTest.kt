package com.akvalentine.bigalarm.sync

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.RingingState
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.ActionKind
import com.akvalentine.bigalarm.core.ActionRecord
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Hello
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Revision
import com.akvalentine.bigalarm.core.SyncCodec
import com.akvalentine.bigalarm.core.SyncMessage
import com.akvalentine.bigalarm.core.SyncRecord
import com.akvalentine.bigalarm.data.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * A Dismiss received from the phone stops a ring sounding on this watch, through the app's own
 * graph and its real ringing service: the alarm rings by its FIRE broadcast, a phone (a made-up
 * origin) meets this watch with an empty inventory, then sends its Dismiss of that ring, handed to
 * the sync exactly as the listener service's link hands over a message; the service stops the
 * output and the notification goes. Changes the test install's own database; puts its sync state
 * back afterwards.
 */
class ReceivedDismissTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.appGraph
    private val phone = "eeeeeeee-5555-4555-8555-555555555555"
    private var made: Long? = null

    @After
    fun cleanUp() = runBlocking {
        made?.let { graph.actions.delete(it) }
        val sync = graph.database.syncDao()
        sync.clearOutbox()
        sync.clearPeerViews()
        sync.clearStaged()
        sync.putState(SyncStateEntity.of(sync.state()?.counter ?: 0L, null))
        waitFor("nothing rings after the clean-up") { RingingState.active.value == null }
    }

    private fun waitFor(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting: $what")
    }

    @Test
    fun aDismissFromThePhoneStopsTheRingOnThisWatch() = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val self = graph.origin.id()
        val minute = System.currentTimeMillis() / 60_000L * 60_000L
        val at = Instant.ofEpochMilli(minute).atZone(ZoneId.systemDefault())
        val uuid = UUID.randomUUID().toString()
        val id = graph.repository.store(
            Alarm(name = "Received dismiss", hour = at.hour, minute = at.minute, repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = true, createdAt = 1),
            AlarmIdentity.first(uuid, self, null),
        )
        made = id
        val row = graph.database.alarmDao().get(id)!!
        val key = AttemptKey(OccurrenceKey(uuid, row.generation, minute), 0)
        context.sendBroadcast(
            Intent("com.akvalentine.bigalarm.action.FIRE")
                .setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.alarm.AlarmReceiver"))
                .setData(Uri.parse("bigalarm://ring/$uuid/${row.generation}/$minute/0")),
        )
        waitFor("it rings") { RingingState.active.value?.key == key }

        // The phone says hello with an empty list: a first meeting, complete at once.
        val hello = Hello(UUID.randomUUID().toString(), 1, 1, 0, emptyList())
        graph.sync.receive(SyncCodec.encode(SyncMessage(phone, "", SyncRecord.Greeting(hello))))
        // Its Dismiss of this very ring, taken under the version this watch holds.
        val dismiss = ActionRecord(
            UUID.randomUUID().toString(), Revision(row.revision + 100, phone), ActionKind.DISMISS, key, Revision(row.revision, row.origin), null,
        )
        graph.sync.receive(SyncCodec.encode(SyncMessage(phone, self, SyncRecord.Action(dismiss))))

        waitFor("the ring on this watch stops") { RingingState.active.value == null }
        assertEquals("the occurrence is over: nothing of it is left to ring", false, graph.coordinator.hasAttempts())
    }
}
