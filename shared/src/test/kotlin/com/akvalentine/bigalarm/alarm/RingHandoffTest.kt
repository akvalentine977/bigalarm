package com.akvalentine.bigalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hand-over lock's own rules, with a lock that records what it was asked. */
class RingHandoffTest {

    private class FakeLock : RingHandoff.Lock {
        val acquired = mutableListOf<Long>()
        var releases = 0
        override var isHeld = false
        override fun acquire(timeoutMillis: Long) {
            acquired += timeoutMillis
            isHeld = true
        }
        override fun release() {
            check(isHeld) { "released while not held" }
            releases++
            isHeld = false
        }
    }

    private val made = mutableListOf<FakeLock>()
    private val handoff = RingHandoff { FakeLock().also { made += it } }

    @Test
    fun nothingIsHeldAndNoLockIsMadeBeforeTheFirstHold() {
        assertFalse(handoff.held)
        handoff.release()
        assertTrue("no lock made", made.isEmpty())
    }

    @Test
    fun aHoldIsAlwaysTimedSoItCannotLastForGood() {
        handoff.hold()
        assertTrue(handoff.held)
        assertEquals(listOf(RingHandoff.HOLD_MILLIS), made.single().acquired)
        assertTrue("a minute at most", RingHandoff.HOLD_MILLIS in 1..60_000L)
    }

    @Test
    fun aSecondHoldRenewsTheSameLockAndOneReleaseLetsGo() {
        handoff.hold()
        handoff.hold()
        assertEquals("one lock", 1, made.size)
        assertEquals("renewed", 2, made.single().acquired.size)
        handoff.release()
        assertFalse(handoff.held)
        assertEquals(1, made.single().releases)
    }

    @Test
    fun aReleaseWhenNotHeldDoesNothing() {
        handoff.hold()
        handoff.release()
        handoff.release()
        assertEquals("the lock is not released twice", 1, made.single().releases)
        // The system let go by itself (the time ran out): a late release must not throw either.
        handoff.hold()
        made.single().isHeld = false
        handoff.release()
        assertEquals(1, made.single().releases)
    }
}
