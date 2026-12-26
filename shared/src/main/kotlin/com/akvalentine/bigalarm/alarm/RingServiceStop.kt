package com.akvalentine.bigalarm.alarm

/**
 * When a ringing service may stop: the one decision both apps' ringing services make the same way.
 *
 * A service that finds nothing due stops itself, but Android may already have issued it a newer
 * start (a second alarm due, a snooze's re-ring, a Dismiss) that its main thread has not yet
 * delivered: a coroutine step resuming on the main thread can run ahead of that command. Stopping
 * then would leave the command to an instance that is going away, which decides the ring (persisted
 * as ringing) and then drops its sound. So the service asks Android to stop only for the newest
 * start it has taken (`Service.stopSelfResult` with that id), which Android refuses while a newer
 * one is on its way; the service then stays up, with everything still running, for that command.
 * Once Android has agreed, every start it has issued to this instance has been delivered, and
 * any later start creates a new instance.
 *
 * Main thread only. [stopping] is true from the moment Android has agreed: nothing more may start.
 */
class RingServiceStop {

    /** The newest start id taken in onStartCommand; 0 before the first (Android's ids start at 1). */
    private var newestStart = 0

    var stopping = false
        private set

    /** Records a start command as it is taken (call first thing in onStartCommand). */
    fun started(startId: Int) {
        if (startId > newestStart) newestStart = startId
    }

    /**
     * Stops if [idle] (nothing due, no decision on its way) and Android agrees that no newer start
     * has been issued. [stopSelfResult] is the service's own; it is asked only when idle, and only
     * with a start id this instance has taken, never the unconditional -1. Returns true when this
     * call stopped the service: the caller then releases what it holds.
     */
    fun tryStop(idle: Boolean, stopSelfResult: (startId: Int) -> Boolean): Boolean {
        if (stopping || !idle) return false
        // Before the first command is taken, a stop could only be unconditional; that command will ask again.
        if (newestStart == 0) return false
        if (!stopSelfResult(newestStart)) return false
        stopping = true
        return true
    }
}
