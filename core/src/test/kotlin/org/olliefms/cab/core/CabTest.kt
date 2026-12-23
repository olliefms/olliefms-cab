package org.olliefms.cab.core

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.olliefms.sdk.models.FacilityTip
import org.olliefms.sdk.models.FacilityTipPlace
import org.olliefms.sdk.OllieJson
import org.olliefms.sdk.models.Trip

class CabTest {
    private var trips = listOf(trip("t", "in_transit", stop("a", 1), stop("b", 2)))
    private var down = false
    private var retired = false
    private var tripsDown = false
    private var refusing = false
    private var refusal = "stop-order"
    private var route: String? = null
    private var self = """{"id":"p","kind":"device","truck":{"id":"tr","unitNumber":"1208"},
        "roster":[{"driverProfileId":"d","name":"Dale Harris"}],"tablet":{"hours":false,"locationOffCharger":"paused"}}"""
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                return when {
                    down -> MockResponse().setResponseCode(502)
                    path == "/v1/devices/dev/unlock" ->
                        if (retired) MockResponse().setResponseCode(401)
                        else json("""{"token":"olldv_x","expiresAt":"2099-01-01T00:00:00Z"}""")
                    path == "/v1/me" -> json(self)
                    path == "/v1/me/equipment" -> json("""{"truck":null,"trailers":[${office.joinToString { """{"id":"id$it","unitNumber":"$it","plate":null,"plateState":null,
                        "vin":null,"inspectionDueOn":null,"registrationExpiresOn":null,"outOfService":false,"outOfServiceReason":null,"type":"dry_van"}""" }}]}""")
                    path == "/v1/me/equipment/trailers" -> {
                        val body = request.body.readUtf8()
                        hooks += body
                        if ("nobody" in body) MockResponse().setResponseCode(400).setHeader("Content-Type", "application/problem+json")
                            .setBody("""{"type":"https://olliefms.org/problems/validation","title":"No","status":400}""")
                        else MockResponse().setResponseCode(503)
                    }
                    path == "/v1/hos/available" && hoursLost -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                    path == "/v1/hos/available" -> json("""{"items":[{"driver":{"id":"d","name":"Dale Harris"},"now":{"driveMinutes":247,"windowMinutes":390,
                        "cycleMinutes":2130,"breakMinutes":200,"drivableMinutes":200},"unusable":null,"entered":{"id":"h","driverId":"d","asOf":"2026-12-23T17:00:00Z",
                        "status":"driving","driveMinutes":300,"windowMinutes":450,"cycleMinutes":2190,"breakMinutes":null,"restingSince":null,"recapMinutes":[],
                        "split":null,"source":"device","notes":null,"createdBy":"p","createdAt":"2026-12-23T17:00:00Z"}},{"driver":{"id":"e","name":"Ana Ruiz"},"now":null,
                        "unusable":"none","entered":null}],"nextCursor":null}""")
                    path == "/v1/trips" && tripsDown -> MockResponse().setResponseCode(500)
                    path == "/v1/trips" -> json("""{"items":${OllieJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(Trip.serializer()), trips)},"nextCursor":null}""")
                    refusing && path.startsWith("/v1/trips/t/stops/") -> MockResponse().setResponseCode(409)
                        .setHeader("Content-Type", "application/problem+json").setBody("""{"type":"https://olliefms.org/problems/$refusal","title":"Stops out of order","status":409}""")
                    path == "/v1/trips/t/route" -> route?.let(::json) ?: MockResponse().setResponseCode(500)
                    path.startsWith("/v1/trips/t/stops/") -> json(OllieJson.encodeToString(Trip.serializer(), trips[0]))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        start()
    }
    private val dir: File = Files.createTempDirectory("cab").toFile()
    private var time = Instant.parse("2026-12-23T18:00:00Z")
    private var office = listOf("5312")
    private val hooks = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var hoursLost = false

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun cab() = Cab(PairedTablet(server.url("/").toString().trimEnd('/'), "dev", "Cab 1208", "s3cret"), dir, OkHttpClient(), { time })

    @AfterTest
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    @Test
    fun `knows its truck, crew and choices, and keeps them without signal`() = runBlocking {
        cab().sync()
        down = true
        val cab = cab()
        cab.load()
        cab.sync()
        val s = cab.state.value
        assertFalse(s.online || s.removed)
        assertEquals("1208", s.self.truck?.unitNumber)
        assertEquals("Dale Harris", s.self.roster.single().name)
        assertEquals(listOf(true, false, false), s.self.tablet.run { listOf(trip, hours, photos) })
        assertEquals("paused", s.self.tablet.locationOffCharger)
        assertEquals("a", s.now?.current?.id)
    }

    @Test
    fun `an arrival shows at once, survives a restart, and is not asked for again after sending`() = runBlocking {
        val cab = cab()
        cab.sync()
        val key = cab.act(Action.Arrive("t", "a", time.toString()))
        assertTrue(cab.state.value.now!!.arrived)
        assertTrue(cab.undo(key))
        assertFalse(cab.state.value.now!!.arrived)

        cab.act(Action.Arrive("t", "a", time.toString()))
        val again = cab()
        again.load()
        assertTrue(again.state.value.now!!.arrived)
        assertEquals(1, again.state.value.waiting)

        time = time.plusSeconds(8)
        tripsDown = true
        again.sync()
        assertEquals(0, again.state.value.waiting)
        assertTrue(again.state.value.now!!.arrived)
    }

    @Test
    fun `each refusal is shown until dismissed, unless the server had it already`() = runBlocking {
        refusing = true
        val cab = cab()
        cab.sync()
        cab.act(Action.Arrive("t", "a", time.toString()))
        cab.act(Action.Arrive("t", "b", time.toString()))
        time = time.plusSeconds(8)
        cab.sync()
        val again = cab()
        again.load()
        val first = again.state.value.refused!!
        assertEquals("a", (first.queued.action as Action.Arrive).stopId)
        assertTrue(again.state.value.told(first).endsWith("not taken: Stops out of order"))
        again.dismiss(first)
        assertEquals("b", (again.state.value.refused!!.queued.action as Action.Arrive).stopId)
        trips = listOf(trip("t", "in_transit", stop("a", 1), stop("b", 2).copy(actualArrival = time.toString())))
        again.sync()
        assertNull(again.state.value.refused)
    }

    @Test
    fun `trailers and hours show what the driver changed before it is sent`() = runBlocking {
        self = """{"id":"p","kind":"device","roster":[{"driverProfileId":"d","name":"Dale Harris"},{"driverProfileId":"e","name":"Ana Ruiz"}]}"""
        val cab = cab()
        cab.sync()
        assertEquals(listOf("5312"), cab.state.value.trailers.map { it.unit })
        assertEquals(listOf<Long?>(247, null), cab.state.value.hours.map { it.drive })

        cab.act(drop(cab.state.value.trailers.single(), cab.state.value.now))
        cab.act(Action.Hook(Trailer.numbered("88")))
        cab.act(cab.state.value.hours.last().enter("on_duty", 600, 700, 3_000, time))
        val again = cab()
        again.load()
        assertEquals(listOf("88"), again.state.value.trailers.map { it.unit })
        assertEquals(listOf<Long?>(247, 600), again.state.value.hours.map { it.drive })
    }

    @Test
    fun `a trailer change keeps what the office changed meanwhile`() = runBlocking {
        val cab = cab()
        cab.sync()
        cab.act(Action.Hook(Trailer.numbered("88")))
        cab.act(drop(cab.state.value.trailers.first(), null))
        office = listOf("7001")
        time = time.plusSeconds(8)
        cab.sync()
        // Dropping 5312 is still to come: it waits for the hook, which got no answer.
        assertEquals(listOf("""{"trailers":[{"trailerId":"id7001"},{"unitNumber":"88"}]}"""), hooks.toList())
        assertEquals(listOf("7001", "88"), cab.state.value.trailers.map { it.unit })
    }

    @Test
    fun `a trailer the server refuses does not take the next change with it`() = runBlocking {
        val cab = cab()
        cab.sync()
        cab.act(Action.Hook(Trailer.numbered("nobody")))
        cab.act(Action.Drop(cab.state.value.trailers.first(), "f1"))
        time = time.plusSeconds(8)
        cab.sync()
        assertEquals("""{"trailers":[],"dropFacilityId":"f1"}""", hooks.last())
        assertEquals("Hooking nobody not taken: No", cab.state.value.run { told(refused!!) })
    }

    @Test
    fun `one already hooked or dropped is not asked for again`() = runBlocking {
        val cab = cab()
        cab.sync()
        cab.act(Action.Hook(Trailer.numbered("5312")))
        cab.act(Action.Drop(Trailer.numbered("9"), null))
        time = time.plusSeconds(8)
        cab.sync()
        assertTrue(hooks.isEmpty())
        assertEquals(0, cab.state.value.waiting)
    }

    @Test
    fun `a trip is shown even when the reading after it is cut off`() = runBlocking {
        hoursLost = true
        val cab = cab()
        cab.sync()
        assertEquals("a", cab.state.value.now?.current?.id)
    }

    @Test
    fun `a rest under way keeps its beginning until the driver has worked`() {
        val rest = HoursLeft("d", "Dale", 600, 700, 3_000, "off_duty", "2026-12-23T01:00:00Z", null, time.stamp())
        fun since(h: HoursLeft, status: String, drive: Long) = h.enter(status, drive, 840, 3_000, time).hours.restingSince
        assertEquals("2026-12-23T01:00:00Z", since(rest, "off_duty", 660))
        assertEquals("2026-12-22T23:00:00Z", since(rest.copy(restingSince = "2026-12-22T23:00:00Z"), "off_duty", 660))
        assertEquals(listOf(null, null, null), listOf(since(rest, "off_duty", 300), since(rest, "driving", 660), since(rest, "sleeper", 660)))
        assertEquals(null, since(rest.copy(drive = null, shift = null, cycle = null), "off_duty", 660))
    }

    @Test
    fun `a tip that is only a place says so and can be opened`() {
        val tip = FacilityTip(
            id = "x", facilityId = "f", topic = "entrance", answer = null, text = null, place = FacilityTipPlace(35.1, -90.0), photoIds = emptyList(), source = "crew",
            mine = false, canChange = false, myVote = null, status = "current", doubts = emptyList(), confirmations = 0, reports = 0,
            lastConfirmedAt = "2026-12-22T12:00:00Z", checkedAt = null, createdAt = "2026-12-22T12:00:00Z",
        )
        assertEquals(Tip(false, "Entrance", "Confirmed yesterday", "geo:35.1,-90.0?q=35.1,-90.0(Entrance)"), tip.shown(time))
    }

    @Test
    fun `minutes left move in fives within the rule`() {
        assertEquals(listOf(250L, 240L, 660L, 0L), listOf(moveMinutes(247, 5, 660), moveMinutes(247, -5, 660), moveMinutes(640, 60, 660), moveMinutes(20, -60, 660)))
    }

    @Test
    fun `a refusal about a trip that is over is not shown`() = runBlocking {
        val cab = cab()
        cab.sync()
        refusing = true
        refusal = "trip-state"
        cab.act(Action.Depart("t", "b", time.toString()))
        trips = emptyList()
        time = time.plusSeconds(8)
        cab.sync()
        assertNull(cab.state.value.refused)
        assertEquals(0, cab.state.value.waiting)
    }

    @Test
    fun `miles to the next stop, while they are fresh`() = runBlocking {
        val cab = cab()
        cab.sync(miles = true)
        assertTrue(cab.state.value.online && cab.state.value.miles == null)
        fun leg(stop: String, progress: String) = """{"fromStopId":null,"stopId":"$stop","loaded":true,"kind":"road","progress":"$progress","miles":null,"hazmat":"none","issue":null,"driven":null,"ahead":null}"""
        route = """{"provider":"valhalla","status":"ready","attribution":null,"legs":[${leg("a", "current")},${leg("b", "ahead")}],
            "truck":{"recordedAt":"$time","onRoute":true,"milesFromRoute":0,"milesToNextStop":161.6}}"""
        cab.sync(miles = true)
        val s = cab.state.value
        assertEquals("162 mi", s.milesTo(s.now!!.stops[0], time.plusSeconds(500)))
        assertNull(s.milesTo(s.now!!.stops[1], time))
        assertNull(s.milesTo(s.now!!.stops[0], time.plusSeconds(601)))
    }

    @Test
    fun `a tablet the office removed says so, and comes back if it is let in again`() = runBlocking {
        val cab = cab()
        retired = true
        cab.sync()
        assertTrue(cab.state.value.removed)
        retired = false
        cab.sync()
        assertFalse(cab.state.value.removed)
    }

    @Test
    fun `with only trailers on, the tablet still knows where one is dropped`() = runBlocking {
        self = """{"id":"p","kind":"device","tablet":{"trip":false,"checkCalls":false,"hours":false,"trailers":true}}"""
        val cab = cab()
        cab.sync()
        assertEquals("a", cab.state.value.now?.current?.id)
        assertEquals(listOf("5312"), cab.state.value.trailers.map { it.unit })
    }

    @Test
    fun `reads no trips when nothing on the tablet uses them`() = runBlocking {
        self = """{"id":"p","kind":"device","tablet":{"trip":false,"checkCalls":false,"hours":false,"trailers":false}}"""
        val cab = cab()
        cab.sync()
        assertNull(cab.state.value.now)
        assertTrue(List(server.requestCount) { server.takeRequest().path!! }.none { it.startsWith("/v1/trips") })
    }

    @Test
    fun `the secret stays out of logs`() {
        assertFalse("s3cret" in PairedTablet("https://a.com", "dev", "Cab", "s3cret").toString())
    }
}
