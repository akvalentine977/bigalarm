package com.akvalentine.bigalarm.phone.ui

import com.akvalentine.bigalarm.phone.logic.Requirement

/**
 * What the status screen's buttons do: open the system screen where the owner can grant
 * [Requirement] (or ask for the notification permission). The activity supplies the real one;
 * screen tests record the calls.
 */
fun interface SystemActions {
    fun fix(requirement: Requirement)

    companion object {
        val None = SystemActions { }
    }
}
