package org.olliefms.cab.core

import java.time.Instant
import java.time.OffsetDateTime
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
)

/** What waits for a driver to confirm. */
fun CabState.news(now: Instant): List<TripNews> = unconfirmed
    // Changed with nothing said of how: this tablet may not read it, so nobody can say here that they know.
    .filterNot { it.what == TripToConfirmWhatValues.CHANGED && it.changes.isEmpty() }
    .groupBy { listOf(it.tripId, it.version, it.what, it.changes) }.values
    .map { same ->
        same.first().run { TripNews(tripId, "Trip $tripNumber ${became(what)}", changes.map { it.shown(now) }, same.map { it.driver }, version) }
    }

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
        )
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
    val fcfs = appointmentKind == TripChangeValueAppointmentKindValues.FCFS
    val from = start?.instant() ?: return if (fcfs) "FCFS" else UNSET
    val zone = timezone ?: OffsetDateTime.parse(start).offset.id
    return (if (fcfs) "FCFS, " else "") + window(from, end?.instant(), zone, at)
}

/** "live_unload" to "Live unload" */
private fun plain(word: String) = word.replace('_', ' ').replaceFirstChar { it.uppercase() }
