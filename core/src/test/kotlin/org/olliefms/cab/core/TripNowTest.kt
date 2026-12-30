package org.olliefms.cab.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripStop
import org.olliefms.sdk.models.TripStopFacility
import org.olliefms.sdk.models.TripStopFacilityAddress
import org.olliefms.sdk.models.TripStopFacilityContactsItem
import org.olliefms.sdk.orNull

fun stop(id: String, position: Long, due: String? = null, arrived: String? = null, left: String? = null, skipped: Boolean = false) =
    TripStop(
        id = id, position = position, type = "delivery", name = id, label = null,
        facility = TripStopFacility(
            "f-$id", id, "Memphis", "TN", TripStopFacilityAddress("4100 Paper Mill Rd", null, "Memphis", "TN", "38118", "US"),
            lat = null, lng = null, driverInstructions = null, contacts = emptyList(),
        ),
        timezone = "America/Chicago", appointmentKind = null, serviceType = null, reference = null,
        appointmentStart = due, appointmentEnd = null, unscheduled = false, load = null, loadStop = null, notes = null,
        eta = null, actualArrival = arrived, actualDeparture = left, skipped = skipped, lateMinutes = null,
        dwellMinutes = null, arrivalSource = null, departureSource = null, geofencePaused = false,
        runningLateMinutes = null, arrivalGrace = null, etaOpensAt = null, facilityHours = null, appointmentRequired = null,
        facilityIssues = emptyList(),
    )

fun trip(id: String, status: String, vararg stops: TripStop) = Trip(
    id = id, tripNumber = id, status = status, truck = null, drivers = emptyList(), trailers = emptyList(),
    previousTripId = null, loadedMiles = null, deadheadMiles = null, loadedMilesSource = null, deadheadMilesSource = null, notes = null, stops = stops.toList(),
    dispatch = null, startedAt = null, deliveredAt = null, unscheduledStops = 0, planVersion = null, trailersFollowTruck = true, completion = null,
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
    fun `a GPS app gets the exact spot, or the address where there is none`() {
        val s = stop("Halden Paper", 1)
        assertEquals("geo:0,0?q=4100%20Paper%20Mill%20Rd%2C%20Memphis%2C%20TN%2038118", s.geo())
        assertEquals("geo:35.1,-90.0?q=35.1,-90.0(Halden%20Paper)", s.copy(facility = s.facility.copy(lat = 35.1, lng = -90.0)).geo())
    }

    @Test
    fun `what the gate and the dock ask for comes first, then who to call`() {
        val s = stop("s", 1).run {
            copy(
                reference = "88123", serviceType = "live_unload", notes = " ",
                facility = facility.copy(driverInstructions = "North gate", contacts = listOf(TripStopFacilityContactsItem(null, "Dock", "555-0100"))),
            )
        }
        assertEquals(listOf("Delivery number 88123", "North gate", "Dock, 555-0100"), s.details())
        assertEquals("Delivery, live unload", s.handling)
    }

    @Test
    fun `times go to the server in whole seconds`() {
        assertEquals("2026-12-23T18:00:00Z", noon.plusNanos(35_249_186).stamp())
    }

    @Test
    fun `an ETA never goes into the past`() {
        assertEquals(noon.plusSeconds(900), moveEta(noon, 15, noon))
        assertEquals(noon, moveEta(noon, -60, noon))
        assertEquals(noon.plusSeconds(60), moveEta(noon, -60, noon.plusSeconds(1)))
    }

    @Test
    fun `a new ETA is for the stop ahead`() {
        val eta = noon.plusSeconds(3600)
        fun sent(arrived: String?, status: CallStatus, eta: Instant?) = checkCall(
            TripNow(trip("t", "in_transit", stop("a", 1, arrived = arrived), stop("b", 2))), status, "traffic", eta, noon,
        ).call.let { listOf(it.status, it.delayReason.orNull(), it.tripStopId.orNull(), it.eta.orNull()) }
        assertEquals(listOf("en_route", null, "a", "$eta"), sent(null, CallStatus.ON_SCHEDULE, eta))
        assertEquals(listOf("at_stop", null, "a", null), sent(T1, CallStatus.ON_SCHEDULE, null))
        assertEquals(listOf("delayed", "traffic", "b", "$eta"), sent(T1, CallStatus.DELAYED, eta))
    }
}
