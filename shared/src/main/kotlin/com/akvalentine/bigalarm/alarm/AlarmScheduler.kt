package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Registration
import com.akvalentine.bigalarm.core.RingPlan
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Keeps the system's registrations equal to the database: every alarm that will ring again is
 * registered for the attempt [RingPlan] gives it, under that attempt's key; every registration
 * that is no longer wanted (an alarm switched off, deleted, changed, or moved on to its next
 * attempt) is cancelled. How a registration reaches the system is [exact]'s business
 * ([AlarmManagerExactAlarms] in the apps), so this rule runs on the JVM in tests with a fake.
 * [clock] is read once per [rescheduleAll].
 *
 * The attempt each alarm is registered for is recorded in the database after the system has
 * taken it, and a superseded one is cancelled before its successor is registered, so a process
 * that dies at any point in between leaves nothing the next reschedule cannot clean up. The first
 * reschedule in each process first retires the registrations of the releases before schema
 * version 3 (one per row id, without a key), for every row, so after an update there is exactly
 * one registration per due alarm, of the new kind.
 *
 * [lock] serialises this with every ringing decision ([RingCoordinator] holds it while it calls
 * [reconcile]); [lateWindowMillis] is how long a due attempt that has not been delivered yet is
 * kept registered (see [RingPlan]), and, read by [RingCoordinator] for every decision, how late a
 * delivery may come and still ring: one number for both, so they cannot disagree.
 */
class AlarmScheduler(
    private val repository: AlarmRepository,
    private val exact: ExactAlarms,
    val lateWindowMillis: () -> Long = { DEFAULT_LATE_WINDOW_MILLIS },
    val lock: Mutex = Mutex(),
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
) : SystemAlarms {

    private var legacyRetired = false

    /** Recomputes and re-registers all alarms. Safe to call often; it is idempotent. */
    override suspend fun rescheduleAll() = lock.withLock { reconcile() }

    /** [rescheduleAll] for a caller that already holds [lock]. */
    suspend fun reconcile() {
        val now = clock()
        val definitions = repository.ringDefinitions()
        if (!legacyRetired) {
            // One per row: the released builds registered every alarm under its row id and
            // cancelled a deleted one's when it was deleted.
            exact.retireLegacy(definitions.map { it.id })
            legacyRetired = true
        }
        val registered = repository.registrations()
        val window = lateWindowMillis()
        for (def in definitions) {
            if (def.uuid.isEmpty()) continue
            val old = registered[def.uuid]
            when (val next = RingPlan.next(def, old, now, window)) {
                is RingPlan.Next.Register -> {
                    val wanted = Registration(next.key, next.dueAt)
                    if (old != null && old.key != next.key) exact.cancel(old.key)
                    exact.set(def.id, next.key, Instant.ofEpochMilli(next.dueAt).atZone(now.zone))
                    if (old != wanted) repository.putRegistration(wanted)
                }
                is RingPlan.Next.Expire -> {
                    drop(def.uuid, old)
                    // A one-off whose date has passed (watch was off, etc.) is recorded as consumed, so
                    // the list shows it off; the user's own switch is left as it was.
                    repository.markConsumed(def.uuid, def.generation, next.nominalAt)
                }
                RingPlan.Next.None -> drop(def.uuid, old)
            }
        }
        val known = definitions.mapTo(HashSet()) { it.uuid }
        for ((uuid, old) in registered) if (uuid !in known) drop(uuid, old)
    }

    private suspend fun drop(uuid: String, old: Registration?) {
        if (old == null) return
        exact.cancel(old.key)
        repository.removeRegistration(uuid)
    }

    /** Cancels whatever alarm row [alarmId] is registered for. */
    override suspend fun cancel(alarmId: Long) = lock.withLock {
        val uuid = repository.getStored(alarmId)?.identity?.uuid ?: return@withLock
        drop(uuid, repository.registrations()[uuid])
    }

    companion object {
        /** The default auto-silence time: a due ring not delivered within it is over. */
        const val DEFAULT_LATE_WINDOW_MILLIS = 5 * 60_000L
    }
}
