package org.olliefms.cab.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Whether the truck is being driven, which locks the screen to the next stop.
 *
 * It locks on the first fix at [START_MPH] and unlocks only after [UNLOCK_AFTER]
 * slower than [STOP_MPH], so stop-and-go traffic keeps it locked. Times are the
 * device's own running clock, never the wall clock, which can jump.
 */
class MotionGate {
    var driving: Boolean = false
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
            slowSince == null -> slowSince = at
        }
        return tick(at)
    }

    /** Call now and then between fixes. With none for [LOST_AFTER] the truck is taken as parked, such as in a shop. */
    fun tick(at: Duration): Boolean {
        val slow = slowSince
        val last = lastFix
        if (slow != null && at - slow >= UNLOCK_AFTER) driving = false
        if (last != null && at - last >= LOST_AFTER) driving = false
        return driving
    }

    companion object {
        const val START_MPH = 5.0
        const val STOP_MPH = 3.0
        val UNLOCK_AFTER = 30.seconds
        val LOST_AFTER = 5.minutes
    }
}
