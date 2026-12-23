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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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
                    path == "/v1/me/equipment" -> json(equipment())
                    path == "/v1/me/equipment/trailers" -> {
                        val body = request.body.readUtf8()
                        hooks += body
                        if ("nobody" in body) MockResponse().setResponseCode(400).setHeader("Content-Type", "application/problem+json")
                            .setBody("""{"type":"https://olliefms.org/problems/validation","title":"No","status":400}""")
                        else if (!taking) MockResponse().setResponseCode(503)
                        else {
                            office = Regex(""""(?:trailerId":"id|unitNumber":")([^"]+)""").findAll(body).map { it.groupValues[1] }.toList()
                            if (answerLost) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else json("""{"truckId":"tr","trailerIds":[],"added":[]}""")
                        }
                    }
                    path == "/v1/trips/t/tips" -> {
                        tipReads++
                        if (tipsDown) MockResponse().setResponseCode(500) else json("""{"tripId":"t","items":[]}""")
                    }
                    path == "/v1/me/permit-book" -> json("""{"truck":null,"trailers":[],"drivers":[],"missing":[],"items":[${papers.joinToString { """{"id":"i$it","kind":"permit",
                        "type":"oversize","label":"Oversize","number":"88","issuer":null,"jurisdictions":["TX","OK"],"holder":{"kind":"truck","id":"tr","label":"Truck 1208"},
                        "tripId":null,"validFrom":null,"expiresOn":"2026-12-30","status":"active","documents":[{"id":"$it","type":"permit","pages":2}]}""" }}]}""")
                    path.startsWith("/v1/me/permit-book/documents/") -> {
                        pagesRead += path.substringAfter("documents/")
                        when {
                            path.endsWith("gone/pages/2") -> MockResponse().setResponseCode(404)
                            path.contains("broken") -> MockResponse().setResponseCode(503)
                            path.contains("signin") -> MockResponse().setBody("<html>Sign in</html>")
                            path.contains("slow") -> MockResponse().setBody("%PDF-" + "x".repeat(200_000)).throttleBody(1_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
                            path.contains("cut") -> MockResponse().setBody("%PDF-" + "x".repeat(200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                            else -> MockResponse().setBody("%PDF- $path")
                        }
                    }
                    path == "/v1/hos/available" && hoursSlow -> json("{}").setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS)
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
    private var taking = false
    private var answerLost = false
    private var tipsDown = false
    private var tipReads = 0
    private var hoursSlow = false
    private var papers = listOf<String>()
    private val pagesRead = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun equipment() = """{"truck":null,"trailers":[${office.joinToString { """{"id":"id$it","unitNumber":"$it","plate":null,"plateState":null,
        "vin":null,"inspectionDueOn":null,"registrationExpiresOn":null,"outOfService":false,"outOfServiceReason":null,"type":"dry_van"}""" }}]}"""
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
    fun `a hook the server took is not made twice when its answer is lost`() = runBlocking {
        taking = true
        answerLost = true
        val cab = cab()
        cab.sync()
        cab.act(Action.Hook(Trailer.numbered("88")))
        time = time.plusSeconds(8)
        cab.sync()
        assertEquals(1, cab.state.value.waiting)
        answerLost = false
        // The HTTP client itself may have asked again, under the same key.
        val asked = hooks.size
        cab.act(drop(cab.state.value.trailers.last(), null))
        time = time.plusSeconds(8)
        cab.sync()
        // The hook is seen to be done, so only the drop is asked for.
        assertEquals(listOf("""{"trailers":[{"trailerId":"id5312"}]}"""), hooks.drop(asked))
        assertEquals(listOf("5312"), cab.state.value.trailers.map { it.unit })
        assertEquals(0, cab.state.value.waiting)
    }

    @Test
    fun `two owners' trailers of one number can be on together, and the later one is dropped`() {
        val fleet = Trailer.numbered("1234").copy(ref = OllieJson.parseToJsonElement("""{"trailerId":"a"}""") as kotlinx.serialization.json.JsonObject)
        val new = Trailer.new("1234", "Landstar", "carrier", "reefer")
        assertEquals(listOf(fleet, new), listOf(fleet).with(Action.Hook(new)))
        assertEquals(listOf(fleet), listOf(fleet).with(Action.Hook(Trailer.numbered("1234"))))
        val theirs = fleet.copy(ref = OllieJson.parseToJsonElement("""{"trailerId":"b"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(listOf(fleet), listOf(fleet, theirs).with(Action.Drop(new, null)))
        assertEquals(listOf(theirs), listOf(fleet, theirs).with(Action.Drop(fleet, null)))
    }

    @Test
    fun `a trip shows while the hours are still being read`() = runBlocking {
        self = """{"id":"p","kind":"device","tablet":{"hours":true}}"""
        hoursSlow = true
        val cab = cab()
        val syncing = launch(Dispatchers.IO) { cab.sync() }
        withTimeout(2_000) { cab.state.first { it.now != null } }
        syncing.cancel()
    }

    @Test
    fun `keeps the permit book's pages for no signal, and forgets papers taken out of it`() = runBlocking {
        papers = listOf("doc", "gone")
        val cab = cab()
        cab.sync()
        assertEquals(4, cab.state.value.papersMissing)
        cab.fetchPapers()
        cab.fetchPapers()
        // One refused is not asked for over and over.
        assertEquals(listOf("doc/pages/1", "doc/pages/2", "gone/pages/1", "gone/pages/2"), pagesRead.toList())
        assertEquals(0, cab.state.value.papersMissing)

        down = true
        val again = cab()
        again.load()
        again.sync()
        val item = again.state.value.book!!.items.first()
        assertEquals("%PDF- /v1/me/permit-book/documents/doc/pages/2", again.paper(item.pages()[1])!!.readText())
        assertEquals("No. 88, TX OK, Truck 1208", item.about())
        assertEquals("Expires Dec 30, 2026" to true, item.term(time, java.time.ZoneId.of("America/Chicago")))
        assertEquals("Expired Dec 30, 2026" to true, item.term(Instant.parse("2026-12-31T06:00:00Z"), java.time.ZoneId.of("America/Chicago")))

        down = false
        papers = listOf("gone")
        time = time.plusSeconds(900)
        again.sync()
        assertNull(again.paper(PaperPage("doc", 1)))
        assertEquals("%PDF- /v1/me/permit-book/documents/gone/pages/1", again.paper(PaperPage("gone", 1))!!.readText())

        self = """{"id":"p","kind":"device","tablet":{"permitBook":false}}"""
        again.sync()
        assertNull(again.state.value.book)
        assertTrue(File(dir, "papers").list().isNullOrEmpty())
        assertNull(again.paper(PaperPage("gone", 1)))
    }

    @Test
    fun `a page that cannot be had waits longer each time and holds up no other`() = runBlocking {
        papers = listOf("broken", "signin", "cut", "doc")
        val cab = cab()
        cab.sync()
        repeat(3) { cab.fetchPapers() }
        assertEquals(papers.flatMap { listOf("$it/pages/1", "$it/pages/2") }, pagesRead.distinct())
        val once = pagesRead.size
        assertTrue(cab.paper(PaperPage("doc", 2)) != null)
        listOf("broken", "signin", "cut").forEach { assertNull(cab.paper(PaperPage(it, 1))) }
        time = time.plusSeconds(60)
        cab.fetchPapers()
        assertTrue(pagesRead.size > once)
        val twice = pagesRead.size
        time = time.plusSeconds(60)
        cab.fetchPapers()
        assertEquals(twice, pagesRead.size)
    }

    @Test
    fun `running fetches the pages by itself, and stops at once in the middle of one`() = runBlocking {
        papers = listOf("doc", "slow")
        val cab = cab()
        val running = launch(Dispatchers.Default) { cab.run { true } }
        withTimeout(10_000) { while (cab.paper(PaperPage("doc", 2)) == null || pagesRead.none { "slow" in it }) kotlinx.coroutines.delay(20) }
        val began = System.nanoTime()
        running.cancel()
        withTimeout(10_000) { running.join() }
        assertTrue(System.nanoTime() - began < 8_000_000_000)
        assertNull(cab.paper(PaperPage("slow", 1)))
    }

    @Test
    fun `a paper before its time says when it starts`() {
        val item = org.olliefms.sdk.models.PermitBookItemsItem(
            id = "a", kind = "filing", type = "irp_cab_card", label = "Cab card", number = null, issuer = null, jurisdictions = emptyList(),
            holder = org.olliefms.sdk.models.PermitBookItemsItemHolder("truck", "tr", "Truck 1208"), tripId = null,
            validFrom = "2027-02-01", expiresOn = "2027-12-30", status = "pending", documents = emptyList(),
        )
        val zone = java.time.ZoneId.of("America/Chicago")
        assertEquals("Starts Feb 1, 2027" to true, item.term(time, zone))
        assertEquals("Expires Dec 30, 2027" to false, item.term(Instant.parse("2027-02-01T06:00:00Z"), zone))
        assertNull(item.copy(validFrom = null, expiresOn = null).term(time, zone))
    }

    @Test
    fun `tips are read again soon after a failure, and seldom otherwise`() = runBlocking {
        tipsDown = true
        val cab = cab()
        repeat(2) { cab.sync() }
        assertEquals(2, tipReads)
        tipsDown = false
        repeat(3) { cab.sync() }
        assertEquals(3, tipReads)
        time = time.plusSeconds(300)
        cab.sync()
        assertEquals(4, tipReads)
    }

    @Test
    fun `a rest under way keeps its beginning, and one in doubt starts anew`() {
        val began = "2026-12-23T13:00:00Z"
        val rest = HoursLeft("d", "Dale", 180, 240, 1_800, "off_duty", began, null, time.stamp())
        fun HoursLeft.since(status: String, drive: Long, shift: Long, cycle: Long) = enter(status, drive, shift, cycle, time).hours.restingSince
        assertEquals(began, rest.since("off_duty", 660, 840, 1_800))
        assertEquals("2026-12-23T12:00:00Z", rest.copy(restingSince = "2026-12-23T12:00:00Z").since("off_duty", 660, 840, 1_800))
        // Rounded to five minutes.
        assertEquals(began, rest.copy(drive = 182, shift = 243).since("off_duty", 180, 240, 1_800))
        assertEquals(listOf(null, null, null), listOf(rest.since("off_duty", 60, 240, 1_800), rest.since("driving", 180, 240, 1_800), rest.since("sleeper", 180, 240, 1_800)))
        assertNull(rest.copy(drive = null, shift = null, cycle = null).since("off_duty", 660, 840, 1_800))

        // Read four hours ago: the shift ran down through the rest.
        val old = rest.copy(readAt = "2026-12-23T14:00:00Z")
        assertEquals(began, old.since("off_duty", 180, 0, 1_800))
        // More than there was: another rest came between, and maybe work.
        assertNull(old.since("off_duty", 240, 300, 1_860))
        // The office's clock is ahead.
        assertEquals(time.stamp(), rest.copy(asOf = time.plusSeconds(25).stamp()).since("off_duty", 180, 240, 1_800))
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
