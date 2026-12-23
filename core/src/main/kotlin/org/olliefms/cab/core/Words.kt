package org.olliefms.cab.core

import java.time.Instant
import org.olliefms.sdk.models.TripStop

/** "Memphis, TN" */
val TripStop.place: String get() = listOf(facility.city, facility.state).filter { it.isNotBlank() }.joinToString(", ")

/** "Delivery", "Empty move" */
val TripStop.kind: String get() = type.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** The appointment as a driver says it: "3:30 PM", or "2:00 PM to 4:00 PM" for a window. */
fun TripStop.appointment(now: Instant): String? {
    val from = appointmentStart?.instant()
    val to = appointmentEnd?.instant()
    return when {
        from != null && to != null && from != to -> "${clock(from, timezone, now)} to ${clock(to, timezone, now)}"
        else -> (from ?: to)?.let { clock(it, timezone, now) }
    }
}

/** The ETA the server has for the stop, while it is still to come. */
fun TripStop.etaAt(): Instant? = eta?.instant()

fun TripStop.arrivedAt(): Instant? = actualArrival?.instant()

/** The app in two lines, for Android's notification: where to, and when. */
fun summary(state: CabState, now: Instant): Pair<String, String> {
    val trip = state.now
    val stop = trip?.current
    val truck = state.self.truck?.unitNumber?.let { "Truck $it" } ?: "OllieFMS Cab"
    if (state.removed) return truck to "Not paired"
    if (stop == null) return truck to "No trip"
    val arrived = stop.arrivedAt()
    val eta = stop.etaAt()
    return stop.place.ifBlank { stop.name } to listOfNotNull(
        if (arrived != null) "Arrived ${clock(arrived, stop.timezone, now)}" else eta?.let { "ETA ${clock(it, stop.timezone, now)}" },
        stop.appointment(now)?.let { "Appt $it" },
    ).joinToString(", ")
}

/** What was refused, and why: "Arrival at Memphis, TN not taken: ..." */
fun CabState.told(refused: Refused): String {
    val action = refused.queued.action
    val (what, stopId) = when (action) {
        is Action.Arrive -> "Arrival" to action.stopId
        is Action.Depart -> "Departure" to action.stopId
        is Action.CheckCall -> "Check call" to null
        is Action.Trailers -> "Trailer change" to null
    }
    val at = stopId?.let { id -> trips.firstNotNullOfOrNull { trip -> trip.stops?.firstOrNull { it.id == id } } }
    val why = if (refused.code == "tablet-feature-off") "your company switched this off" else refused.reason ?: refused.code
    return listOfNotNull(what, at?.let { "at ${it.place.ifBlank { it.name }}" }, "not taken").joinToString(" ") + (why?.let { ": $it" } ?: "")
}
