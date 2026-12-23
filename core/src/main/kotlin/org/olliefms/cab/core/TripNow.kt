package org.olliefms.cab.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripStop

/** A stop already left, the one the truck is at, the one it is going to, or one after. */
enum class Standing(val label: String) {
    PAST("Past stop"), CURRENT("Current stop"), NEXT("Next stop"), FUTURE("Future stop"),
}

/** The trip the truck is on, and where it is in it. */
class TripNow(val trip: Trip) {
    /** Stops still part of the trip, in order. */
    val stops: List<TripStop> = trip.stops.orEmpty().filterNot { it.skipped }.sortedBy { it.position }

    /** The first stop not left yet, as the server's geofence sees it; null when all are done. */
    val current: TripStop? = stops.firstOrNull { it.actualDeparture == null }

    val arrived: Boolean = current?.actualArrival != null

    /** The stop being driven to: the current one until the truck arrives, then the one after. An ETA is for this one. */
    val ahead: TripStop? = if (arrived) stops.getOrNull(stops.indexOf(current) + 1) else current

    /** Where a stop stands beside the truck. */
    fun placeOf(stop: TripStop): Standing = when {
        stop.actualDeparture != null -> Standing.PAST
        stop.id == ahead?.id -> Standing.NEXT
        stop.id == current?.id -> Standing.CURRENT
        else -> Standing.FUTURE
    }

    companion object {
        /** The trip under way, else the dispatched one that starts first. Trips not dispatched are not the driver's yet. */
        fun of(trips: List<Trip>): TripNow? {
            val open = trips.filter { it.status == "in_transit" || it.status == "dispatched" }.map(::TripNow)
            return open.filter { it.current != null }.minWithOrNull(
                compareBy<TripNow> { if (it.trip.status == "in_transit") 0 else 1 }
                    .thenBy { it.current?.dueAt() ?: Instant.MAX }
                    .thenBy { it.trip.id },
            )
        }
    }
}

/** When the stop must be reached by: the end of its window, or its set time. */
fun TripStop.dueAt(): Instant? = (appointmentEnd ?: appointmentStart)?.instant()

/** Minutes late (negative: early) reaching the stop at [eta]; null without an appointment. */
fun TripStop.lateBy(eta: Instant): Long? = dueAt()?.let { Duration.between(it, eta).toMinutes() }

internal fun String.instant(): Instant? = runCatching { OffsetDateTime.parse(this).toInstant() }.getOrNull()

/** An ETA moved by a button, never into the past, in whole minutes. */
fun moveEta(from: Instant, byMinutes: Long, now: Instant): Instant {
    val moved = from.plusSeconds(byMinutes * 60)
    return Instant.ofEpochSecond((maxOf(moved, now).epochSecond + 59) / 60 * 60)
}

/** A time on the stop's own clock, with the weekday unless it is today there: "2:40 PM", "Thu 8:00 AM". */
fun clock(at: Instant, zone: String, now: Instant, locale: Locale = Locale.US): String {
    val z = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.of("UTC"))
    val local = at.atZone(z)
    val today: LocalDate = now.atZone(z).toLocalDate()
    val days = local.toLocalDate().toEpochDay() - today.toEpochDay()
    val pattern = when {
        days == 0L -> "h:mm a"
        days in 1..6 -> "EEE h:mm a"
        else -> "MMM d h:mm a"
    }
    return local.format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** "50 min", "1 h", "2 h 5 min". */
fun span(minutes: Long): String {
    val m = kotlin.math.abs(minutes)
    return listOfNotNull(
        (m / 60).takeIf { it > 0 }?.let { "$it h" },
        (m % 60).takeIf { it > 0 || m == 0L }?.let { "$it min" },
    ).joinToString(" ")
}
