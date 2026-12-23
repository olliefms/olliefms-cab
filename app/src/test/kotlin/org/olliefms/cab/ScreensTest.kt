package org.olliefms.cab

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.CallStatus
import org.olliefms.cab.core.Miles
import org.olliefms.cab.core.TabletChoices
import org.olliefms.cab.core.TabletSelf
import org.olliefms.cab.core.TripNow
import org.olliefms.cab.ui.CabTheme
import org.olliefms.cab.ui.Doing
import org.olliefms.cab.ui.DrivingScreen
import org.olliefms.cab.ui.Need
import org.olliefms.cab.ui.Notice
import org.olliefms.cab.ui.PairScreen
import org.olliefms.cab.ui.SetupScreen
import org.olliefms.cab.ui.StoppedScreen
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripStop
import org.olliefms.sdk.models.TripStopFacility
import org.olliefms.sdk.models.TripStopFacilityAddress
import org.olliefms.sdk.models.TripStopFacilityContactsItem
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val WIDE = "w1280dp-h752dp-mdpi"
private const val SMALL = "w960dp-h552dp-mdpi"
private const val SPLIT = "w420dp-h752dp-mdpi"
private const val SHORT = "w360dp-h520dp-mdpi"

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = android.app.Application::class, qualifiers = WIDE)
class ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-23T20:41:00Z")
    private val did = mutableListOf<Any?>()
    private val doing = object : Doing {
        override fun act(action: Action, said: String) { did += action }
        override fun checkCall(now: TripNow, status: CallStatus, reason: String?, eta: Instant?) { did.add(listOf(status, reason, eta)) }
        override fun navigate(stop: TripStop) { did += stop.id }
        override fun now(): Instant = this@ScreensTest.now
    }

    private fun stop(id: String, position: Long, type: String, name: String, city: String, state: String, due: String, eta: String? = null, arrived: String? = null, left: String? = null, notes: String? = null) = TripStop(
        id = id, position = position, type = type, name = name, label = null, facility = TripStopFacility(
            "f$id", name, city, state, TripStopFacilityAddress("4100 Paper Mill Rd", null, city, state, "38118", "US"), null, null,
            driverInstructions = if (id == "2") "Scale out before leaving." else null,
            contacts = if (id == "2") listOf(TripStopFacilityContactsItem("Maria", "Dock", "901-555-0100")) else emptyList(),
        ),
        timezone = "America/Chicago", appointmentKind = "appointment", serviceType = if (id == "2") "live_unload" else null, reference = if (id == "2") "88123" else null, appointmentStart = due, appointmentEnd = null, unscheduled = false, load = null, loadStop = null,
        notes = notes, eta = eta, actualArrival = arrived, actualDeparture = left, skipped = false, lateMinutes = null, dwellMinutes = null,
        arrivalSource = null, departureSource = null, geofencePaused = false, runningLateMinutes = null, etaOpensAt = null,
        facilityHours = null, appointmentRequired = null, facilityIssues = emptyList(),
    )

    private fun state(arrived: Boolean = false, choices: TabletChoices = TabletChoices()) = CabState(
        TabletSelf(TabletSelf.Truck("t", "1208"), listOf(TabletSelf.Seated("d", "Dale Harris")), choices),
        listOf(
            Trip(
                id = "trip", tripNumber = "4471", status = "in_transit", truck = null, drivers = emptyList(), trailers = emptyList(),
                previousTripId = null, loadedMiles = null, deadheadMiles = null, notes = null, dispatch = null, startedAt = null,
                deliveredAt = null, unscheduledStops = 0, completion = null, cancellation = null, createdBy = "u",
                createdAt = "2026-12-23T00:00:00Z", updatedAt = "2026-12-23T00:00:00Z",
                stops = listOf(
                    stop("1", 1, "pickup", "Ridgeway Packaging", "Louisville", "KY", "2026-12-23T08:00:00-06:00", left = "2026-12-23T08:10:00-06:00"),
                    stop("2", 2, "delivery", "Halden Paper", "Memphis", "TN", "2026-12-23T15:30:00-06:00", "2026-12-23T14:40:00-06:00", if (arrived) "2026-12-23T14:38:00-06:00" else null, notes = "Check in at the north gate. Dock 14."),
                    stop("3", 3, "pickup", "Tolliver Foods", "West Memphis", "AR", "2026-12-23T17:00:00-06:00", "2026-12-23T17:05:00-06:00"),
                    stop("4", 4, "delivery", "Cumberland Grocers", "Nashville", "TN", "2026-12-24T08:00:00-06:00"),
                ),
            ),
        ),
        miles = Miles("2", 161.6, now),
    )

    private fun show(day: Boolean = false, content: @Composable () -> Unit) = compose.setContent { CabTheme(day, content) }
    private fun picture(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")
    private fun press(label: String) = compose.onNodeWithText(label).performClick()

    @Test
    fun `driving has nothing to press`() {
        show { DrivingScreen(state(), now) }
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("2:40 PM").assertExists()
        compose.onNodeWithText("50 min").assertExists()
        picture("driving")
    }

    @Test
    @Config(qualifiers = SPLIT)
    fun `driving beside a GPS app`() {
        show { DrivingScreen(state(), now) }
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        picture("driving-split")
    }

    private fun lost(name: String) {
        show { DrivingScreen(state(), now) { did += "parked" } }
        press("Parked")
        assertEquals("parked", did.single())
        picture(name)
    }

    @Test
    fun `driving with the GPS lost`() = lost("driving-lost")

    @Test
    @Config(qualifiers = SPLIT)
    fun `driving with the GPS lost beside a GPS app`() = lost("driving-lost-split")

    @Test
    fun `arriving and leaving`() {
        show(day = true) { StoppedScreen(state(arrived = true), now, doing) { Notice("Arrived 2:41 PM", "Undo", {}) } }
        press("Depart")
        assertEquals("2", (did.single() as Action.Depart).stopId)
        picture("trip-arrived-day")
    }

    @Test
    @Config(qualifiers = SMALL)
    fun `the trip on a small tablet`() {
        show { StoppedScreen(state(), now, doing) }
        press("Navigate")
        press("Arrive")
        assertEquals("2", (did[1] as Action.Arrive).stopId)
        picture("trip-small")
    }

    @Test
    @Config(qualifiers = SPLIT)
    fun `the trip beside a GPS app`() {
        show { StoppedScreen(state(), now, doing) { Notice("Departed 2:41 PM", "Undo", {}) } }
        picture("trip-split")
    }

    @Test
    fun `a delayed check call needs a reason and can move the ETA`() {
        show { StoppedScreen(state(arrived = true), now, doing) }
        press("Check call")
        press("Delayed")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        press("Shipper or receiver")
        press("+15 min")
        compose.onNodeWithText("5:20 PM").assertExists()
        compose.onNodeWithText("20 min late").assertExists()
        picture("call")
        press("Send")
        assertEquals(listOf(CallStatus.DELAYED, "shipper_receiver", Instant.parse("2026-12-23T23:20:00Z")), did.single())
    }

    @Test
    @Config(qualifiers = SPLIT)
    fun `a check call beside a GPS app`() {
        show { StoppedScreen(state(), now, doing) }
        press("Check call")
        press("Delayed")
        picture("call-split")
        press("Facility")
        press("Send")
        assertEquals(listOf(CallStatus.DELAYED, "shipper_receiver", null), did.single())
    }

    // Everything long at once: the button to press must keep its size.
    private fun full(arrived: Boolean) = state(arrived).let { s ->
        s.copy(trips = s.trips.map { t ->
            t.copy(stops = t.stops!!.map {
                if (it.id != "2") it else it.copy(
                    name = "Halden Paper and Packaging Distribution Center 14", appointmentEnd = "2026-12-24T01:00:00-06:00",
                    notes = "Check in at the north gate with the pickup number. Dock 14, back in from the east side. No overnight parking. ".repeat(3) + "Call when empty.",
                )
            })
        })
    }

    private fun tall(label: String) = assertTrue(compose.onNodeWithText(label).fetchSemanticsNode().size.height.toString(), compose.onNodeWithText(label).fetchSemanticsNode().size.height >= 50)

    private fun crowded(name: String) {
        show { StoppedScreen(full(true), now, doing) { Notice("Arrival at West Memphis, AR not taken: stops must be done in order", "OK", {}) } }
        tall("Depart")
        picture("$name-crowded")
        repeat(6) { compose.onAllNodesWithText("More").fetchSemanticsNodes().firstOrNull()?.let { press("More") } }
        compose.onNodeWithText("Back up").assertExists()
        press("Check call")
        press("Delayed")
        tall("Send")
        picture("$name-crowded-call")
    }

    @Test
    fun `everything long at once`() = crowded("wide")

    @Test
    @Config(qualifiers = "w420dp-h640dp-mdpi")
    fun `everything long at once beside a GPS app`() = crowded("split")

    @Test
    fun `two quick taps press once`() {
        show { StoppedScreen(state(), now, doing) }
        press("Arrive")
        press("Arrive")
        assertEquals(1, did.size)
    }

    @Test
    @Config(qualifiers = SHORT)
    fun `a short pane still fits`() {
        show { StoppedScreen(state(), now, doing) }
        press("Arrive")
        assertEquals(1, did.size)
        picture("trip-short")
    }

    @Test
    fun `what the company switched off is not there`() {
        show { StoppedScreen(state(choices = TabletChoices(checkCalls = false)), now, doing) }
        compose.onAllNodesWithText("Check call").assertCountEquals(0)
        picture("trip-only")
    }

    @Test
    fun `pairing by hand`() {
        show { PairScreen(false, "Wrong or expired code", null) { did += it } }
        compose.onNodeWithText("Pair").assertIsNotEnabled()
        picture("pair-typed")
    }

    @Test
    fun `asking for location`() {
        show { SetupScreen(Need.LOCATION, { did += "allow" }, {}) }
        compose.onAllNodesWithText("Later").assertCountEquals(0)
        press("Allow")
        assertEquals("allow", did.single())
        picture("setup")
    }
}
