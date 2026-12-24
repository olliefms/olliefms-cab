package org.olliefms.cab.core

import java.net.URLEncoder
import java.time.Instant
import org.olliefms.sdk.models.TripStop

/** "Memphis, TN" */
val TripStop.place: String get() = listOf(facility.city, facility.state).filter { it.isNotBlank() }.joinToString(", ")

/** "Delivery", "Empty move" */
val TripStop.kind: String get() = type.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** "Delivery, live unload" */
val TripStop.handling: String get() = listOfNotNull(kind, serviceType?.replace('_', ' ')).joinToString(", ")

val TripStop.street: String get() = listOfNotNull(facility.address.line1, facility.address.line2).filter { it.isNotBlank() }.joinToString(", ")

/** "Memphis, TN 38118" */
val TripStop.town: String get() = listOfNotNull(place, facility.address.postalCode).filter { it.isNotBlank() }.joinToString(" ")

/** What the driver needs at the gate and the dock, a line each. */
fun TripStop.details(): List<String> = listOfNotNull(
    load?.loadNumber?.let { "Load $it" },
    (reference ?: loadStop?.reference)?.let { "$kind number $it" },
    notes,
    load?.specialInstructions,
    facility.driverInstructions,
).filter { it.isNotBlank() } + facility.contacts.map { c -> listOfNotNull(c.role, c.name, c.phone).filter { it.isNotBlank() }.joinToString(", ") }

/** Where a GPS app is to go: the exact spot with the stop's name on it, else the address to look up. */
fun TripStop.geo(): String {
    fun plain(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    val lat = facility.lat
    val lng = facility.lng
    if (lat != null && lng != null) return "geo:$lat,$lng?q=$lat,$lng(${plain(facility.name)})"
    return "geo:0,0?q=" + plain(listOf(street.ifBlank { facility.name }, town).filter { it.isNotBlank() }.joinToString(", "))
}

/** The appointment as a driver says it: "3:30 PM", or "2:00 PM to 4:00 PM" for a window. */
fun TripStop.appointment(now: Instant): String? {
    val from = appointmentStart?.instant()
    val to = appointmentEnd?.instant()
    return (from ?: to)?.let { window(it, to, timezone, now) }
}

internal fun window(from: Instant, to: Instant?, zone: String, now: Instant): String =
    clock(from, zone, now) + if (to != null && to != from) " to ${clock(to, zone, now)}" else ""

/** The ETA the server has for the stop, while it is still to come. */
fun TripStop.etaAt(): Instant? = eta?.instant()

fun TripStop.arrivedAt(): Instant? = actualArrival?.instant()

fun TripStop.leftAt(): Instant? = actualDeparture?.instant()

/** The line at the top: "Truck 101 / Trailer 5312 / Dale Harris / Ana Ruiz", with "D. Harris / A. Ruiz" when [short]. */
fun CabState.aboard(short: Boolean = false): String {
    val units = if (self.tablet.trailers) trailers.map { it.unit } else emptyList()
    val names = self.roster.mapNotNull { it.name?.trim()?.ifEmpty { null } }
        .map { if (short) shortName(it) else it }
    return listOfNotNull(
        self.truck?.unitNumber?.let { "Truck $it" },
        if (units.isEmpty()) null else (if (units.size == 1) "Trailer " else "Trailers ") + units.joinToString(" + "),
    ).plus(names).joinToString(" / ")
}

/** "D. Harris" */
fun shortName(name: String): String = if (' ' in name) "${name.take(name.offsetByCodePoints(0, 1))}. ${name.substringAfter(' ').trim()}" else name

/** What to say with no stop ahead. A trip that ends on a waypoint stays open: the office has still to say where next. */
fun CabState.idle(): String =
    trips.map(::TripNow).filter { it.stops.isNotEmpty() && it.current == null }
        .maxByOrNull { it.stops.last().leftAt() ?: Instant.MIN }
        ?.let { "Trip ${it.trip.tripNumber} ${if (it.stops.last().type == "waypoint") "is waiting for its next stop" else "done"}" } ?: "No trip"

/** The app in two lines, for Android's notification: where to, and when. */
fun summary(state: CabState, now: Instant): Pair<String, String> {
    val trip = state.now
    val stop = trip?.current
    val truck = state.self.truck?.unitNumber?.let { "Truck $it" } ?: "OllieFMS Cab"
    if (state.removed) return truck to "Not paired"
    state.shut?.let { return truck to it }
    val news = state.news(now).firstOrNull()?.title
    if (stop == null) return truck to (news ?: state.idle())
    val arrived = stop.arrivedAt()
    val eta = state.eta(stop, now, driving = false)
    return stop.place.ifBlank { stop.name } to listOfNotNull(
        news,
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
        is Action.Hook -> "Hooking ${action.trailer.unit}" to null
        is Action.Drop -> "Dropping ${action.trailer.unit}" to null
        is Action.Hours -> "Hours" to null
        is Action.Confirm -> "Confirmation" to null
    }
    val at = stopId?.let { id -> trips.firstNotNullOfOrNull { trip -> trip.stops?.firstOrNull { it.id == id } } }
    val why = when {
        refused.code == "tablet-feature-off" || refused.code == "feature-off" -> "your company switched this off"
        // The server's words are for the office, about a trip.
        refused.code == "on-another-trip" && (action is Action.Hook || action is Action.Drop) -> "a trailer is on another trip"
        else -> refused.reason ?: refused.code
    }
    return listOfNotNull(what, at?.let { "at ${it.place.ifBlank { it.name }}" }, "not taken").joinToString(" ") + (why?.let { ": $it" } ?: "")
}
