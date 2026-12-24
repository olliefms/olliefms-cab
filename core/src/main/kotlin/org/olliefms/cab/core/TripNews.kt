package org.olliefms.cab.core

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.olliefms.sdk.models.TripChange
import org.olliefms.sdk.models.TripChangeValue
import org.olliefms.sdk.models.TripChangeValueAppointmentKindValues
import org.olliefms.sdk.models.TripChangeWhatValues
import org.olliefms.sdk.models.TripToConfirm
import org.olliefms.sdk.models.TripToConfirmDriver
import org.olliefms.sdk.models.TripToConfirmWhatValues

/** One thing that changed, the old beside the new. [was] is null for what is new, [now] for what is gone. */
data class Changed(val label: String, val was: String?, val now: String?)

/** What became of a trip since its drivers last said they know, once for all [drivers] who have the same to confirm. */
data class TripNews(
    val tripId: String,
    /** "Trip 4471 changed" */
    val title: String,
    val changes: List<Changed>,
    val drivers: List<TripToConfirmDriver>,
    /** What confirming covers: a change made after it waits by itself. */
    val version: Long,
    /** The driver nobody can be mistaken for: alone in the truck, and on the trip. */
    val alone: String? = null,
) {
    /** The name to put on a driver's button; null when it can only be theirs. */
    fun sayer(driver: TripToConfirmDriver): String? = when {
        driver.id == alone -> null
        // Two who share a last name and an initial.
        drivers.any { it.id != driver.id && shortName(it.name) == shortName(driver.name) } -> driver.name
        else -> shortName(driver.name)
    }
}

/** What waits for a driver to confirm. */
fun CabState.news(now: Instant): List<TripNews> = unconfirmed
    // Changed with nothing said of how, or in a way this version does not know: nobody can say here that they know.
    .filterNot { it.changes.isEmpty() && it.what !in ENDS }
    .groupBy { listOf(it.tripId, it.version, it.what, it.changes) }.values
    .map { same ->
        same.first().run { TripNews(tripId, "Trip $tripNumber ${became(what)}", changes.map { it.shown(now) }, same.map { it.driver }, version, alone(tripId)) }
    }

private fun CabState.alone(tripId: String): String? = self.roster.singleOrNull()?.driverProfileId
    ?.takeIf { id -> unconfirmed.none { it.tripId == tripId && it.driver.id != id } && trips.none { it.id == tripId && it.drivers.size > 1 } }

internal val ENDS = setOf(TripToConfirmWhatValues.TAKEN_BACK, TripToConfirmWhatValues.CANCELLED, TripToConfirmWhatValues.TONU, TripToConfirmWhatValues.REASSIGNED)

private const val UNSET = "Not set"

private fun became(what: String) = when (what) {
    TripToConfirmWhatValues.TAKEN_BACK -> "taken back, wait for dispatch"
    TripToConfirmWhatValues.CANCELLED -> "canceled"
    TripToConfirmWhatValues.TONU -> "canceled, truck ordered but not used"
    TripToConfirmWhatValues.REASSIGNED -> "given to another driver"
    else -> "changed"
}

private fun TripChange.shown(at: Instant): Changed {
    val stop = stopName ?: "Stop"
    val kind = stopType?.let(::plain) ?: "Stop"
    return when (what) {
        TripChangeWhatValues.STOP_ADDED -> Changed("$kind added", null, listOfNotNull(stopName, now?.text, now?.times(at)?.takeIf { it != UNSET }).joinToString("\n"))
        TripChangeWhatValues.STOP_REMOVED -> Changed("$kind removed", listOfNotNull(stopName, was?.text).joinToString("\n"), null)
        else -> Changed(
            when (what) {
                TripChangeWhatValues.TRIP_NOTES -> "Driver notes"
                TripChangeWhatValues.TRUCK, TripChangeWhatValues.TRAILERS, TripChangeWhatValues.DRIVERS, TripChangeWhatValues.STOP_ORDER -> plain(what)
                TripChangeWhatValues.REFERENCE -> "$stop, ${kind.lowercase()} number"
                else -> "$stop, ${plain(what).lowercase()}"
            },
            was.said(what, at), now.said(what, at),
        ).let {
            when {
                it.was != it.now -> it
                // The same hour on another clock.
                what == TripChangeWhatValues.APPOINTMENT && was?.timezone != now?.timezone -> it.copy(was = it.was + was.zone(), now = it.now + now.zone())
                // Different past what fits here: only how it is now.
                else -> it.copy(was = null)
            }
        }
    }
}

private fun TripChangeValue?.said(what: String, at: Instant): String = when {
    this == null -> "None"
    what == TripChangeWhatValues.APPOINTMENT -> times(at)
    what == TripChangeWhatValues.SERVICE_TYPE || what == TripChangeWhatValues.STOP_TYPE || what == TripChangeWhatValues.HAZMAT -> text?.let(::plain) ?: "None"
    else -> text?.ifBlank { null } ?: "None"
}

/** Each side on the clock it was booked on: a stop moved to another time zone had its old time on the old one. */
private fun TripChangeValue.times(at: Instant): String {
    val kind = when (appointmentKind) {
        TripChangeValueAppointmentKindValues.FCFS -> "FCFS"
        TripChangeValueAppointmentKindValues.TO_SCHEDULE -> "To be scheduled"
        else -> null
    }
    val from = start?.instant() ?: return kind ?: UNSET
    val zone = timezone ?: OffsetDateTime.parse(start).offset.id
    return listOfNotNull(kind, window(from, end?.instant(), zone, at)).joinToString(", ")
}

/** " EST" */
private fun TripChangeValue?.zone(): String {
    val at = this?.start?.instant() ?: return ""
    return runCatching { " " + DateTimeFormatter.ofPattern("zzz", Locale.US).format(at.atZone(ZoneId.of(timezone))) }.getOrDefault("")
}

/** "live_unload" to "Live unload" */
private fun plain(word: String) = word.replace('_', ' ').replaceFirstChar { it.uppercase() }
