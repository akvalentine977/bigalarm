package com.akvalentine.bigalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ringing services' stop decision against a model of Android's rule for a started service:
 * each start gets the next id when it is issued, before the service's main thread delivers it,
 * and stopSelfResult(id) stops only when id is the newest issued (-1 stops unconditionally).
 */
class RingServiceStopTest {

    /** Android's side: the newest start id issued to the service, and the stop requests it saw. */
    private class Android {
        var issued = 0
        var stopped = false
        val asked = mutableListOf<Int>()

        fun issue(): Int = ++issued

        fun stopSelfResult(id: Int): Boolean {
            asked += id
            if (id >= 0 && id != issued) return false
            stopped = true
            return true
        }
    }

    @Test
    fun anIdleServiceWhoseLastStartWasTakenStops() {
        val system = Android()
        val stop = RingServiceStop()
        stop.started(system.issue())
        assertTrue(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertTrue(stop.stopping)
        assertTrue(system.stopped)
        assertEquals(listOf(1), system.asked)
    }

    @Test
    fun aStartIssuedButNotYetDeliveredKeepsTheServiceUpForIt() {
        val system = Android()
        val stop = RingServiceStop()
        stop.started(system.issue())
        // The ring ended (Dismiss decided, nothing due); B's start is issued in that instant and is
        // still queued behind the step that asks to stop.
        val b = system.issue()
        assertFalse("Android refuses: B's start is on its way", stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertFalse("not stopping, so B's decision is carried out", stop.stopping)
        assertFalse(system.stopped)
        // B's command arrives on this instance; once B is over, the service stops for it.
        stop.started(b)
        assertTrue(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertEquals(listOf(1, 2), system.asked)
    }

    @Test
    fun itNeverAsksForAnUnconditionalStop() {
        val system = Android()
        val stop = RingServiceStop()
        // The restart check made in onCreate can finish before the first command is delivered.
        system.issue()
        assertFalse(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertTrue("Android was not asked at all", system.asked.isEmpty())
        assertFalse(system.stopped)
    }

    @Test
    fun aBusyServiceDoesNotAskAndAStoppingOneDoesNotAskAgain() {
        val system = Android()
        val stop = RingServiceStop()
        stop.started(system.issue())
        assertFalse(stop.tryStop(idle = false, stopSelfResult = system::stopSelfResult))
        assertTrue(system.asked.isEmpty())
        assertTrue(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertFalse(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertEquals(listOf(1), system.asked)
    }

    @Test
    fun startIdsTakenOutOfOrderKeepTheNewest() {
        val system = Android()
        val stop = RingServiceStop()
        val first = system.issue()
        val second = system.issue()
        stop.started(second)
        stop.started(first)
        assertTrue(stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult))
        assertEquals(listOf(2), system.asked)
    }

    @Test
    fun randomInterleavingsNeverLeaveACommandToAStoppedInstance() {
        val random = java.util.Random(4242)
        repeat(2_000) { run ->
            val system = Android()
            val stop = RingServiceStop()
            val queued = ArrayDeque<Int>()
            var lost = 0
            repeat(30) {
                when (random.nextInt(3)) {
                    // A start issued to this instance (after Android agreed to a stop, a new instance gets it).
                    0 -> if (!system.stopped) queued.addLast(system.issue())
                    // Delivered on the main thread: lost if this instance had already been told to stop.
                    1 -> queued.removeFirstOrNull()?.let { id -> if (stop.stopping) lost++ else stop.started(id) }
                    else -> stop.tryStop(idle = true, stopSelfResult = system::stopSelfResult)
                }
            }
            assertEquals("run $run: commands delivered to a stopped instance", 0, lost)
            assertTrue("run $run: never -1", system.asked.none { it < 0 })
        }
    }
}
