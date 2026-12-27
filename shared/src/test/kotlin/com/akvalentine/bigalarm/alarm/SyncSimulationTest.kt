package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.ActionKind
import com.akvalentine.bigalarm.core.ActionState
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.Applied
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Rank
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.SyncEffect
import com.akvalentine.bigalarm.core.SyncRecord
import com.akvalentine.bigalarm.core.SyncStatus
import com.akvalentine.bigalarm.core.SyncStep
import com.akvalentine.bigalarm.core.SyncedAlarm
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * Seeded convergence runs (plan section 6, "in-memory transport linking two independent
 * replicas ... seeded randomized reorder/duplicate/drop/reconnect sequences"): a watch and a phone
 * built from the REAL engine, runner, scheduler, ringing coordinator and write path over in-memory
 * stores ([SyncDevice]), joined by a link that goes down and up, drops, duplicates, delays and
 * reorders messages. Each run mixes, on either device: new alarms of every repeat kind, edits,
 * duplicates, deletes, switching off and on, rings delivered by a fake AlarmManager, Dismiss and
 * Snooze, timeouts, partitions and reconnections, and process death between steps, inside a
 * transaction (rolled back) and after a commit before its sends. In about a quarter of the runs
 * the phone is replaced by a new install (a third replica, with an alarm of its own) that the
 * watch must refuse until the user confirms it, after which the two bootstrap.
 *
 * Throughout: counters never go back; no record is applied twice; no output starts for a root a
 * Dismiss of which the device had received; every ring command the sync issues is for the
 * definition's current generation. After a final quiet reconnection: the same definitions and
 * tombstones on both, the same action log and so the same state for every root, which each
 * device's ring bookkeeping follows, both outboxes empty, every alarm "on both devices", and the
 * exchange ends on its own. A failure names its seed and writes the trace to
 * `build/sync-sim-failures.txt`; rerun one seed with `-DsyncSeed=<seed>`.
 */
class SyncSimulationTest {

    @Test
    fun twoThousandSeededRunsConverge() = runTest {
        val fixed = System.getProperty("syncSeed")?.toLongOrNull()
        val seeds = if (fixed != null) listOf(fixed) else (1L..2_000L).map { it * 104_729L }
        val totals = IntArray(8)
        for (seed in seeds) {
            val world = World(seed)
            try {
                world.run(steps = 140)
                totals[0] += world.rings
                totals[1] += world.deaths
                totals[2] += world.dismissesApplied
                totals[3] += world.snoozesApplied
                totals[4] += if (world.replaced) 1 else 0
                totals[5] += world.messages
                totals[6] += world.dropped + world.duplicated
                totals[7] += world.partitions
            } catch (e: Throwable) {
                val report = "seed $seed\n" + world.trace.joinToString("\n") + "\n$e\n"
                runCatching {
                    File("build").mkdirs()
                    File("build/sync-sim-failures.txt").appendText(report)
                }
                fail("sync simulation failed with seed $seed (-DsyncSeed=$seed): $e\n${world.trace.takeLast(40).joinToString("\n")}")
            }
        }
        println(
            "sync simulation: ${seeds.size} runs, rings ${totals[0]}, process deaths ${totals[1]}, remote dismisses applied ${totals[2]}, " +
                "remote snoozes applied ${totals[3]}, replaced phones ${totals[4]}, messages ${totals[5]}, dropped or duplicated ${totals[6]}, partitions ${totals[7]}",
        )
        // The runs must actually exercise what they claim to, or they prove nothing.
        if (fixed == null) {
            val n = seeds.size
            check(totals[0] > n && totals[1] > n && totals[2] > n / 4 && totals[3] > n / 4 && totals[4] > n / 8 && totals[6] > n && totals[7] > n) {
                "too little exercised: ${totals.toList()}"
            }
        }
    }

    private class World(seed: Long) {
        val random = Random(seed)
        val trace = mutableListOf<String>()
        val zone: ZoneId = ZoneId.of("America/New_York")
        var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 6, 50, 0, 0, zone)
        val clock = { now }

        /** In flight, in each direction: anything may be delivered next (reordering), more than once, or never. */
        val toPhone = mutableListOf<ByteArray>()
        val toWatch = mutableListOf<ByteArray>()
        var up = false
        var faulty = true
        var rings = 0
        var deaths = 0
        var dismissesApplied = 0
        var snoozesApplied = 0
        var messages = 0
        var dropped = 0
        var duplicated = 0
        var partitions = 0
        var replaced = false
        var confirmPending = false

        val counters = HashMap<String, Long>()
        val appliedOnce = HashMap<String, HashSet<String>>()

        val watch = device("11111111-1111-4111-8111-111111111111") { toPhone }
        var phone = device("22222222-2222-4222-8222-222222222222") { toWatch }

        fun device(origin: String, outbox: () -> MutableList<ByteArray>): SyncDevice = SyncDevice(
            origin, clock,
            send = { bytes -> transmit(outbox(), bytes) },
            random = Random(random.nextLong()),
            observe = ::observed,
            onStart = ::starting,
        ).also { it.boot() }

        fun transmit(queue: MutableList<ByteArray>, bytes: ByteArray): Boolean {
            if (!up) return false
            messages++
            if (faulty && random.nextInt(100) < 8) {
                dropped++
                return true
            }
            queue += bytes
            if (faulty && random.nextInt(100) < 8) {
                duplicated++
                queue += bytes
            }
            return true
        }

        fun observed(device: SyncDevice, step: SyncStep) {
            val counter = step.state.counter
            val before = counters[device.origin] ?: 0
            check(counter >= before) { "${device.origin.take(4)}: counter went back from $before to $counter" }
            counters[device.origin] = counter
            val seen = appliedOnce.getOrPut(device.origin) { HashSet() }
            for (a in step.applied) {
                val id = when (a) {
                    is Applied.DefinitionApplied -> "d:${a.uuid}@${a.rank}"
                    is Applied.ActionApplied -> "a:${a.eventId}"
                }
                check(seen.add(id)) { "${device.origin.take(4)}: applied twice: $id" }
                if (a is Applied.ActionApplied) {
                    when (step.state.actions[a.eventId]?.record?.kind) {
                        ActionKind.DISMISS -> dismissesApplied++
                        ActionKind.SNOOZE -> snoozesApplied++
                        null -> Unit
                    }
                }
            }
            // Every ring command is for the definition's current generation here.
            for (effect in step.effects) {
                val root = when (val c = (effect as? SyncEffect.Ring)?.command) {
                    is com.akvalentine.bigalarm.core.RingCommand.Dismiss -> c.root
                    is com.akvalentine.bigalarm.core.RingCommand.Snooze -> c.attempt.root
                    else -> null
                } ?: continue
                val generation = device.dao.getAllBlocking().firstOrNull { it.uuid == root.alarmUuid }?.generation
                check(generation == root.generation) { "${device.origin.take(4)}: an action of generation ${root.generation} closed a root of generation $generation" }
            }
        }

        fun starting(device: SyncDevice, key: AttemptKey) {
            rings++
            val dismissed = device.syncDao.actionRows.values.any {
                it.kind == ActionKind.DISMISS.ordinal && it.state == ActionState.APPLIED.ordinal &&
                    it.alarmUuid == key.alarmUuid && it.generation == key.generation && it.nominalAt == key.root.nominalAt
            }
            check(!dismissed) { "${device.origin.take(4)}: $key rang after a Dismiss of its root had been received" }
        }

        val devices: List<SyncDevice> get() = listOf(watch, phone)

        fun pick(): SyncDevice = if (random.nextBoolean()) watch else phone

        fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

        fun newAlarm(): Alarm {
            val at = now.plusMinutes(random.nextLong(1, 40))
            val repeat = when (random.nextInt(4)) {
                0 -> Repeat(RepeatType.ONCE)
                1 -> Repeat(RepeatType.DAILY)
                2 -> Repeat(RepeatType.WEEKLY, daysMask = Repeat.ALL_DAYS)
                else -> Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 1, anchorEpochDay = now.toLocalDate().toEpochDay())
            }
            return Alarm(
                name = "alarm ${random.nextInt(1000)}", hour = at.hour, minute = at.minute, repeat = repeat,
                ringUntilDismissed = random.nextInt(10) == 0, snoozeMinutes = if (random.nextBoolean()) null else random.nextInt(1, 8),
            )
        }

        /** Runs [block] on [device]; a [ProcessDeath] in it restarts the device's process. */
        suspend fun on(device: SyncDevice, what: String, block: suspend () -> Unit) {
            trace += "${ms(now)} ${device.origin.take(4)} $what"
            // Death inside the next transaction (rolled back) or at a send after a commit.
            val roll = random.nextInt(100)
            if (roll < 3) device.transactions.failNextCommit = ProcessDeath("inside a transaction")
            var sends = 0
            val dieAt = if (roll in 3..5) random.nextInt(1, 4) else -1
            device.dieAtSend = { ++sends == dieAt }
            try {
                block()
            } catch (e: ProcessDeath) {
                trace += "  ${e.message}: restart"
                restart(device)
            } finally {
                device.transactions.failNextCommit = null
                device.dieAtSend = { false }
            }
        }

        suspend fun restart(device: SyncDevice) {
            deaths++
            device.boot()
            device.start()
            if (up) device.runner.peerConnected()
        }

        suspend fun localEdit(device: SyncDevice) {
            val alarms = device.alarms()
            val choice = random.nextInt(100)
            when {
                alarms.isEmpty() || choice < 25 -> device.actions.save(null, newAlarm())
                choice < 45 -> {
                    val (_, a) = alarms.random(random)
                    val moved = now.plusMinutes(random.nextLong(1, 30))
                    device.actions.save(a, a.copy(hour = moved.hour, minute = moved.minute, name = "edit ${random.nextInt(1000)}", enabled = true))
                }
                choice < 60 -> device.actions.setEnabled(alarms.random(random).first, random.nextBoolean())
                choice < 75 -> device.actions.delete(alarms.random(random).first)
                choice < 85 -> device.actions.duplicate(alarms.random(random).second)
                else -> alarms.random(random).second.let { a -> device.actions.save(a, a.copy(vibrate = !a.vibrate)) }
            }
        }

        suspend fun deliverMessage() {
            val (queue, to) = if (random.nextBoolean() && toPhone.isNotEmpty() || toWatch.isEmpty()) toPhone to phone else toWatch to watch
            if (queue.isEmpty()) return
            val bytes = queue.removeAt(if (faulty) random.nextInt(queue.size) else 0)
            on(to, "receive ${bytes.size} bytes") { to.runner.receive(bytes) }
        }

        suspend fun setLink(open: Boolean) {
            if (open == up) return
            up = open
            if (!open) partitions++
            trace += "${ms(now)} link ${if (open) "up" else "down"}"
            for (d in devices) on(d, if (open) "connected" else "disconnected") { if (open) d.runner.peerConnected() else d.runner.peerDisconnected() }
        }

        suspend fun replacePhone() {
            replaced = true
            trace += "${ms(now)} the phone is replaced by a new install"
            toPhone.clear()
            toWatch.clear()
            phone = device("33333333-3333-4333-8333-333333333333") { toWatch }
            phone.start()
            on(phone, "new phone's own alarm") { phone.actions.save(null, newAlarm()) }
            if (up) on(phone, "connected") { phone.runner.peerConnected() }
            confirmPending = true
        }

        suspend fun run(steps: Int) {
            for (d in devices) d.start()
            // Each starts with alarms of its own before they ever meet.
            repeat(random.nextInt(1, 4)) { on(watch, "first alarms") { watch.actions.save(null, newAlarm()) } }
            repeat(random.nextInt(0, 3)) { on(phone, "first alarms") { phone.actions.save(null, newAlarm()) } }
            val replaceAt = if (random.nextInt(4) == 0) random.nextInt(steps / 3, steps) else -1
            for (i in 0 until steps) {
                if (i == replaceAt) replacePhone()
                now = now.plusSeconds(random.nextLong(0, 75))
                val d = pick()
                when (random.nextInt(100)) {
                    in 0..14 -> on(d, "local edit") { localEdit(d) }
                    in 15..29 -> on(d, "deliver due") { d.deliverDue() }
                    in 30..39 -> if (d.sounding != null) on(d, "dismiss ${d.sounding}") { d.dismiss() }
                    in 40..49 -> if (d.sounding != null) on(d, "snooze ${d.sounding}") { d.snooze(random.nextInt(1, 6)) }
                    in 50..53 -> on(d, "timeout") { d.timeOut() }
                    in 54..60 -> setLink(!up)
                    in 61..88 -> repeat(random.nextInt(1, 4)) { deliverMessage() }
                    in 89..92 -> {
                        trace += "${ms(now)} ${d.origin.take(4)} process death between steps"
                        restart(d)
                    }
                    in 93..95 -> if (confirmPending && watch.syncDao.stateRow?.peerCandidate == phone.origin) {
                        on(watch, "the user confirms the new phone") { watch.runner.confirmPeer(phone.origin) }
                        // A process death in that transaction undoes it: the user would have to confirm again.
                        confirmPending = watch.syncDao.stateRow?.peerOrigin != phone.origin
                    }
                    else -> on(d, "tick") { d.runner.tick() }
                }
            }
            settle()
        }

        /** A final quiet reconnection: no faults, everything delivered in order, until nothing more is sent. */
        suspend fun settle() {
            trace += "${ms(now)} settle"
            if (confirmPending) {
                // The new phone has to have said hello for the watch to know whom to confirm.
                setLink(false)
                faulty = false
                setLink(true)
                deliverAll()
                // A watch that had never met the old phone simply meets the new one; otherwise it
                // must have stopped at the newcomer's hello, and the user confirms it.
                if (watch.syncDao.stateRow?.peerOrigin != phone.origin) {
                    check(watch.syncDao.stateRow?.peerCandidate == phone.origin) { "the watch never saw the new phone" }
                    watch.runner.confirmPeer(phone.origin)
                }
                confirmPending = false
            }
            faulty = false
            setLink(false)
            setLink(true)
            deliverAll()
            // A second, quiet reconnection changes nothing.
            val before = devices.map { it.runner.state().definitions }
            setLink(false)
            setLink(true)
            deliverAll()
            check(devices.map { it.runner.state().definitions } == before) { "a quiet reconnection changed a definition" }
            assertConverged()
        }

        suspend fun deliverAll() {
            var n = 0
            while (toPhone.isNotEmpty() || toWatch.isNotEmpty()) {
                check(++n < 20_000) { "the exchange never ends (an echo or a counter runaway)" }
                if (toPhone.isNotEmpty()) phone.runner.receive(toPhone.removeAt(0))
                if (toWatch.isNotEmpty()) watch.runner.receive(toWatch.removeAt(0))
            }
        }

        suspend fun assertConverged() {
            val w = watch.runner.state()
            val p = phone.runner.state()
            check(w.peer?.origin == phone.origin && p.peer?.origin == watch.origin) { "not paired: ${w.peer} / ${p.peer}" }
            check(w.peer!!.bootstrapped && p.peer!!.bootstrapped) { "bootstrap unfinished" }
            check(w.definitions == p.definitions) { "definitions differ:\n${w.definitions.values}\n${p.definitions.values}" }
            // The alarm tables hold the same alarms (by uuid, every synced field).
            val rowsW = watch.dao.getAllBlocking().associate { it.uuid to SyncedAlarm.of(it.toIntendedAlarm(), it.generation, it.pinnedEpochDay) to Rank(false, com.akvalentine.bigalarm.core.Revision(it.revision, it.origin)) }
            val rowsP = phone.dao.getAllBlocking().associate { it.uuid to SyncedAlarm.of(it.toIntendedAlarm(), it.generation, it.pinnedEpochDay) to Rank(false, com.akvalentine.bigalarm.core.Revision(it.revision, it.origin)) }
            check(rowsW == rowsP) { "alarm rows differ" }
            check(watch.dao.tombstones.toSet() == phone.dao.tombstones.toSet()) { "tombstones differ" }
            check(w.outbox.isEmpty() && p.outbox.isEmpty()) { "outboxes not empty: ${w.outbox.keys} / ${p.outbox.keys}" }
            check(w.actions.keys == p.actions.keys) { "action logs differ: ${w.actions.keys - p.actions.keys} / ${p.actions.keys - w.actions.keys}" }
            for ((id, a) in w.actions) check(a.record == p.actions.getValue(id).record) { "action $id differs" }
            for ((uuid, record) in w.definitions) {
                if (record.gone) continue
                for ((name, state) in listOf("watch" to w, "phone" to p)) {
                    val status = SyncStatus.of(state, uuid)
                    check(status is AlarmSyncStatus.OnBoth) { "$name: ${uuid.take(8)} is $status, not on both" }
                }
            }
            // Every root of a current generation: closed on both if dismissed; otherwise a winning
            // snooze still ahead is the pending snooze on both.
            val nowMs = ms(now)
            for (root in w.actions.values.map { it.record.root }.toSet()) {
                // Only actions taken under the definition's current revision (two concurrent edits can
                // give the same generation number; the revision tells them apart).
                val current = w.definitions[root.alarmUuid]?.takeIf { !it.gone } ?: continue
                val acts = w.actions.values.filter { it.record.root == root && it.record.definition == current.revision }.map { it.record }
                if (acts.isEmpty()) continue
                for (d in devices) {
                    val row = d.dao.getAllBlocking().first { it.uuid == root.alarmUuid }
                    val attempts = d.dao.attemptRows.filter { it.alarmUuid == root.alarmUuid && it.generation == root.generation && it.nominalAt == root.nominalAt }
                    if (acts.any { it.kind == ActionKind.DISMISS }) {
                        check(attempts.isEmpty()) { "${d.origin.take(4)}: dismissed root $root still has attempts" }
                        check(row.snoozedUntil == null || row.snoozeRootAt != root.nominalAt) { "${d.origin.take(4)}: dismissed root $root still snoozed" }
                    } else {
                        val last = acts.filter { it.kind == ActionKind.SNOOZE }.maxByOrNull { it.attempt.round } ?: continue
                        val winner = acts.filter { it.kind == ActionKind.SNOOZE && it.attempt.round == last.attempt.round }.maxBy { it.stamp }
                        if (winner.snoozeUntil!! > nowMs && attempts.none { it.round > winner.attempt.round }) {
                            check(row.snoozedUntil == winner.snoozeUntil && row.snoozeRound == winner.attempt.round + 1) {
                                "${d.origin.take(4)}: root $root should be snoozed until ${winner.snoozeUntil} (round ${winner.attempt.round + 1}), is ${row.snoozedUntil} (${row.snoozeRound})"
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The rows as they are now, outside any coroutine (for checks made from a callback). */
fun FakeAlarmDao.getAllBlocking() = kotlinx.coroutines.runBlocking { getAll() }
