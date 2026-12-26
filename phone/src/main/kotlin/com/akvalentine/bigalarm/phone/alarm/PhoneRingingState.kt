package com.akvalentine.bigalarm.phone.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** An attempt that is ringing: its [key] and the [alarm] as the owner sees it. */
data class Ringing(val key: AttemptKey, val alarm: Alarm)

/** In-process view of what is ringing right now, shared by the ringing service, the ringing screen and the list. */
object PhoneRingingState {
    private val _active = MutableStateFlow<Ringing?>(null)

    /** The attempt ringing now, with its key: what the ringing screen shows and its buttons act on. */
    val active: StateFlow<Ringing?> = _active

    private val _queued = MutableStateFlow(0)

    /** Rings that fell due while another was ringing and wait their turn. */
    val queued: StateFlow<Int> = _queued

    internal fun set(ringing: Ringing?, queued: Int) {
        _active.value = ringing
        _queued.value = queued
    }
}
