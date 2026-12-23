package org.olliefms.cab.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripStop
import org.olliefms.sdk.models.TripStopFacility

fun stop(id: String, position: Long, due: String? = null, arrived: String? = null, left: String? = null, skipped: Boolean = false) =
    TripStop(
        id = id, position = position, type = "delivery", name = id, label = null,
        facility = TripStopFacility("f-$id", id, "Memphis", "TN"), timezone = "America/Chicago",
        appointmentStart = due, appointmentEnd = null, unscheduled = false, load = null, loadStop = null, notes = null,
        eta = null, actualArrival = arrived, actualDeparture = left, skipped = skipped, lateMinutes = null,
        dwellMinutes = null, arrivalSource = null, departureSource = null, geofencePaused = false,
        runningLateMinutes = null, etaOpensAt = null, facilityHours = null, appointmentRequired = null,
        facilityIssues = emptyList(),
    )

fun trip(id: String, status: String, vararg stops: TripStop) = Trip(
    id = id, tripNumber = id, status = status, truck = null, drivers = emptyList(), trailers = emptyList(),
    previousTripId = null, loadedMiles = null, deadheadMiles = null, notes = null, stops = stops.toList(),
    dispatch = null, startedAt = null, deliveredAt = null, unscheduledStops = 0, completion = null,
    cancellation = null, createdBy = "u", createdAt = "2026-12-23T00:00:00Z", updatedAt = "2026-12-23T00:00:00Z",
)

const val T1 = "2026-12-23T15:30:00-06:00"
const val T2 = "2026-12-23T17:00:00-06:00"

class TripNowTest {
    private val noon = Instant.parse("2026-12-23T18:00:00Z")

    @Test
    fun `the trip under way comes before one dispatched earlier`() {
        val under = trip("b", "in_transit", stop("s1", 1, T2))
        val sooner = trip("a", "dispatched", stop("s1", 1, T1))
        assertEquals("b", TripNow.of(listOf(sooner, under))?.trip?.id)
        assertEquals("a", TripNow.of(listOf(trip("c", "dispatched", stop("s", 1, T2)), sooner))?.trip?.id)
        assertNull(TripNow.of(listOf(trip("d", "assigned", stop("s", 1, T1)))))
    }

    @Test
    fun `the stop ahead moves on once the truck arrives`() {
        val driving = TripNow(trip("t", "in_transit", stop("two", 2, T1), stop("one", 1, left = T1), stop("three", 3)))
        assertEquals("two", driving.current?.id)
        assertEquals("two", driving.ahead?.id)
        val there = TripNow(trip("t", "in_transit", stop("two", 2, T1, arrived = T1), stop("x", 3, skipped = true), stop("four", 4)))
        assertTrue(there.arrived)
        assertEquals("two", there.current?.id)
        assertEquals("four", there.ahead?.id)
    }

    @Test
    fun `early, late and the clock are on the stop's own time`() {
        val s = stop("s", 1, T1)
        assertEquals(-50, s.lateBy(Instant.parse("2026-12-23T20:40:00Z")))
        assertEquals("2:40 PM", clock(Instant.parse("2026-12-23T20:40:00Z"), "America/Chicago", noon))
        assertEquals("Thu 8:00 AM", clock(Instant.parse("2026-12-24T14:00:00Z"), "America/Chicago", noon))
        assertEquals("Dec 30 8:00 AM", clock(Instant.parse("2026-12-30T14:00:00Z"), "America/Chicago", noon))
        assertEquals(listOf("0 min", "50 min", "1 h", "2 h 5 min"), listOf(0L, -50L, 60L, 125L).map(::span))
    }

    @Test
    fun `an ETA never goes into the past`() {
        assertEquals(noon.plusSeconds(900), moveEta(noon, 15, noon))
        assertEquals(noon, moveEta(noon, -60, noon))
        assertEquals(noon.plusSeconds(60), moveEta(noon, -60, noon.plusSeconds(1)))
    }

    @Test
    fun `a new ETA goes in the call before arrival, and to the next stop after`() {
        val eta = noon.plusSeconds(3600)
        val before = checkCall(TripNow(trip("t", "in_transit", stop("a", 1), stop("b", 2))), CallStatus.ON_SCHEDULE, "traffic", eta, noon)
        val call = (before.single() as Action.CheckCall).call
        assertEquals(listOf("en_route", null, "a", eta.toString()), listOf(call.status, call.delayReason, call.tripStopId, call.eta))
        val after = checkCall(TripNow(trip("t", "in_transit", stop("a", 1, arrived = T1), stop("b", 2))), CallStatus.DELAYED, "shipper_receiver", eta, noon)
        assertEquals(Action.Eta("t", "b", eta.toString()), after[0])
        val late = (after[1] as Action.CheckCall).call
        assertEquals(listOf("delayed", "shipper_receiver", "a", null), listOf(late.status, late.delayReason, late.tripStopId, late.eta))
    }
}
