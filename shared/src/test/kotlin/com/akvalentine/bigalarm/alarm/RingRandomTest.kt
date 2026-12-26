package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.RingReducer
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * Seeded random sequences of everything that can happen to ringing (plan section 6, "seeded
 * randomized ... duplicate ... sequences"): rings delivered, delivered twice and delivered late,
 * Dismiss and Snooze for the ringing attempt, a queued one and stale ones, timeouts, the user
 * switching alarms off and on, editing and deleting them, reschedules, and the process dying and
 * the service starting again. Three alarms, two of them in the same minute, a fake AlarmManager
 * that drops a registration once it has fired, and the real scheduler, coordinator and actions.
 *
 * Late deliveries are made on purpose too: the clock is moved to just inside, exactly at, just
 * past or far past the late window of the next registration before it is delivered, sometimes
 * with a reconcile in between (as a clock change triggers one).
 *
 * After every step: at most one attempt sounds; a start only when nothing sounds and every stop
 * for the one that does, each exactly once; no occurrence is accepted twice; what is persisted is
 * what the reducer holds; every alarm has at most one registration, and only for its current
 * generation; nothing ever starts (sound, notification, screen) for an attempt whose first
 * delivery came later than the window, and no attempt is reported missed twice. After every
 * reconcile, a registration it kept that is already due would ring if it were delivered now. A failure names its seed and writes it with the trace to
 * `build/ring-random-failures.txt`; rerun one seed with `-DringSeed=<seed>`.
 */
class RingRandomTest {

    @Test
    fun randomSequencesKeepEveryInvariant() {
        val fixed = System.getProperty("ringSeed")?.toLongOrNull()
        val seeds = if (fixed != null) listOf(fixed) else (1L..300L).map { it * 7919L }
        var rang = 0
        var restarts = 0
        var late = 0
        for (seed in seeds) {
            val world = World(seed)
            try {
                world.run(steps = 80)
                rang += world.accepted.size
                restarts += world.trace.count { it == "process death" }
                late += world.tooLate.size
            } catch (e: Throwable) {
                val report = "seed $seed\n" + world.trace.joinToString("\n") + "\n$e\n"
                runCatching {
                    File("build").mkdirs()
                    File("build/ring-random-failures.txt").appendText(report)
                }
                fail("random sequence failed with seed $seed (-DringSeed=$seed): ${e.message}\n${world.trace.takeLast(25).joinToString("\n")}")
            }
        }
        // The sequences must actually ring and restart, or they prove nothing.
        if (fixed == null && (rang < seeds.size || restarts < seeds.size / 4 || late < seeds.size / 4)) {
            fail("too few rings ($rang), restarts ($restarts) or late deliveries ($late) to mean anything")
        }
    }

    private class World(seed: Long) {
        val random = Random(seed)
        val trace = mutableListOf<String>()
        val zone: ZoneId = ZoneId.of("America/New_York")
        var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 7, 25, 0, 0, zone)
        val dao = FakeAlarmDao()
        val repository = AlarmRepository(dao)
        val exact = FakeExactAlarms()
        val policy = RingPolicy(timeoutMillis = 5 * 60_000L)
        val scheduler = AlarmScheduler(repository, exact, lateWindowMillis = { policy.timeoutMillis }) { now }
        val coordinator = RingCoordinator(repository, scheduler, policy = { policy }, clock = { now })
        val actions = AlarmActions(repository, scheduler, origin = { TEST_ORIGIN }, rings = coordinator) { now }

        // The ringing service as the effects leave it, in this process.
        var sounding: AttemptKey? = null
        val timeouts = HashMap<AttemptKey, Long>()
        val accepted = HashSet<AttemptKey>()
        val delivered = mutableListOf<AttemptKey>()

        /** When each delivered attempt was due (its registration's instant). */
        val dueAt = HashMap<AttemptKey, Long>()

        /** Attempts whose first delivery came later than the window: nothing of them may ever start. */
        val tooLate = HashSet<AttemptKey>()
        val reportedMissed = HashSet<AttemptKey>()
        var ids = mutableListOf<Long>()
        var made = 0

        init {
            coordinator.attach { step, _ -> step.effects.forEach(::carryOut) }
        }

        fun carryOut(effect: RingEffect) {
            when (effect) {
                is RingEffect.StartOutput -> {
                    check(sounding == null) { "start $effect while $sounding sounds" }
                    check(effect.key !in tooLate) { "$effect for an attempt delivered too late" }
                    sounding = effect.key
                }
                is RingEffect.ShowNotification -> check(effect.key !in tooLate) { "$effect for an attempt delivered too late" }
                is RingEffect.OpenScreen -> check(effect.key !in tooLate) { "$effect for an attempt delivered too late" }
                is RingEffect.PostMissed -> check(reportedMissed.add(effect.key)) { "${effect.key} reported missed twice" }
                is RingEffect.StopOutput -> {
                    check(sounding == effect.key) { "stop $effect while $sounding sounds" }
                    sounding = null
                }
                is RingEffect.ScheduleTimeout -> timeouts[effect.key] = effect.at
                is RingEffect.CancelTimeout -> timeouts.remove(effect.key)
                else -> Unit
            }
        }

        fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

        fun add(alarm: Alarm) {
            val uuid = "%08x-7a7d-4000-8000-000000000000".format(++made)
            ids += dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1), AlarmIdentity(uuid, 1, 1, TEST_ORIGIN, null)))
        }

        suspend fun step() {
            when (random.nextInt(100)) {
                in 0..4 -> {
                    // The next registration is delivered late: just inside, at, just past or far past the window.
                    val (key, value) = exact.byKey.entries.minByOrNull { it.value.second }?.toPair() ?: return
                    val due = ms(value.second)
                    val by = listOf(policy.lateWindowMillis - 1, policy.lateWindowMillis, policy.lateWindowMillis + 1, random.nextLong(0, 3 * policy.lateWindowMillis))
                        .random(random)
                    val target = Instant.ofEpochMilli(due + by).atZone(zone)
                    if (target.isAfter(now)) now = target
                    trace += "clock $now (${ms(now) - due} ms after $key)"
                    // As a clock change does: sometimes the reconcile comes first and moves on.
                    if (random.nextBoolean()) {
                        trace += "reschedule"
                        scheduler.rescheduleAll()
                        checkKeptRegistrationsRing()
                    }
                    exact.byKey.remove(key)
                    dueAt[key] = due
                    deliver(key)
                }
                in 5..19 -> {
                    now = now.plusSeconds(random.nextLong(0, 200))
                    trace += "clock $now"
                }
                in 20..39 -> {
                    // The system delivers what is due (and forgets it), sometimes a little late.
                    val due = exact.byKey.entries.filter { it.value.second.toInstant().toEpochMilli() <= ms(now) }
                    if (due.isEmpty()) {
                        val next = exact.byKey.values.minOfOrNull { it.second } ?: return
                        now = next.plusSeconds(random.nextLong(0, 3))
                        trace += "clock to next $now"
                        return
                    }
                    val (key, value) = due[random.nextInt(due.size)]
                    exact.byKey.remove(key)
                    dueAt[key] = ms(value.second)
                    deliver(key)
                    if (random.nextInt(4) == 0) deliver(key)
                }
                in 40..44 -> delivered.randomOrNull(random)?.let { deliver(it) }
                in 45..59 -> {
                    val state = repository.ringState()
                    val pick = (state.attempts.map { it.key } + delivered.takeLast(3)).randomOrNull(random) ?: return
                    if (random.nextBoolean()) {
                        trace += "dismiss $pick"
                        coordinator.dispatch { RingEvent.UserDismiss(pick, it) }
                        check(sounding?.root != pick.root) { "dismiss of $pick left it sounding" }
                    } else {
                        val minutes = 1 + random.nextInt(3)
                        trace += "snooze $pick $minutes"
                        coordinator.dispatch { RingEvent.UserSnooze(pick, minutes, it) }
                        check(sounding != pick) { "snooze of $pick left it sounding" }
                    }
                }
                in 60..69 -> {
                    val due = timeouts.entries.filter { it.value <= ms(now) }.randomOrNull(random) ?: return
                    trace += "timeout ${due.key}"
                    coordinator.dispatch { RingEvent.Timeout(due.key, it) }
                }
                in 70..77 -> {
                    val id = ids.randomOrNull(random) ?: return
                    val row = dao.row(id) ?: return
                    val on = !row.toAlarm().enabled
                    trace += "switch $id (${row.uuid.take(8)}) $on"
                    actions.setEnabled(id, on)
                }
                in 78..82 -> {
                    val id = ids.randomOrNull(random) ?: return
                    val alarm = dao.row(id)?.toAlarm() ?: return
                    trace += "edit $id (${dao.row(id)!!.uuid.take(8)})"
                    actions.save(alarm, alarm.copy(minute = (alarm.minute + 1) % 60))
                }
                in 83..85 -> {
                    val id = ids.randomOrNull(random) ?: return
                    trace += "delete $id (${dao.row(id)?.uuid?.take(8)})"
                    actions.delete(id)
                    ids.remove(id)
                    if (random.nextBoolean()) add(Alarm(name = "new", hour = now.hour, minute = (now.minute + 2) % 60, repeat = Repeat(RepeatType.DAILY)))
                }
                in 86..91 -> {
                    trace += "reschedule"
                    scheduler.rescheduleAll()
                    checkKeptRegistrationsRing()
                }
                else -> {
                    // The process dies: nothing of the service survives but what is persisted.
                    trace += "process death"
                    sounding = null
                    timeouts.clear()
                    coordinator.dispatch { RingEvent.ServiceRestarted(it) }
                }
            }
        }

        suspend fun deliver(key: AttemptKey) {
            val first = key !in delivered
            delivered += key
            val due = dueAt[key]
            // Marked before the decision, so the check in carryOut sees it.
            val late = due != null && ms(now) - due >= policy.lateWindowMillis
            if (first && late) tooLate += key
            val step = coordinator.dispatch { RingEvent.Due(key, it) }
            trace += "due $key at $now -> ${step.outcome}"
            if (step.outcome == RingOutcome.Accepted) {
                check(accepted.add(key)) { "$key accepted twice" }
                check(!late) { "$key accepted ${ms(now) - due!!} ms late" }
            }
            if (step.outcome == RingOutcome.Late) {
                check(late) { "$key reported late but only ${due?.let { ms(now) - it }} ms after its time" }
                check(step.effects.contains(RingEffect.PostMissed(key))) { "$key late but not reported missed" }
            }
        }

        /**
         * Right after a reconcile: every registration it kept whose time has come is one the reducer
         * rings if delivered now, never one it reports late (the scheduler and the reducer agree).
         */
        suspend fun checkKeptRegistrationsRing() {
            val state = repository.ringState()
            for ((key, value) in exact.byKey) {
                if (ms(value.second) > ms(now)) continue
                val outcome = RingReducer.reduce(state, RingEvent.Due(key, ms(now)), policy).outcome
                check(outcome != RingOutcome.Late) { "registration $key kept at $now but the reducer calls it late" }
            }
        }

        suspend fun checkInvariants() {
            val state = repository.ringState()
            check(state.attempts.count { it.active } <= 1) { "two active: ${state.attempts}" }
            check(sounding == null || sounding == state.active?.key) { "sounding $sounding but active ${state.active?.key}" }
            exact.registered // throws if an alarm has two registrations
            for ((key, _) in exact.byKey) {
                val def = state.definitions[key.alarmUuid]
                check(def != null && def.generation == key.generation) { "registration $key of a gone or older definition" }
            }
            for (attempt in state.attempts) {
                val def = state.definitions[attempt.key.alarmUuid]
                check(def != null && def.generation == attempt.key.generation) { "obsolete attempt $attempt is due" }
            }
        }

        suspend fun runSteps(steps: Int) {
            add(Alarm(name = "A", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY)))
            add(Alarm(name = "B", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = random.nextBoolean()))
            add(Alarm(name = "C", hour = 7, minute = 31, repeat = Repeat(RepeatType.ONCE)))
            scheduler.rescheduleAll()
            repeat(steps) {
                step()
                checkInvariants()
            }
        }

        fun run(steps: Int) = runTest { runSteps(steps) }
    }
}
