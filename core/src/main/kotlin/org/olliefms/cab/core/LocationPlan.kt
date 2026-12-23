package org.olliefms.cab.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Decides which GPS fixes to keep and send, by the company's choices.
 *
 * Besides the steady pace, a point goes when the truck stops, once more while it
 * stands, when it moves off, and a minute later: the server times an arrival from
 * two points inside the facility, two minutes apart, and a departure from the
 * first one outside. At the slow pace it would miss a short stop without them.
 */
class LocationPlan {
    private var last: Duration? = null
    private var driving: Boolean? = null
    // When it last stopped or moved off, until its second point has gone.
    private var changedAt: Duration? = null

    /**
     * Whether to keep the fix taken at [at].
     *
     * @param offChargerFor how long the tablet has been without power; null on power
     */
    fun keep(at: Duration, driving: Boolean, offChargerFor: Duration?, choices: TabletChoices): Boolean {
        val away = offChargerFor != null && offChargerFor >= GRACE
        if (away && choices.locationOffCharger == TabletChoices.PAUSED) {
            // Its own pace starts afresh when it is back on power.
            last = null
            this.driving = null
            changedAt = null
            return false
        }
        val less = away && choices.locationOffCharger != TabletChoices.NORMAL
        val changed = driving != this.driving
        if (changed) changedAt = at
        this.driving = driving

        val since = last?.let { at - it }
        val again = changedAt?.let { at - it >= (if (driving) UNDER_WAY else STILL_THERE) } == true
        val every = when {
            driving -> (if (less) choices.locationOffChargerSeconds else choices.locationSeconds).seconds
            less -> PARKED_LESS
            else -> PARKED
        }
        val keep = changed || again || since == null || since >= every - JITTER
        if (again) changedAt = null
        if (keep) last = at
        return keep
    }

    companion object {
        val PARKED = 5.minutes
        val PARKED_LESS = 30.minutes
        val STILL_THERE = 3.minutes
        val UNDER_WAY = 1.minutes

        /** Power that comes back within this was a loose plug or the engine cranking, not the tablet leaving. */
        val GRACE = 2.minutes

        // Fixes come a little early or late: waiting for the next one would slow the pace.
        private val JITTER = 2_500.milliseconds

        /**
         * How often to ask the GPS where the truck is. Off the charger with nobody
         * looking, once a minute is enough to notice it move off or stop, unless
         * the company keeps the normal pace there.
         */
        fun sense(offChargerFor: Duration?, onScreen: Boolean, choices: TabletChoices): Duration {
            val away = offChargerFor != null && offChargerFor >= GRACE
            return if (!away || onScreen || choices.locationOffCharger == TabletChoices.NORMAL) 5.seconds else 60.seconds
        }
    }
}
