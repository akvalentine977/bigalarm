package com.akvalentine.bigalarm.core

/**
 * A pair of sync engines joined by hand, for the named rule tests: each [Replica] holds one
 * device's [SyncState], turns the engine's send effects into messages as the runner does (with a
 * schedule report the test chooses) and keeps them until the test delivers them. Nothing here
 * decides anything; every decision is [SyncEngine.reduce]'s.
 */
class Replica(val self: String, counter: Long = 0) {
    var state = SyncState(self = self, counter = counter)

    /** Messages sent and not yet delivered, oldest first. */
    val outgoing = ArrayDeque<SyncMessage>()
    val ringCommands = mutableListOf<RingCommand>()
    val applied = mutableListOf<Applied>()
    val effects = mutableListOf<SyncEffect>()

    /** This device's schedule of a definition, as its runner would report it. */
    var schedule: (DefinitionRecord) -> ScheduleReport = { record ->
        if (record.gone || record.alarm?.enabled != true) ScheduleReport(ScheduleReport.State.OFF) else ScheduleReport(ScheduleReport.State.SCHEDULED, 1_000L + record.revision.counter)
    }

    fun step(event: SyncEvent): SyncStep {
        val step = SyncEngine.reduce(state, event)
        state = step.state
        effects += step.effects
        applied += step.applied
        for (effect in step.effects) {
            when (effect) {
                is SyncEffect.Ring -> ringCommands += effect.command
                is SyncEffect.SendDefinition -> {
                    val record = state.definitions.getValue(effect.uuid)
                    outgoing += SyncMessage(self, state.peer!!.origin, SyncRecord.Definition(record, schedule(record)))
                }
                is SyncEffect.SendAction -> outgoing += SyncMessage(self, state.peer!!.origin, SyncRecord.Action(effect.record))
                is SyncEffect.SendReceipt -> {
                    val receipt = when (val r = effect.receipt) {
                        is Receipt.ForDefinition -> r.copy(schedule = state.definitions[r.uuid]?.let(schedule))
                        is Receipt.ForAction -> r
                    }
                    outgoing += SyncMessage(self, state.peer!!.origin, SyncRecord.Ack(receipt))
                }
                is SyncEffect.SendHello -> outgoing += SyncMessage(self, effect.to, SyncRecord.Greeting(effect.hello))
                else -> Unit
            }
        }
        return step
    }

    private var inventories = 0

    fun receive(message: SyncMessage, now: Long): SyncStep =
        step(SyncEvent.Received(message, "%s-%012x".format(self.take(23), ++inventories), now))

    fun change(uuid: String, alarm: SyncedAlarm?, now: Long) = step(SyncEvent.LocalChange(uuid, alarm, if (alarm == null) now else null, now))
}

/** Delivers everything [a] and [b] send to each other, in order, until both are quiet; returns how many messages went. */
fun exchange(a: Replica, b: Replica, now: Long, limit: Int = 10_000): Int {
    var n = 0
    while (a.outgoing.isNotEmpty() || b.outgoing.isNotEmpty()) {
        check(n < limit) { "no end to the exchange after $limit messages" }
        a.outgoing.removeFirstOrNull()?.let { b.receive(it, now); n++ }
        b.outgoing.removeFirstOrNull()?.let { a.receive(it, now); n++ }
    }
    return n
}

/** Both connect (each sends its hello and its outbox) and exchange until quiet. */
fun meet(a: Replica, b: Replica, now: Long, inventory: Int = 0): Int {
    a.step(SyncEvent.PeerConnected("%08x-0000-4000-8000-00000000000a".format(inventory), now))
    b.step(SyncEvent.PeerConnected("%08x-0000-4000-8000-00000000000b".format(inventory), now))
    return exchange(a, b, now)
}
