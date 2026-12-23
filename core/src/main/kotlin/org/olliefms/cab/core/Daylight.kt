package org.olliefms.cab.core

/**
 * Day or night colours, by the light in the cab. Between the two levels, and
 * for a passing shadow or headlight, it stays as it was.
 */
class Daylight {
    private var day: Boolean? = null
    private var since: Long? = null

    /** Takes a reading; true for day colours. */
    fun lux(value: Float, atMillis: Long): Boolean {
        val was = day ?: (value >= (DAY_LUX + NIGHT_LUX) / 2).also { day = it }
        val turning = if (was) value < NIGHT_LUX else value > DAY_LUX
        if (!turning) {
            since = null
            return was
        }
        val start = since ?: atMillis.also { since = it }
        if (atMillis - start < STEADY_MILLIS) return was
        since = null
        day = !was
        return !was
    }

    private companion object {
        const val DAY_LUX = 200f
        const val NIGHT_LUX = 60f
        const val STEADY_MILLIS = 4_000L
    }
}
