package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** An attempt that is ringing: its [key] and the [alarm] as the user sees it. */
data class Ringing(val key: AttemptKey, val alarm: Alarm)

/** In-process view of what is ringing right now, shared between the service and the UI. */
object RingingState {
    private val _active = MutableStateFlow<Ringing?>(null)
    /** The attempt ringing now, with its key: what the ringing screen shows and its buttons act on. */
    val active: StateFlow<Ringing?> = _active

    private val _current = MutableStateFlow<Alarm?>(null)
    /** The alarm ringing now, for the list's "Ringing" button. */
    val current: StateFlow<Alarm?> = _current

    private val _queuedCount = MutableStateFlow(0)
    /** Alarms that fired while another one was already ringing and are waiting their turn. */
    val queuedCount: StateFlow<Int> = _queuedCount

    internal fun set(ringing: Ringing?, queued: Int) {
        _active.value = ringing
        _current.value = ringing?.alarm
        _queuedCount.value = queued
    }
}
