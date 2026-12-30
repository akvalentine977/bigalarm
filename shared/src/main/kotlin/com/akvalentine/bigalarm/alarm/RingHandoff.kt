package com.akvalentine.bigalarm.alarm

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the device awake from the moment an alarm's broadcast arrives until the ringing service
 * has taken over: the one hand-over both apps make the same way.
 *
 * AlarmManager keeps the device awake only while the receiver's `onReceive` runs. The receiver
 * asks for the ringing service and returns; the service is created later, on the main thread, and
 * takes its own wake lock only once it has decided to ring. In between nothing holds the device,
 * and a watch goes back to sleep there: the ring then waits for whatever wakes the device next
 * (measured on a Galaxy Watch5: 5, 12 and 26 seconds after an on-time delivery). So the receiver
 * [hold]s this before asking for the service, and the service [release]s it when it holds its own
 * lock (it rings) or when it has stopped (nothing to ring). The hold ends by itself after
 * [HOLD_MILLIS] if neither happens, so it can never keep the device awake for good.
 *
 * One lock, not counted: a second [hold] (two alarms in one minute) renews the time and a single
 * [release] lets go. That is safe because a service that still has something due either rings
 * (its own lock) or has not stopped (it releases only when it stops or rings).
 */
class RingHandoff(private val newLock: () -> Lock) {

    /** The part of a wake lock this needs; [PowerManager.WakeLock] in the apps, a fake in tests. */
    interface Lock {
        val isHeld: Boolean
        fun acquire(timeoutMillis: Long)
        fun release()
    }

    private var lock: Lock? = null

    /** Whether the device is being kept awake by this right now. */
    val held: Boolean
        @Synchronized get() = lock?.isHeld == true

    /** Keeps the device awake for at most [HOLD_MILLIS] from now. */
    @Synchronized
    fun hold() {
        val l = lock ?: newLock().also { lock = it }
        l.acquire(HOLD_MILLIS)
    }

    /** Lets go, if held. */
    @Synchronized
    fun release() {
        lock?.let { if (it.isHeld) it.release() }
    }

    companion object {
        /** Far longer than a service start takes, far shorter than anything that would drain a battery. */
        const val HOLD_MILLIS = 60_000L

        private const val TAG = "BigAlarm:handoff"

        @Volatile
        private var instance: RingHandoff? = null

        /** The process's one hand-over lock. */
        fun of(context: Context): RingHandoff = instance ?: synchronized(this) {
            instance ?: RingHandoff {
                val wakeLock = context.applicationContext.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
                    .apply { setReferenceCounted(false) }
                object : Lock {
                    override val isHeld: Boolean get() = wakeLock.isHeld
                    override fun acquire(timeoutMillis: Long) = wakeLock.acquire(timeoutMillis)
                    override fun release() = wakeLock.release()
                }
            }.also { instance = it }
        }
    }
}
