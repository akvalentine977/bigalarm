package com.akvalentine.bigalarm.phone.logic

/**
 * What the phone's receiver does with each broadcast. Pure Kotlin (the actions as strings), so the
 * rule is tested on the JVM; the manifest's filter is checked on a device (ManifestTest).
 *
 * The app is not direct-boot aware: Android sends BOOT_COMPLETED only after the first unlock
 * following a restart, and the locked boot broadcast is never asked for. So an alarm due between
 * a restart and the first unlock does not ring; once unlocked, the reconcile registers everything
 * again and the shared rules decide about what fell due meanwhile (rung late within its ring time,
 * otherwise over).
 */
object ReceiverRules {
    enum class Reaction { RING, RESCHEDULE, IGNORE }

    /** The phone's own action for a due registration; the watch's is `com.akvalentine.bigalarm.action.FIRE`. */
    const val ACTION_FIRE = "com.akvalentine.bigalarm.phone.action.FIRE"

    private val RESCHEDULE_ON = setOf(
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
        "android.intent.action.MY_PACKAGE_REPLACED",
    )

    fun of(action: String?): Reaction = when (action) {
        ACTION_FIRE -> Reaction.RING
        in RESCHEDULE_ON -> Reaction.RESCHEDULE
        else -> Reaction.IGNORE
    }
}
