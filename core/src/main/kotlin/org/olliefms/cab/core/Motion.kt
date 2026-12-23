package org.olliefms.cab.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Whether the truck is being driven, which locks the screen to the next stop.
 *
 * It locks on the first fix at [START_MPH] and unlocks only on fixes [UNLOCK_AFTER]
 * apart, all slower than [STOP_MPH], so stop-and-go traffic keeps it locked. Times are the
 * device's own running clock, never the wall clock, which can jump.
 *
 * Losing the GPS never unlocks it, or turning location off would. After
 * [LOST_AFTER] it is [lost], and then the driver may say the truck is parked.
 *
 * @param driving how it was when the app last ran, so that a restart does not unlock it
 */
class MotionGate(driving: Boolean = false) {
    var driving: Boolean = driving
        private set
    private var slowSince: Duration? = null
    private var lastFix: Duration? = null

    /** Takes a fix. One without a speed says nothing either way. */
    fun fix(speedMph: Double?, at: Duration): Boolean {
        if (speedMph == null || !speedMph.isFinite()) return tick(at)
        lastFix = at
        when {
            speedMph >= START_MPH -> {
                driving = true
                slowSince = null
            }
            speedMph >= STOP_MPH -> slowSince = null
            else -> {
                val since = slowSince ?: at.also { slowSince = it }
                if (at - since >= UNLOCK_AFTER) driving = false
            }
        }
        return driving
    }

    /** Call now and then between fixes. */
    fun tick(at: Duration): Boolean {
        if (lastFix == null) lastFix = at
        return driving
    }

    /** Locked, with no speed from the GPS for so long that it may be wrong. */
    fun lost(at: Duration): Boolean = driving && lastFix?.let { at - it >= LOST_AFTER } == true

    /** The driver says the truck is parked. The next fix at speed locks it again. */
    fun park() {
        driving = false
        slowSince = null
    }

    companion object {
        const val START_MPH = 5.0
        const val STOP_MPH = 3.0
        val UNLOCK_AFTER = 30.seconds
        val LOST_AFTER = 5.minutes
    }
}
