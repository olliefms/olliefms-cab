package org.olliefms.cab.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** How often to record where the truck is. */
object LocationPlan {
    val DRIVING = 15.seconds
    val PARKED = 5.minutes

    /** Power that comes back within this was a loose plug or the engine cranking, not the tablet leaving. */
    val GRACE = 2.minutes

    /**
     * The time between points, or null while paused.
     *
     * @param offChargerFor how long the tablet has been without power; null on power
     * @param pauseOffCharger the company's choice: a tablet carried away must not move its truck
     */
    fun every(driving: Boolean, offChargerFor: Duration?, pauseOffCharger: Boolean): Duration? = when {
        pauseOffCharger && offChargerFor != null && offChargerFor >= GRACE -> null
        driving -> DRIVING
        else -> PARKED
    }
}
