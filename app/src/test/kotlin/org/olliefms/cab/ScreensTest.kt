package org.olliefms.cab

import org.olliefms.cab.core.aboard
import org.olliefms.cab.core.summary
import org.olliefms.cab.core.idle
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import org.olliefms.cab.ui.LocalNarrow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.CallStatus
import org.olliefms.cab.core.HoursLeft
import org.olliefms.cab.core.Estimate
import org.olliefms.cab.core.Miles
import org.olliefms.cab.core.PaperPage
import org.olliefms.cab.core.TabletChoices
import org.olliefms.cab.core.TabletSelf
import org.olliefms.cab.core.Trailer
import org.olliefms.cab.core.TripNow
import org.olliefms.cab.ui.AboutScreen
import org.olliefms.cab.ui.Bar
import org.olliefms.cab.ui.CabTheme
import org.olliefms.cab.ui.Day
import androidx.compose.ui.graphics.Color
import org.olliefms.cab.ui.palette
import org.olliefms.cab.ui.Night
import org.olliefms.cab.ui.Doing
import org.olliefms.cab.ui.DrivingScreen
import org.olliefms.cab.ui.Need
import org.olliefms.cab.ui.Notice
import org.olliefms.cab.ui.PairScreen
import org.olliefms.cab.ui.SetupScreen
import org.olliefms.cab.ui.StoppedScreen
import org.olliefms.sdk.models.AvailableTrailer
import org.olliefms.sdk.models.FacilityTip
import org.olliefms.sdk.models.FacilityTipPlace
import org.olliefms.sdk.models.PermitBook
import org.olliefms.sdk.models.PermitBookItemsItem
import org.olliefms.sdk.models.PermitBookItemsItemDocumentsItem
import org.olliefms.sdk.models.PermitBookItemsItemHolder
import org.olliefms.sdk.models.PermitBookLease
import org.olliefms.sdk.models.PermitBookLeaseCarrier
import org.olliefms.sdk.models.PermitBookLeaseDocumentsItem
import org.olliefms.sdk.models.PermitBookMissingItem
import org.olliefms.sdk.models.PermitBookMissingItemHolder
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripChange
import org.olliefms.sdk.models.TripChangeValue
import org.olliefms.sdk.models.TripToConfirm
import org.olliefms.sdk.models.TripToConfirmDriver
import org.olliefms.sdk.models.TripStop
import org.olliefms.sdk.models.TripStopFacility
import org.olliefms.sdk.models.TripStopFacilityAddress
import org.olliefms.sdk.models.TripStopFacilityContactsItem
import org.olliefms.sdk.models.TripTipsItemsItem
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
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
    private var offline = false
    private val kept = mutableMapOf<String, File>()
    private val doing = object : Doing {
        override fun act(action: Action, said: String) { did += action }
        override fun checkCall(now: TripNow, status: CallStatus, reason: String?, eta: Instant?) { did.add(listOf(status, reason, eta)) }
        override fun navigate(stop: TripStop) { did += stop.id }
        override fun paper(page: PaperPage) = kept[page.documentId]
        override fun map(geo: String) { did += geo }
        override fun now(): Instant = this@ScreensTest.now
        override suspend fun findTrailers(unit: String) = if (offline) null else listOf(
            AvailableTrailer("a1", "5340", "dry_van", "company", null, null, null, null, "f3"),
            AvailableTrailer("a2", "5298", "reefer", "carrier", "Landstar", null, null, null, "f2"),
        ).filter { it.unitNumber.startsWith(unit) }
    }

    private fun stop(id: String, position: Long, type: String, name: String, city: String, state: String, due: String, eta: String? = null, arrived: String? = null, left: String? = null, notes: String? = null) = TripStop(
        id = id, position = position, type = type, name = name, label = null, facility = TripStopFacility(
            "f$id", name, city, state, TripStopFacilityAddress("4100 Paper Mill Rd", null, city, state, "38118", "US"), null, null,
            driverInstructions = if (id == "2") "Scale out before leaving." else null,
            contacts = if (id == "2") listOf(TripStopFacilityContactsItem("Maria", "Dock", "901-555-0100")) else emptyList(),
        ),
        timezone = "America/Chicago", appointmentKind = "appointment", serviceType = if (id == "2") "live_unload" else null, reference = if (id == "2") "88123" else null, appointmentStart = due, appointmentEnd = null, unscheduled = false, load = null, loadStop = null,
        notes = notes, eta = eta, actualArrival = arrived, actualDeparture = left, skipped = false, lateMinutes = null, dwellMinutes = null,
        arrivalSource = null, departureSource = null, geofencePaused = false, runningLateMinutes = null, arrivalGrace = null, etaOpensAt = null,
        facilityHours = null, appointmentRequired = null, facilityIssues = emptyList(),
    )

    private fun state(arrived: Boolean = false, choices: TabletChoices = TabletChoices()) = CabState(
        TabletSelf(TabletSelf.Truck("t", "1208"), listOf(TabletSelf.Seated("d", "Dale Harris")), choices),
        listOf(
            Trip(
                id = "trip", tripNumber = "4471", status = "in_transit", truck = null, drivers = emptyList(), trailers = emptyList(),
                previousTripId = null, loadedMiles = null, deadheadMiles = null, loadedMilesSource = null, deadheadMilesSource = null, notes = null, dispatch = null, startedAt = null,
                deliveredAt = null, unscheduledStops = 0, planVersion = null, trailersFollowTruck = true, completion = null, cancellation = null, createdBy = "u",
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

    private fun tip(topic: String, answer: String?, text: String?, status: String) = FacilityTip(
        id = topic, facilityId = "f2", topic = topic, answer = answer, text = text, place = FacilityTipPlace(35.1, -90.0).takeIf { topic == "hazard" }, photoIds = emptyList(), source = "driver",
        mine = false, canChange = false, myVote = null, status = status, doubts = emptyList(), confirmations = 1, reports = 0,
        lastConfirmedAt = "2026-12-20T12:00:00Z", checkedAt = null, createdAt = "2026-12-20T12:00:00Z",
    )

    private val hooked = listOf(Trailer.numbered("5312").copy(type = "dry_van"))
    private val crew = listOf(HoursLeft("d", "Dale Harris", 247, 390, 2_130, "driving", "2026-12-23T18:05:00Z", null, now.toString()), HoursLeft("e", "Ana Ruiz"))

    private fun show(day: Boolean = false, content: @Composable () -> Unit) = compose.setContent { CabTheme(day, content = content) }
    private fun picture(name: String) = compose.onRoot().captureRoboImage("build/screens/$name.png")
    private fun press(label: String) = compose.onNodeWithText(label).performClick()

    // A see-through mark of one colour, as many logos are.
    private fun logo(name: String, color: Int) = File.createTempFile(name, ".png").apply {
        deleteOnExit()
        val picture = Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888)
        for (x in 0 until 300) for (y in 0 until 100) if ((x / 50 + y / 50) % 2 == 0) picture.setPixel(x, y, color)
        outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun company(name: String, day: Boolean, color: String, mark: Int) {
        val s = state().let { it.copy(self = it.self.copy(brand = TabletSelf.Brand("Ridgeway Freight", color)), logo = logo(name, mark)) }
        compose.setContent {
            CabTheme(day, TabletSelf.Brand("Ridgeway Freight", color)) {
                Column {
                    Bar(s, Truck(located = true, on = true), now)
                    StoppedScreen(s, now, doing)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Ridgeway Freight").fetchSemanticsNodes().isNotEmpty() }
        picture(name)
    }

    @Test
    fun `a company's own look at night`() = company("company-night", false, "#7a1020", 0xFF7A1020.toInt())

    @Test
    fun `a company's own look by day`() = company("company-day", true, "#f2b705", 0xFFF2F2F2.toInt())

    private fun painted(company: String): TabletSelf.Brand {
        val sample = Json.parseToJsonElement(javaClass.getResource("/company-colors.json")!!.readText()).jsonObject.getValue(company).jsonObject
        return TabletSelf.Brand("Ridgeway Freight", null, null, Json.decodeFromJsonElement(TabletSelf.Palette.serializer(), sample.getValue("palette")))
    }

    // What a page of its own shows, below the top line.
    private fun painted(name: String, company: String, day: Boolean, driving: Boolean = false, mark: Int = -1, on: Boolean = true) {
        val brand = painted(company)
        val s = state().let { it.copy(self = it.self.copy(brand = brand), logo = logo(name, mark)) }
        compose.setContent {
            CabTheme(day, brand) {
                Column {
                    Bar(s, Truck(located = on, on = on, driving = driving), now)
                    if (driving) DrivingScreen(s, now) else StoppedScreen(s, now, doing)
                }
            }
        }
        // Beside another app the top line has no logo.
        if ("split" !in name) compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Ridgeway Freight").fetchSemanticsNodes().isNotEmpty() }
        picture("painted-$name")
    }

    @Test
    fun `a company's palette goes where it belongs, and nothing changes without one`() {
        assertEquals(listOf(Day, Night), listOf(true, false).map { palette(it, null) })
        assertEquals(listOf(Day, Night), listOf(true, false).map { palette(it, TabletSelf.Brand("Ridgeway Freight")) })
        val red = palette(true, painted("red"))
        assertEquals(
            listOf(0xFFFCF9F9, 0xFFD3202F, 0xFFFFFFFF, 0xFF1D2F66, 0xFFFFFFFF, 0xFF1D2F66).map(::Color),
            listOf(red.back, red.go, red.navOn, red.nav, red.onNav, red.onNavOn),
        )
        assertEquals(listOf(Day.good, Day.warn, red.onNav, Night.warn), listOf(red.good, red.warn, red.navFine, red.navWarn))
        // "Location on" is green only as the app's own.
        assertEquals(listOf(Day.good, Night.good), listOf(Day.navFine, Night.navFine))
        // One that cannot be used leaves the main colour, as from a server without palettes.
        val main = TabletSelf.Brand("Ridgeway Freight", "#1f3f8f")
        assertEquals(palette(true, main), palette(true, main.copy(palette = TabletSelf.Palette())))
        assertEquals(listOf(Day.back, Color(0xFF1F3F8F), Day.ink), palette(true, main).let { listOf(it.back, it.mark, it.navFine) })
    }

    @Test
    fun `red and navy by day`() = painted("red-day", "red", true)

    @Test
    fun `red and navy at night`() = painted("red-night", "red", false)

    @Test
    fun `red and navy without location`() = painted("red-off-day", "red", true, on = false)

    @Test
    fun `yellow by day`() = painted("yellow-day", "yellow", true)

    @Test
    fun `yellow at night`() = painted("yellow-night", "yellow", false)

    @Test
    fun `blue by day`() = painted("blue-day", "blue", true)

    @Test
    fun `blue at night`() = painted("blue-night", "blue", false)

    @Test
    fun `red and navy while driving by day`() = painted("red-driving-day", "red", true, driving = true)

    @Test
    fun `red and navy while driving at night`() = painted("red-driving-night", "red", false, driving = true)

    @Test
    @Config(qualifiers = SPLIT)
    fun `red and navy beside another app`() = painted("red-split-day", "red", true)

    @Test
    @Config(qualifiers = SPLIT)
    fun `red and navy beside another app at night`() = painted("red-split-night", "red", false)

    @Test
    fun `driving has nothing to press`() {
        show { DrivingScreen(state(), now) }
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("2:40 PM").assertExists()
        compose.onNodeWithText("50 min early").assertExists()
        compose.onNodeWithText("162 mi left").assertExists()
        picture("driving")
    }

    private fun late(name: String) {
        val at = Instant.parse("2026-12-23T21:50:00Z")
        show { DrivingScreen(state().copy(estimate = Estimate("2", at)), now) }
        compose.onNodeWithText("3:50 PM").assertExists()
        compose.onNodeWithText("3:30 PM").assertExists()
        compose.onNodeWithText("20 min late").assertExists()
        picture(name)
    }

    @Test
    fun `a check call tells the office the ETA it shows`() {
        val at = Instant.parse("2026-12-23T21:50:20Z")
        show { StoppedScreen(state().copy(estimate = Estimate("2", at)), now, doing) }
        press("Check call")
        press("Send")
        assertEquals(listOf(CallStatus.ON_SCHEDULE, null, Instant.parse("2026-12-23T21:51:00Z")), did.single())
    }

    private fun crowded(name: String) {
        val s = state()
        val trip = s.trips.single()
        val stops = trip.stops!!.map {
            it.copy(
                name = "Halden Paper and Packaging Distribution Center", appointmentStart = "2026-12-24T10:00:00-06:00", appointmentEnd = "2026-12-24T14:00:00-06:00",
                facility = it.facility.copy(address = it.facility.address.copy(line1 = "12400 Northeast Martin Luther King Junior Boulevard", line2 = "Building 14")),
            )
        }
        show { DrivingScreen(s.copy(trips = listOf(trip.copy(stops = stops))), now) }
        picture(name)
    }

    @Test
    fun `driving to a long name and address`() = crowded("driving-crowded")

    @Test
    @Config(qualifiers = SPLIT)
    fun `driving to a long name and address beside a GPS app`() = crowded("driving-crowded-split")

    @Test
    fun `running late by where the truck is, whatever was said before`() = late("driving-late")

    @Test
    @Config(qualifiers = SPLIT)
    fun `running late beside a GPS app`() = late("driving-late-split")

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
        compose.onNodeWithText("Current stop").assertExists()
        press("Tolliver Foods")
        compose.onNodeWithText("Next stop").assertExists()
        press("Current stop")
        SystemClock.sleep(1_000)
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
        show {
            Column {
                Bar(crew("Dale Harris", "Ana Ruiz", trailers = listOf("59101")), Truck(located = true, on = true), now)
                StoppedScreen(state(), now, doing) { Notice("Departed 2:41 PM", "Undo", {}) }
            }
        }
        picture("trip-split")
    }

    @Test
    fun `any stop can be looked at, and only the current one acted on`() {
        val shown = mutableStateOf(state())
        show { StoppedScreen(shown.value, now, doing) }
        press("Tolliver Foods")
        compose.onAllNodesWithText("Arrive").assertCountEquals(0)
        press("Navigate")
        assertEquals("3", did.single())
        compose.onNodeWithText("Future stop").assertExists()
        picture("trip-other")
        press("Cumberland Grocers")
        compose.onAllNodesWithText("Cumberland Grocers").assertCountEquals(1)
        SystemClock.sleep(500)
        press("Cumberland Grocers")
        compose.onAllNodesWithText("Cumberland Grocers").assertCountEquals(2)
        press("Next stop")
        press("Arrive")
        assertEquals("the second of two quick taps", 1, did.size)
        SystemClock.sleep(500)
        press("Ridgeway Packaging")
        compose.onNodeWithText("Left").assertExists()
        compose.onNodeWithText("Past stop").assertExists()
        picture("trip-left")
        // The truck goes on to the next stop, and so does the screen.
        shown.value = state().let { s -> s.copy(trips = s.trips.map { t -> t.copy(stops = t.stops!!.map { if (it.id == "2") it.copy(actualDeparture = "2026-12-23T14:40:00-06:00") else it }) }) }
        compose.waitForIdle()
        compose.onNodeWithText("Arrive").assertExists()
        compose.onAllNodesWithText("Tolliver Foods").assertCountEquals(2)
    }

    @Test
    fun `the current stop shows again once the app was out of sight`() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        show { CompositionLocalProvider(LocalLifecycleOwner provides owner) { StoppedScreen(state(), now, doing) } }
        press("Tolliver Foods")
        compose.onNodeWithText("Future stop").assertExists()
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        compose.onNodeWithText("Arrive").assertExists()
    }

    private fun crew(vararg names: String, trailers: List<String> = emptyList(), choices: TabletChoices = TabletChoices()) = state(choices = choices).let { s ->
        s.copy(self = s.self.copy(roster = names.map { TabletSelf.Seated(it, it) }), trailers = trailers.map(Trailer::numbered))
    }

    private fun bars(name: String) {
        val long = arrayOf("Christopher Vandenberg", "Maria-Fernanda Castellanos")
        val all = listOf(
            crew(), crew("Dale Harris", trailers = listOf("5312")), crew("Dale Harris", "Ana Ruiz", trailers = listOf("59101")),
            crew(*long, trailers = listOf("5312", "5298")), crew(*long, trailers = listOf("5312", "5298")).copy(online = false, waiting = 12),
        )
        show { Column { all.forEach { Bar(it, Truck(located = true, on = true), now) } } }
        picture(name)
    }

    @Test
    fun `the line at the top`() = bars("bar")

    @Test
    @Config(qualifiers = SPLIT)
    fun `the line at the top beside a GPS app`() = bars("bar-split")

    @Test
    @Config(qualifiers = SPLIT)
    fun `location that is off is told beside a GPS app, driving or not`() {
        val truck = mutableStateOf(Truck(on = false, located = true))
        show { Bar(crew("Dale Harris"), truck.value, now) }
        compose.onNodeWithText("Location off").assertExists()
        truck.value = Truck(on = false, driving = true)
        compose.onNodeWithText("Location off").assertExists()
        truck.value = Truck(on = true, located = true)
        compose.onAllNodesWithText("Location off").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = SPLIT)
    fun `a closed company is told beside a GPS app, with what waits`() {
        show { Bar(crew("Dale Harris").copy(shut = "Company closed", waiting = 2), Truck(on = true, located = true), now) }
        compose.onNodeWithText("Company closed, 2 to send").assertExists()
    }

    @Test
    fun `the line at the top names what is there`() {
        assertEquals("Truck 1208", crew().aboard())
        assertEquals("", crew().let { it.copy(self = it.self.copy(truck = null)) }.aboard())
        assertEquals("Truck 1208 / Trailer 59101 / Dale Harris / Ana Ruiz", crew("Dale Harris", "Ana Ruiz", trailers = listOf("59101")).aboard())
        assertEquals("Truck 1208 / Trailers 1 + 2 / D. de la Cruz / Ana", crew("Dale de la Cruz", "Ana", trailers = listOf("1", "2")).aboard(short = true))
        assertEquals("Truck 1208 / Dale Harris", crew("Dale Harris", trailers = listOf("1"), choices = TabletChoices(trailers = false)).aboard())
    }

    private fun done(name: String) {
        val done = state().let { s -> s.copy(trips = s.trips.map { t -> t.copy(status = "dispatched", stops = t.stops!!.map { it.copy(actualDeparture = it.appointmentStart) }) }) }
        val driving = mutableStateOf(false)
        val shown = mutableStateOf(done)
        show { if (driving.value) DrivingScreen(shown.value, now) else StoppedScreen(shown.value, now, doing) }
        compose.onNodeWithText("Trip 4471 done").assertExists()
        picture(name)
        driving.value = true
        compose.onNodeWithText("Trip 4471 done").assertExists()
        assertEquals("Truck 1208" to "Trip 4471 done", summary(done, now))
        assertEquals("No trip", done.copy(trips = emptyList()).idle())
        shown.value = done.copy(trips = done.trips.map { t -> t.copy(stops = t.stops!!.map { if (it.id == "4") it.copy(type = "waypoint") else it }) })
        driving.value = false
        compose.onNodeWithText("Trip 4471 is waiting for its next stop").assertExists()
        picture("$name-waiting")
    }

    @Test
    fun `a trip with every stop left is done`() = done("trip-done")

    @Test
    @Config(qualifiers = SPLIT)
    fun `a trip with every stop left is done beside a GPS app`() = done("trip-done-split")

    @Test
    @Config(qualifiers = SPLIT)
    fun `the other stops beside a GPS app`() {
        show { StoppedScreen(state(), now, doing) }
        press("Later")
        compose.onNodeWithText("Tolliver Foods").assertExists()
        compose.onNodeWithText("Stop 3 of 4").assertExists()
        picture("trip-other-split")
        press("Later")
        compose.onAllNodesWithText("Later").assertCountEquals(0)
        press("Next stop")
        compose.onNodeWithText("Stop 2 of 4").assertExists()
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

    private fun tips(name: String) {
        val told = listOf(TripTipsItemsItem("f2", "Halden Paper", listOf("2"), listOf(tip("hazard", null, "Low wire over the east gate", "disputed"), tip("backing", "tight", "Use the far gate", "current"))))
        show { StoppedScreen(state().copy(tips = told), now, doing) }
        compose.onNodeWithText("Hazard: Low wire over the east gate").assertExists()
        compose.onNodeWithText("Disputed, confirmed 3 days ago").assertExists()
        picture(name)
    }

    @Test
    fun `hazards and tips at the stop`() = tips("tips")

    @Test
    @Config(qualifiers = SPLIT)
    fun `hazards and tips beside a GPS app`() = tips("tips-split")

    private fun trailers(name: String) {
        val s = mutableStateOf(state(arrived = true).copy(trailers = hooked))
        show { StoppedScreen(s.value, now, doing) }
        press("Trailer")
        picture("$name-hooked")
        press("Drop")
        assertEquals(Action.Drop(hooked.single(), "f2"), did.single())
        s.value = s.value.copy(trailers = emptyList())
        compose.waitUntil { compose.onAllNodesWithText("5298").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reefer, Landstar, here").assertExists()
        picture("$name-free")
        compose.onAllNodesWithText("Hook")[0].performClick()
        assertEquals("5298", (did.last() as Action.Hook).trailer.unit)
        compose.onNodeWithContentDescription("Trailer number").performTextInput("77")
        compose.waitUntil { compose.onAllNodesWithText("Hook 77").fetchSemanticsNodes().isNotEmpty() }
        picture("$name-number")
        press("Add as a new trailer")
        picture("$name-new")
        compose.onNodeWithText("Hook 77").assertIsNotEnabled()
    }

    @Test
    fun `dropping and hooking a trailer`() = trailers("trailer")

    @Test
    @Config(qualifiers = SPLIT)
    fun `dropping and hooking beside a GPS app`() = trailers("trailer-split")

    @Test
    fun `another owner's trailer of the same number can be added`() {
        show { StoppedScreen(state(), now, doing) }
        press("Trailer")
        compose.onNodeWithContentDescription("Trailer number").performTextInput("5340")
        compose.waitUntil { compose.onAllNodesWithText("Add as a new trailer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Hook 5340").assertDoesNotExist()
    }

    @Test
    fun `a trailer can be hooked by number without signal`() {
        offline = true
        show { StoppedScreen(state(), now, doing) }
        press("Trailer")
        compose.onNodeWithContentDescription("Trailer number").performTextInput("88")
        compose.waitUntil { compose.onAllNodesWithText("Hook 88").fetchSemanticsNodes().isNotEmpty() }
        press("Hook 88")
        assertEquals("88", (did.single() as Action.Hook).trailer.unit)
    }

    private val carrier = PermitBookLeaseCarrier("c", "Halden", "Halden Lines LLC", "654321", "123456", null, null, null, null)

    private fun paper(id: String, label: String, number: String?, states: List<String>, holder: String, expires: String?, vararg documents: String) = PermitBookItemsItem(
        id = id, kind = "permit", type = "other", label = label, number = number, issuer = null, jurisdictions = states,
        holder = PermitBookItemsItemHolder("truck", "tr", holder), tripId = null, validFrom = null, expiresOn = expires, status = "active",
        documents = documents.map { PermitBookItemsItemDocumentsItem(it, "permit", 1) },
    )

    private fun permits(name: String) {
        val picture = File.createTempFile("scan", null)
        Bitmap.createBitmap(850, 1100, Bitmap.Config.ARGB_8888).run {
            eraseColor(android.graphics.Color.WHITE)
            Canvas(this).drawText("CAB CARD", 200f, 200f, Paint().apply { textSize = 90f })
            picture.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        kept["scan"] = picture
        kept["odd"] = File.createTempFile("odd", null).apply { writeText("not a picture") }
        val book = PermitBook(
            PermitBookLease("l", "LS-77", "2026-01-01", null, carrier, listOf(PermitBookLeaseDocumentsItem("scan", "lease_statement", 1))),
            null, emptyList(), emptyList(),
            listOf(
                paper("a", "Cab card", "IRP 5520", listOf("TN"), "Truck 1208", "2027-06-30", "scan", "odd", "lost"),
                paper("b", "Oversize permit", "88213", listOf("TX", "OK"), "Truck 1208", "2026-12-29"),
            ),
            listOf(PermitBookMissingItem("filing", "ifta", "IFTA licence", PermitBookMissingItemHolder("company", null, "Halden Trucking"))),
        )
        show { StoppedScreen(state().copy(book = book, papersMissing = 1), now, doing) }
        press("Permits")
        compose.onNodeWithText("Not on file: IFTA licence, Halden Trucking").assertExists()
        compose.onNodeWithText("Expires Dec 29, 2026").assertExists()
        picture(name)
        compose.onNodeWithText("No. LS-77, Halden Lines LLC, USDOT 123456, MC 654321").assertExists()
        press("Lease")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        press("Back")
        press("Cab card")
        compose.onNodeWithText("Loading 1 page").assertExists()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        picture("$name-open")
        press("Larger")
        press("Smaller")
        press("Back")
        compose.onNodeWithText("Oversize permit").performScrollTo().performClick()
        compose.onNodeWithText("No copy on file", substring = true).assertExists()
    }

    @Test
    fun `an open paper stays open when the tablet turns, and follows what the office changes`() {
        val narrow = mutableStateOf(false)
        val item = paper("a", "Cab card", null, emptyList(), "Truck 1208", null, "lost")
        val s = mutableStateOf(state().copy(book = PermitBook(null, null, emptyList(), emptyList(), listOf(item), emptyList())))
        show { CompositionLocalProvider(LocalNarrow provides narrow.value) { StoppedScreen(s.value, now, doing) } }
        press("Permits")
        press("Cab card")
        compose.onNodeWithText("Can't load 1 page").assertExists()
        narrow.value = true
        compose.onNodeWithText("Can't load 1 page").assertExists()
        s.value = s.value.copy(book = s.value.book!!.copy(items = listOf(item.copy(documents = emptyList()))))
        compose.onNodeWithText("No copy on file", substring = true).assertExists()
        s.value = s.value.copy(book = s.value.book!!.copy(items = emptyList()))
        compose.onNodeWithText("No permits").assertExists()
    }

    @Test
    fun `the permit book`() = permits("permits")

    @Test
    @Config(qualifiers = SPLIT)
    fun `the permit book beside a GPS app`() = permits("permits-split")

    private fun hours(name: String) {
        show { StoppedScreen(state().copy(hours = crew), now, doing) }
        press("Hours")
        compose.onNodeWithText("4:07").assertExists()
        compose.onAllNodesWithText("+5 min")[0].performClick()
        compose.onNodeWithText("4:10").assertExists()
        picture(name)
        press("Save")
        val sent = (did.single() as Action.Hours).hours
        assertEquals(listOf("d", "driving", 250L, 390L, 2_130L), listOf(sent.driverId, sent.status, sent.driveMinutes, sent.windowMinutes, sent.cycleMinutes))
        press("Ana Ruiz")
        compose.onNodeWithText("11:00").assertDoesNotExist()
        compose.onNodeWithText("Planning only, not entered").assertExists()
        picture("$name-unknown")
        repeat(3) { compose.onAllNodesWithText("Set")[0].performScrollTo().performClick() }
        // Still no duty status.
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Off duty").performScrollTo().performClick()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        press("Save")
        assertEquals(listOf("e", "off_duty", 660L, 840L), (did.last() as Action.Hours).hours.run { listOf(driverId, status, driveMinutes, windowMinutes) })
    }

    @Test
    fun `hours count down while the page is open, and old ones must be set again`() {
        val s = mutableStateOf(state().copy(hours = crew.take(1)))
        show { StoppedScreen(s.value, now, doing) }
        press("Hours")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        s.value = s.value.copy(hours = listOf(crew[0].copy(drive = 60)))
        compose.onNodeWithText("1:00").assertExists()
        s.value = s.value.copy(hours = listOf(crew[0].copy(readAt = now.minusSeconds(3_600).toString())))
        press("Off duty")
        compose.onAllNodesWithText("Set").fetchSemanticsNodes().size.let { assertEquals(3, it) }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        picture("hours-old")
    }

    @Test
    fun `hours out of date need a duty status, and what was set an hour ago is not kept`() {
        val at = mutableStateOf(now)
        show { StoppedScreen(state().copy(hours = listOf(crew[0].copy(drive = null, shift = null, cycle = null))), at.value, doing) }
        press("Hours")
        compose.onNodeWithText("Planning only, out of date").assertExists()
        repeat(3) { compose.onAllNodesWithText("Set")[0].performClick() }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        press("Off duty")
        compose.onNodeWithText("Save").assertIsEnabled()
        at.value = now.plusSeconds(3_600)
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    private fun estimated(name: String) {
        show { StoppedScreen(state().copy(hours = listOf(crew[0].copy(status = null, estimated = true))), now, doing) }
        press("Hours")
        compose.onNodeWithText("Planning only, estimated from the truck's location").assertExists()
        compose.onAllNodesWithText("+5 min")[0].performClick()
        // Nobody said what the driver is doing now.
        compose.onNodeWithText("Save").assertIsNotEnabled()
        picture(name)
        press("On duty")
        compose.onNodeWithText("Save").assertIsEnabled()
    }

    @Test
    fun `hours carried on from the truck are called an estimate`() = estimated("hours-estimated")

    @Test
    @Config(qualifiers = SPLIT)
    fun `hours carried on from the truck beside a GPS app`() = estimated("hours-estimated-split")

    @Test
    fun `entering hours`() = hours("hours")

    @Test
    @Config(qualifiers = SPLIT)
    fun `entering hours beside a GPS app`() = hours("hours-split")

    @Test
    @Config(qualifiers = SPLIT)
    fun `a check call beside a GPS app`() {
        show { StoppedScreen(state(), now, doing) }
        press("Call")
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

    private fun crowded(name: String, call: String) {
        show { Column { Bar(crew("Dale Harris", "Ana Ruiz", trailers = listOf("59101")).copy(online = false, waiting = 3), Truck(located = true, on = true), now); StoppedScreen(full(true), now, doing) { Notice("Arrival at West Memphis, AR not taken: stops must be done in order", "OK", {}) } } }
        tall("Depart")
        picture("$name-crowded")
        repeat(6) { compose.onAllNodesWithText("More").fetchSemanticsNodes().firstOrNull()?.let { press("More") } }
        compose.onNodeWithText("Back up").assertExists()
        press(call)
        press("Delayed")
        tall("Send")
        picture("$name-crowded-call")
    }

    @Test
    fun `everything long at once`() = crowded("wide", "Check call")

    @Test
    @Config(qualifiers = "w420dp-h640dp-mdpi")
    fun `everything long at once beside a GPS app`() = crowded("split", "Call")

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
        show { PairScreen(false, "Wrong or expired code", null, null) { did += it } }
        compose.onNodeWithText("Pair").assertIsNotEnabled()
        picture("pair-typed")
    }

    @Test
    fun `about, with the licenses it comes with`() {
        show { AboutScreen({ did += it }, { did += "close" }) }
        picture("about")
        press("Privacy")
        press("License")
        compose.onNodeWithText("GNU AFFERO GENERAL PUBLIC LICENSE", substring = true).assertExists()
        press("Close")
        press("Other licenses")
        compose.onNodeWithText("OkHttp and Okio", substring = true).assertExists()
        press("Close")
        press("Close")
        assertEquals(listOf("https://olliefms.org/privacy/cab", "close"), did)
    }

    @Test
    @Config(qualifiers = SPLIT)
    fun `about beside a GPS app`() {
        show { AboutScreen({ did += it }, {}) }
        picture("about-split")
    }

    private fun news(team: Boolean = false): CabState {
        fun text(text: String?) = TripChangeValue(text, null, null, null, null)
        fun time(start: String) = TripChangeValue(null, start, null, "America/Chicago", "appointment")
        val changes = listOf(
            TripChange("appointment", "2", "Halden Paper", "delivery", time("2026-12-23T15:30:00-06:00"), time("2026-12-24T08:00:00-06:00")),
            TripChange("reference", "2", "Halden Paper", "delivery", text("88123"), text("88199")),
            TripChange("stop_added", "5", "Bluff City Fuel", "fuel", null, TripChangeValue("West Memphis, AR", null, null, "America/Chicago", null)),
            TripChange("trip_notes", null, null, null, null, text("Use the north gate. The south gate is closed until Friday for paving, and trucks are turned around there.")),
        )
        return state().copy(unconfirmed = listOf("Dale Harris", "Ana Ruiz").take(if (team) 2 else 1).map { TripToConfirm("t", "4471", TripToConfirmDriver(if (it == "Dale Harris") "d" else it, it), 3, "changed", "2026-12-23T17:00:00Z", changes) })
    }

    private fun changed(name: String, team: Boolean, button: String) {
        show { StoppedScreen(news(team), now, doing) }
        picture("$name-bar")
        compose.onNodeWithText("Trip 4471 changed").assertExists()
        compose.onNodeWithText("See").performClick()
        // Too soon to have been read.
        compose.onNodeWithText(button).performClick()
        assertEquals(0, did.size)
        picture(name)
        SystemClock.sleep(1_000)
        compose.onNodeWithText(button).performClick()
        assertEquals(listOf<Any>(Action.Confirm("t", if (team) "Ana Ruiz" else "d", 3)), did.toList())
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("See").assertExists()
    }

    @Test
    fun `a changed trip is read and confirmed`() = changed("news", false, "Got it")

    @Test
    fun `each driver of a team confirms a changed trip`() = changed("news-team", true, "Got it, A. Ruiz")

    @Test
    @Config(qualifiers = SPLIT)
    fun `a changed trip is confirmed in a narrow pane`() = changed("news-split", false, "Got it")

    @Test
    @Config(qualifiers = SHORT)
    fun `a team confirms a changed trip in a small pane`() = changed("news-short", true, "Got it, A. Ruiz")

    // Twelve stops, with the fifth the next.
    private fun twelve() = state().let { s ->
        val trip = s.trips.single()
        val stops = (1..12).map { n ->
            trip.stops!![if (n < 5) 0 else 2].let { it.copy(id = "s$n", position = n.toLong(), name = "Stop number $n") }
        }
        s.copy(trips = listOf(trip.copy(stops = stops)), miles = null)
    }

    private fun long(name: String) {
        show { StoppedScreen(twelve(), now, doing) }
        // In the page and in the list.
        compose.onAllNodesWithText("Stop number 5").assertCountEquals(2)
        compose.onNodeWithText("3 more above").assertExists()
        compose.onNodeWithText("more below", substring = true).assertExists()
        picture("$name-start")
        compose.onNode(hasScrollToIndexAction()).performTouchInput { repeat(4) { swipeUp() } }
        compose.onNodeWithText("Stop number 12").performClick()
        compose.onNodeWithText("Future stop").assertExists()
        compose.onAllNodesWithText("more below", substring = true).assertCountEquals(0)
        picture("$name-end")
        SystemClock.sleep(1_000)
        // The way back brings the list along.
        press("Next stop")
        compose.onAllNodesWithText("Stop number 5").assertCountEquals(2)
        compose.onNodeWithText("3 more above").assertExists()
    }

    @Test
    fun `a trip of twelve stops scrolls`() = long("long-full")

    @Test
    @Config(qualifiers = SMALL)
    fun `a trip of twelve stops scrolls on a small tablet`() = long("long-small")

    // Days ahead, by a window, and far away: the longest these three get.
    private fun far(window: Boolean = true, eta: Boolean = true, miles: Boolean = true) = state().let { s ->
        val trip = s.trips.single()
        s.copy(
            trips = listOf(trip.copy(stops = trip.stops!!.map {
                if (it.id != "2") it else it.copy(
                    appointmentStart = "2026-12-24T09:00:00-06:00", appointmentEnd = if (window) "2026-12-24T11:00:00-06:00" else null, eta = if (eta) "2026-12-26T06:01:00-06:00" else null,
                )
            })),
            miles = if (miles) Miles("2", 1761.0, now) else null,
        )
    }

    private fun far(name: String) {
        val shown = mutableStateOf(far(window = false))
        show { StoppedScreen(shown.value, now, doing) }
        compose.onNodeWithText("1,761").assertExists()
        picture("far-$name")
        shown.value = far()
        picture("far-$name-window")
        shown.value = far(eta = false)
        picture("far-$name-no-eta")
        shown.value = far(miles = false)
        compose.onAllNodesWithText("Miles left").assertCountEquals(0)
        picture("far-$name-no-miles")
    }

    @Test
    fun `far from the next stop`() = far("full")

    @Test
    @Config(qualifiers = SMALL)
    fun `far from the next stop on a small tablet`() = far("small")

    @Test
    @Config(qualifiers = SPLIT)
    fun `far from the next stop beside a GPS app`() = far("split")

    @Test
    fun `a managed tablet knows its server`() {
        show { PairScreen(false, null, null, null, "fms.example.com") { did += it } }
        compose.onNodeWithText("fms.example.com").assertExists()
    }

    @Test
    fun `the camera is asked for only to scan`() {
        show { PairScreen(false, null, null, { did += "camera" }) { did += it } }
        assertTrue(did.isEmpty())
        picture("pair")
        press("Scan code")
        press("Enter code instead")
        press("Scan code")
        assertEquals(listOf("camera", "camera"), did)
        compose.onNodeWithText("Enter code instead").assertExists()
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
