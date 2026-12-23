package org.olliefms.cab.core

import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong
import org.olliefms.sdk.models.HosPlan
import org.olliefms.sdk.models.HosPlanEventTypeValues
import org.olliefms.sdk.models.HosPlanWarningsItemCodeValues
import org.olliefms.sdk.models.TripStop

/** Miles by road to a stop, from where the server last saw the truck. */
data class Miles(val stopId: String, val miles: Double, val at: Instant)

/** When the truck should reach a stop, going by where it was some time ago. */
data class Estimate(val stopId: String, val arrives: Instant)

/**
 * When a truck so many miles away at [at] reaches the stop. It counts from there and then, not from now: a truck
 * nobody has heard from since is taken to have driven on. [minutes] is the driving the router counts; without it the
 * miles take what they take a truck. [plan], the server's, says what breaks and rests come on the way.
 */
internal fun estimate(stopId: String, miles: Double, minutes: Long?, at: Instant, plan: HosPlan?): Estimate {
    val driving = minutes?.let(Duration::ofMinutes) ?: drive(miles)
    return Estimate(stopId, at + driving + (plan?.pauses(stopId) ?: pauses(driving)))
}

/** Slower for the last miles, off the highway, so that a short run across town is not promised too soon. */
private fun drive(miles: Double): Duration {
    val town = minOf(miles, TOWN_MILES)
    return Duration.ofSeconds(((town / TOWN_MPH + (miles - town) / ROAD_MPH) * 3_600).roundToLong())
}

/** What the law asks of a rested driver over so much driving: 30 minutes after 8 hours, 10 hours after 11. */
private fun pauses(driving: Duration): Duration {
    val shifts = (driving.seconds - 1).coerceAtLeast(0) / DRIVE_LIMIT.seconds
    val rest = driving - DRIVE_LIMIT.multipliedBy(shifts)
    return Duration.ofHours(10).multipliedBy(shifts) + Duration.ofMinutes(30).multipliedBy(shifts + if (rest > BEFORE_BREAK) 1 else 0)
}

// Null when the hours it goes by are old: it would put in rests for driving that was not done.
private fun HosPlan.pauses(stopId: String): Duration? {
    val first = stops.firstOrNull()?.takeIf { it.tripStopId == stopId }?.arriveAt?.instant() ?: return null
    if (warnings.any { it.code in OLD_HOURS }) return null
    return events.filter { it.type in PAUSES }.fold(Duration.ZERO) { sum, event ->
        val from = event.from.instant()
        val to = event.to.instant()
        if (from == null || to == null || to > first) sum else sum + Duration.between(from, to)
    }
}

/**
 * The ETA to show. While driving, the one from where the truck is. Standing, the later of that and what was told
 * to the office: the truck cannot be there sooner, and the driver may know why it will take longer.
 */
fun CabState.eta(stop: TripStop, now: Instant, driving: Boolean): Instant? {
    val told = stop.etaAt()
    val live = estimate?.takeIf { it.stopId == stop.id }?.arrives ?: return told
    // Long past, with no word since: neither it nor what was said before it can be right.
    val arrives = if (Duration.between(live, now) > OVERDUE) null else maxOf(live, now)
    return if (driving) arrives else listOfNotNull(arrives, told).maxOrNull()
}

private const val TOWN_MILES = 10.0
private const val TOWN_MPH = 30.0
private const val ROAD_MPH = 55.0
private val DRIVE_LIMIT = Duration.ofHours(11)
private val BEFORE_BREAK = Duration.ofHours(8)
private val OVERDUE = Duration.ofMinutes(10)
private val OLD_HOURS = setOf(HosPlanWarningsItemCodeValues.HOURS_AGED, HosPlanWarningsItemCodeValues.TRUCK_MOVED)
private val PAUSES = setOf(
    HosPlanEventTypeValues.BREAK, HosPlanEventTypeValues.REST, HosPlanEventTypeValues.SPLIT_REST,
    HosPlanEventTypeValues.RECAP, HosPlanEventTypeValues.RESTART,
)
