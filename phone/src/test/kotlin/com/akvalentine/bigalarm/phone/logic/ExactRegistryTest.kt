package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * The phone's exact-alarm registry (plan milestone 4, item 2): it registers with setAlarmClock
 * only when the system allows exact alarms, never anything inexact in its place, and records the
 * outcome of every call by alarm, so what the owner sees ("scheduled on this phone", "needs
 * permission", a cancellation) is what the system was actually asked and answered.
 */
class ExactRegistryTest {

    private val system = FakeAlarmClock()
    private val registry = ExactRegistry(system)
    private val uuid = "5c4e0000-0000-4000-8000-000000000001"
    private val t1 = 1_798_000_000_000L
    private fun key(at: Long, round: Int = 0) = AttemptKey(OccurrenceKey(uuid, 1, at), round)
    private fun zoned(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC)

    @Test
    fun anAllowedSetRegistersAnAlarmClockAndIsRecordedAsScheduled() {
        registry.set(4, key(t1), zoned(t1))
        assertEquals(mapOf(key(t1) to (4L to t1)), system.registered.toMap())
        assertEquals(ExactRecord(key(t1), t1, ExactOutcome.SCHEDULED), registry.ledger.records.value[uuid])
        assertFalse(registry.ledger.anyRefused)
    }

    @Test
    fun aRefusedSetRegistersNothingAndIsRecordedAsRefused() {
        system.allowed = false
        registry.set(4, key(t1), zoned(t1))
        assertEquals(emptyList<String>(), system.calls)
        assertEquals(ExactOutcome.REFUSED, registry.ledger.records.value[uuid]?.outcome)
        assertTrue(registry.ledger.anyRefused)
    }

    @Test
    fun aSecurityExceptionIsCaughtAndRecordedAsRefused() {
        system.refuseWith = SecurityException("no")
        registry.set(4, key(t1), zoned(t1))
        assertTrue(system.registered.isEmpty())
        assertEquals(ExactOutcome.REFUSED, registry.ledger.records.value[uuid]?.outcome)
    }

    @Test
    fun aCancelRemovesTheRegistrationAndIsRecorded() {
        registry.set(4, key(t1), zoned(t1))
        registry.cancel(key(t1))
        assertTrue(system.registered.isEmpty())
        assertEquals(ExactOutcome.CANCELLED, registry.ledger.records.value[uuid]?.outcome)
    }

    @Test
    fun cancellingAnOlderAttemptLeavesTheNewerOneScheduled() {
        registry.set(4, key(t1 + 60_000, round = 1), zoned(t1 + 60_000))
        registry.cancel(key(t1))
        assertEquals(ExactOutcome.SCHEDULED, registry.ledger.records.value[uuid]?.outcome)
        assertEquals(key(t1 + 60_000, round = 1), registry.ledger.records.value[uuid]?.key)
    }

    @Test
    fun thePhoneHasNoRegistrationsOfEarlierReleasesToRetire() {
        assertEquals(0, registry.retireLegacy(listOf(1L, 2L, 3L)))
        assertEquals(emptyList<String>(), system.calls)
        assertNull(registry.ledger.records.value[uuid])
    }
}
