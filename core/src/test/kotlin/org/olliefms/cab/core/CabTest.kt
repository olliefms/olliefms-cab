package org.olliefms.cab.core

import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.olliefms.sdk.models.FacilityTip
import org.olliefms.sdk.models.FacilityTipPlace
import org.olliefms.sdk.OllieJson
import org.olliefms.sdk.Opt
import org.olliefms.sdk.models.TabletHealth
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.orNull

class CabTest {
    private var trips = listOf(trip("t", "in_transit", stop("a", 1), stop("b", 2)))
    private var down = false
    private var retired = false
    private var shut: String? = null
    private var unlocked = true
    private var asked = 0
    private var tripsDown = false
    private var refusing = false
    private var refusal = "stop-order"
    private var route: String? = null
    private var plan: String? = null
    private var self = """{"id":"p","kind":"device","truck":{"id":"tr","unitNumber":"1208"},
        "roster":[{"driverProfileId":"d","name":"Dale Harris"}],"tablet":{"hours":false,"locationOffCharger":"paused"}}"""
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                return when {
                    down -> MockResponse().setResponseCode(502)
                    shut != null && path != "/v1/me" && (path != "/v1/devices/dev/unlock" || !unlocked) -> MockResponse().setResponseCode(403)
                        .setHeader("Content-Type", "application/problem+json").setBody("""{"type":"https://olliefms.org/problems/$shut","title":"Closed","status":403}""").also { asked++ }
                    path == "/v1/devices/dev/unlock" ->
                        if (retired) MockResponse().setResponseCode(401)
                        else json("""{"token":"olldv_x","expiresAt":"2099-01-01T00:00:00Z"}""")
                    path == "/v1/me" -> json(self).also { reads += "me" }
                    path == "/v1/me/changes" -> versions?.let { json(it) } ?: MockResponse().setResponseCode(404)
                    path == "/v1/me/changes/stream" -> versions?.let {
                        streams++
                        MockResponse().setHeader("Content-Type", "text/event-stream").setBody("id: 1\nevent: versions\ndata: $it\n\n")
                    } ?: MockResponse().setResponseCode(404)
                    path == "/v1/me/health" -> MockResponse().setResponseCode(204).also { health += request.body.readUtf8() }
                    path.startsWith("/brand/logo/") -> {
                        reads += path
                        MockResponse().setBody(if (path.endsWith("bad.png")) "<html>" else "RIFF1234WEBP")
                    }
                    path == "/v1/me/equipment" -> json(equipment()).also { reads += "equipment" }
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
                    path == "/v1/me/trip-changes" -> news?.let { json("""{"items":[$it]}""") }.also { reads += "news" } ?: MockResponse().setResponseCode(404)
                    path.startsWith("/v1/me/trip-changes/") -> {
                        confirms += path.substringAfterLast('/') + request.body.readUtf8()
                        if (refusing) MockResponse().setResponseCode(404).setHeader("Content-Type", "application/problem+json")
                            .setBody("""{"type":"https://olliefms.org/problems/not-found","title":"Not found","status":404}""")
                        else json("""{"items":[]}""").also { news = "" }
                    }
                    path == "/v1/me/permit-book" -> json("""{"truck":null,"trailers":[],"drivers":[],"missing":[],"lease":$lease,"items":[${papers.joinToString { """{"id":"i$it","kind":"permit",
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
                        "unusable":"none","entered":null},{"driver":{"id":"r","name":"Lee"},"now":{"driveMinutes":660,"windowMinutes":840,"cycleMinutes":2190,
                        "breakMinutes":200,"drivableMinutes":200},"unusable":null,"entered":{"id":"i","driverId":"r","asOf":"2026-12-23T17:00:00Z","status":"off_duty",
                        "driveMinutes":660,"windowMinutes":840,"cycleMinutes":2190,"breakMinutes":null,"restingSince":null,"recapMinutes":[],"split":null,"source":"device",
                        "notes":null,"createdBy":"p","createdAt":"2026-12-23T17:00:00Z"}}],"nextCursor":null}""")
                    path == "/v1/trips" && tripsDown -> MockResponse().setResponseCode(500)
                    path == "/v1/trips" -> json("""{"items":${OllieJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(Trip.serializer()), trips)},"nextCursor":null}""").also { reads += "trips" }
                    refusing && path.startsWith("/v1/trips/t/stops/") -> MockResponse().setResponseCode(409)
                        .setHeader("Content-Type", "application/problem+json").setBody("""{"type":"https://olliefms.org/problems/$refusal","title":"Stops out of order","status":409}""")
                    path == "/v1/trips/t/hours-plan" -> plan?.let(::json) ?: MockResponse().setResponseCode(409)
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
    private var lease = "null"
    private val pagesRead = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun equipment() = """{"truck":null,"trailers":[${office.joinToString { """{"id":"id$it","unitNumber":"$it","plate":null,"plateState":null,
        "vin":null,"inspectionDueOn":null,"registrationExpiresOn":null,"outOfService":false,"outOfServiceReason":null,"type":"dry_van"}""" }}]}"""
    @Volatile private var news: String? = null
    private val confirms = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun changed(version: Int, driver: String = "d") = """{"tripId":"t","tripNumber":"4471","driver":{"id":"$driver","name":"Dale Harris"},"version":$version,
        "what":"changed","since":"2026-12-23T17:00:00Z","changes":[{"what":"truck","stopId":null,"stopName":null,"stopType":null,"was":null,"now":null}]}"""
    private var versions: String? = null
    @Volatile private var streams = 0
    private val reads = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val health = java.util.concurrent.CopyOnWriteArrayList<String>()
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
    fun `an app update that cannot read a saved trip keeps the truck and crew`() = runBlocking {
        cab().sync()
        val saved = File(dir, "last.json")
        saved.writeText(saved.readText().replace("\"tripNumber\"", "\"wasNumber\""))
        down = true
        val s = cab().also { it.load() }.state.value
        assertEquals("1208", s.self.truck?.unitNumber)
        assertEquals("Dale Harris", s.self.roster.single().name)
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
    fun `a trip change is confirmed at once, without signal too, and only up to what was shown`() = runBlocking {
        news = changed(2) + "," + changed(2, "e")
        val cab = cab()
        cab.sync()
        assertEquals(listOf("d", "e"), cab.state.value.news(time).single().drivers.map { it.id })
        down = true
        cab.act(Action.Confirm("t", "d", 2))
        assertEquals(listOf("e"), cab.state.value.news(time).single().drivers.map { it.id })
        time += Duration.ofMinutes(1)
        cab.sync()
        val again = cab()
        again.load()
        assertEquals(listOf("e"), again.state.value.news(time).single().drivers.map { it.id })
        down = false
        // Changed once more before the confirmation arrived.
        again.sync()
        assertEquals(listOf("""t{"version":2,"driverId":"d"}"""), confirms)
        assertEquals(0, again.state.value.waiting)
        news = changed(3)
        again.sync()
        assertEquals(3, again.state.value.news(time).single().version)
    }

    @Test
    fun `a confirmation the server refuses is not the driver's trouble`() = runBlocking {
        news = changed(2)
        val cab = cab()
        cab.sync()
        refusing = true
        cab.act(Action.Confirm("t", "d", 2))
        time += Duration.ofMinutes(1)
        cab.sync()
        assertEquals(1, confirms.size)
        assertNull(cab.state.value.refused)
        assertEquals(1, cab.state.value.news(time).size)
    }

    @Test
    fun `trip changes are read again only when the trip changed, or after an hour`() = runBlocking {
        news = ""
        versions = versions()
        val cab = cab()
        repeat(2) { cab.sync() }
        assertEquals(1, reads.count { it == "news" })
        time += Duration.ofMinutes(61)
        cab.sync()
        assertEquals(2, reads.count { it == "news" })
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
        assertEquals("Hooking nobody not taken: a trailer is on another trip", cab.state.value.run { told(refused!!.copy(code = "on-another-trip")) })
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
    fun `a rest entered before the truck drove is never entered again`() {
        fun read(estimate: String = "", drive: Long = 660, cycle: Long = 2_400, status: String = "off_duty", behind: Boolean = false) =
            OllieJson.decodeFromString(org.olliefms.sdk.models.HosAvailable.serializer(), """{"driver":{"id":"d","name":"Dale"},
            "now":{"driveMinutes":$drive,"windowMinutes":400,"cycleMinutes":$cycle,"breakMinutes":200,"drivableMinutes":200},"unusable":null,
            "entered":{"id":"h","driverId":"d","asOf":"2026-12-22T21:00:00Z","status":"$status","driveMinutes":660,"windowMinutes":840,"cycleMinutes":2400,
            "breakMinutes":null,"restingSince":"2026-12-22T11:00:00Z","recapMinutes":[],"split":null,"source":"device","notes":null,"createdBy":"p",
            "createdAt":"2026-12-22T21:00:00Z"}$estimate}""").left(time, behind)
        fun HoursLeft.saved() = enter("off_duty", drive!!, shift!!, cycle!!, time).hours.restingSince.orNull()
        // As from an older server, or still at rest: it goes on.
        for (rest in listOf(read(), read(""","estimate":null"""), read(cycle = 2_900))) {
            assertEquals("off_duty" to false, rest.status to rest.estimated)
            assertEquals("2026-12-22T11:00:00Z", rest.saved())
            // Not from what an older version kept, which did not know.
            assertNull(rest.copy(estimated = null).saved())
        }
        val seen = ""","estimate":{"seenAt":"2026-12-23T17:00:00Z","rests":[],"parked":null}"""
        // Seen to drive, driven by the stop times alone, and drive the server has yet to hear of.
        for (over in listOf(read(seen), read(seen, 300), read(drive = 300), read(cycle = 2_000), read(behind = true))) {
            assertNull(over.status)
            assertNull(over.saved())
        }
        assertEquals("driving", read(drive = 300, status = "driving", behind = true).status)
        val guess = read(seen.replace("[]", """[{"from":"2026-12-22T21:00:00Z","to":"2026-12-23T08:00:00Z"}]"""))
        assertEquals(true, guess.estimated)
        assertNull(guess.saved())
        // What the driver enters is no estimate.
        val said = guess.with(guess.enter("off_duty", 660, 840, 2_400, time))
        assertEquals("off_duty" to false, said.status to said.estimated)
    }

    @Test
    fun `hours read while old positions wait do not carry a rest on`() = runBlocking {
        self = """{"id":"p","kind":"device","roster":[{"driverProfileId":"r","name":"Lee"}]}"""
        val cab = cab()
        cab.sync()
        assertEquals("off_duty", cab.state.value.hours.single().status)
        cab.reporter.record(35.1, -90.0, time.minusSeconds(60))
        cab.sync()
        assertEquals("off_duty", cab.state.value.hours.single().status)
        time = time.plusSeconds(600)
        cab.sync()
        assertNull(cab.state.value.hours.single().status)
    }

    @Test
    fun `a rest under way keeps its beginning, and one in doubt starts anew`() {
        val began = "2026-12-23T13:00:00Z"
        val rest = HoursLeft("d", "Dale", 180, 240, 1_800, "off_duty", began, null, time.stamp(), false)
        fun HoursLeft.since(status: String, drive: Long, shift: Long, cycle: Long) = enter(status, drive, shift, cycle, time).hours.restingSince.orNull()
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

    private fun versions(trip: Int = 1, tips: Int = 1, choices: Int = 1, crew: Int = 1, equipment: Int = 1, brand: Int = 1) =
        """{"trip":"$trip","tips":"$tips","choices":"$choices","crew":"$crew","equipment":"$equipment","brand":"$brand"}"""

    @Test
    fun `only what the office changed is read again`() = runBlocking {
        news = ""
        versions = versions()
        val cab = cab()
        suspend fun read(): List<String> {
            reads.clear()
            tipReads = 0
            cab.sync()
            return reads.toList() + List(tipReads) { "tips" }
        }
        assertEquals(listOf("me", "trips", "news", "equipment", "tips"), read())
        // However long nothing changes, but for what stops asking by itself.
        time = time.plusSeconds(3_599)
        assertEquals(emptyList(), read())
        versions = versions(trip = 2)
        trips = listOf(trip("t", "in_transit", stop("a", 1)))
        assertEquals(listOf("trips", "news", "tips"), read())
        assertEquals(1, cab.state.value.now!!.stops.size)
        // The same place, entered anew: its tips name another stop.
        versions = versions(trip = 3)
        trips = listOf(trip("t", "in_transit", stop("a", 1).copy(id = "a2")))
        assertEquals(listOf("trips", "news", "tips"), read())
        versions = versions(trip = 3, tips = 2)
        assertEquals(listOf("tips"), read())
        versions = versions(trip = 3, tips = 2, crew = 2)
        assertEquals(listOf("me"), read())
        versions = versions(trip = 3, tips = 2, crew = 2, equipment = 2)
        assertEquals(listOf("equipment"), read())
        versions = versions(trip = 3, tips = 2, crew = 2, equipment = 2, choices = 2)
        assertEquals(listOf("me", "trips", "equipment", "tips"), read())
    }

    @Test
    fun `the open line brings a change in at once`() = runBlocking {
        versions = versions()
        val cab = cab()
        val running = launch(Dispatchers.Default) { cab.run { false } }
        withTimeout(10_000) { cab.state.first { it.now != null } }
        val listening = launch(Dispatchers.Default) { cab.listen() }
        withTimeout(10_000) { while (streams == 0) kotlinx.coroutines.delay(20) }
        trips = listOf(trip("t", "in_transit", stop("a", 1)))
        versions = versions(trip = 2)
        // The usual turn is 5 minutes away.
        withTimeout(10_000) { cab.state.first { it.now?.stops?.size == 1 } }
        listening.cancel()
        running.cancel()
    }

    @Test
    fun `a fix brings on the turn the tablet slept through, with its health`() = runBlocking {
        val cab = cab()
        cab.report(org.olliefms.sdk.models.TabletHealth(appVersion = "0.1.8"))
        val running = launch(Dispatchers.Default) { cab.run { false } }
        withTimeout(10_000) { while (health.size < 1) kotlinx.coroutines.delay(20) }
        // The report itself asked for a turn, which may still be on its way.
        kotlinx.coroutines.delay(500)
        time = time.plusSeconds(299)
        cab.catchUp(Duration.ofMinutes(5))
        kotlinx.coroutines.delay(500)
        assertEquals(1, health.size)
        time = time.plusSeconds(1)
        cab.catchUp(Duration.ofMinutes(5))
        withTimeout(10_000) { while (health.size < 2) kotlinx.coroutines.delay(20) }
        running.cancel()
    }

    @Test
    fun `what failed to be read is asked for again, and so is what the driver changed`() = runBlocking {
        versions = versions()
        tripsDown = true
        val cab = cab()
        cab.sync()
        assertNull(cab.state.value.now)
        assertEquals("Dale Harris", cab.state.value.self.roster.single().name)
        // Someone else gets in as the trips cannot be read.
        self = self.replace("Dale Harris", "Ana Ruiz")
        versions = versions(crew = 2)
        cab.sync()
        tripsDown = false
        cab.sync()
        assertEquals("Ana Ruiz", cab.state.value.self.roster.single().name)
        assertEquals("a", cab.state.value.now?.current?.id)
        reads.clear()
        cab.act(Action.Arrive("t", "a", time.toString()))
        time = time.plusSeconds(8)
        cab.sync()
        assertTrue("trips" in reads)
    }

    @Test
    fun `the office hears how the tablet is doing every 5 minutes, and when power goes`() = runBlocking {
        val cab = cab()
        val well = TabletHealth(Opt.of(80L), Opt.of(true), "0.1.0", Opt.of("Android 16"))
        cab.report(well)
        down = true
        cab.act(Action.CheckCall("t", org.olliefms.sdk.models.CheckCallCreate(status = "on_schedule")))
        time = time.plusSeconds(8)
        cab.sync()
        assertTrue(health.isEmpty())
        down = false
        cab.reporter.record(35.0, -90.0, time)
        repeat(3) { cab.sync() }
        cab.report(well.copy(batteryPercent = Opt.of(79L)))
        cab.sync()
        // The check call, which waits its turn after the failure, and the point.
        assertEquals(listOf("""{"batteryPercent":80,"onPower":true,"appVersion":"0.1.0","osVersion":"Android 16","unsent":2}"""), health)
        cab.report(well.copy(onPower = Opt.of(false)))
        cab.sync()
        assertEquals(2, health.size)
        time = time.plusSeconds(300)
        cab.sync()
        assertEquals(3, health.size)
    }

    @Test
    fun `the company's logo is kept, and goes when it changes`() = runBlocking {
        fun brand(logo: String?) { self = """{"id":"p","kind":"device","brand":{"name":"Ridge","mainColor":"#1f6f43","logoUrl":${logo?.let { "\"/brand/logo/$it\"" }}}}""" }
        brand("aa11.png")
        val cab = cab()
        cab.sync()
        assertNull(cab.state.value.logo)
        cab.fetchLogo()
        val first = cab.state.value.logo!!
        assertEquals("aa11.png", first.name)
        assertEquals("#1f6f43", cab.state.value.self.brand?.mainColor)
        cab.sync()
        repeat(2) { cab.fetchLogo() }
        assertEquals(1, reads.count { "logo" in it })
        val again = cab()
        down = true
        again.load()
        assertEquals(first, again.state.value.logo)
        down = false
        brand("bad.png")
        cab.sync()
        repeat(2) { cab.fetchLogo() }
        assertNull(cab.state.value.logo)
        assertEquals(2, reads.count { "logo" in it })
        brand("bb22.png")
        cab.sync()
        cab.fetchLogo()
        assertEquals("bb22.png", cab.state.value.logo?.name)
        assertFalse(first.exists())
        brand(null)
        cab.sync()
        assertNull(cab.state.value.logo)
        assertTrue(File(dir, "logo").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a company's color is moved only as far as it takes to be seen`() {
        val night = 0x1D2925
        val day = 0xEAF1EE
        // Fine as they are.
        assertEquals(MainColor(0xF2B705, 0), mainColor("#F2B705", night))
        assertEquals(MainColor(0x1F3F8F, 0xFFFFFF), mainColor("#1f3f8f", day))
        for (color in listOf("#000000", "#ffffff", "#1f3f8f", "#f2b705", "#808080", "#ff0000", "#0000ff", "#1d2925", "#eaf1ee")) for (ground in listOf(night, day)) {
            val c = mainColor(color, ground)!!
            assertTrue(contrast(c.back, ground) >= 3.0, "$color ${contrast(c.back, ground)}")
            assertTrue(contrast(c.back, c.ink) >= 4.5, "$color words")
        }
        // Maroon at night is a brighter red, not a pink.
        val red = mainColor("#7a1020", night)!!.back
        assertTrue(red shr 16 > 3 * (red and 0xFF), red.toString(16))
        assertEquals(listOf(null, null, null), listOf(null, "green", "#fff").map { mainColor(it, night) })
    }

    @Test
    fun `a company's palette is used whole, or not at all`() {
        val samples = Json.decodeFromString<Map<String, Map<String, JsonElement>>>(javaClass.getResource("/company-colors.json")!!.readText())
        fun colors(palette: TabletSelf.Palette, day: Boolean) =
            if (day) companyColors(palette, true, 0x0E5A47, 0x754800, 0xFFD48A) else companyColors(palette, false, 0x7FE0C0, 0xFFD48A, 0xFFD48A)
        val all = samples.mapValues { Json.decodeFromJsonElement(TabletSelf.Palette.serializer(), it.value.getValue("palette")) }
        for ((name, palette) in all) for (day in listOf(true, false)) assertNotNull(colors(palette, day), "$name, day $day")
        val red = all.getValue("red")
        assertEquals(0xD3202F, colors(red, true)!!.button)
        fun changed(name: String, to: String?) = red.copy(tablet = red.tablet!!.let { t -> t.copy(light = if (to == null) t.light - name else t.light + (name to to)) })
        // Missing, no colour, words that fade, a dark page by day, a menu the status words fade on.
        val bad = listOf("nav" to null, "text" to "red", "textMuted" to "#a0a0a0", "background" to "#202020", "nav" to "#8090b0", "onButton" to "#d02030", "control" to "#f2ebea", "border" to "#fcf9f9", "navActive" to "#1d2f66")
        for ((name, to) in bad) assertNull(colors(changed(name, to), true), "$name $to")
        assertNotNull(colors(changed("nav", null), false))
        assertNull(companyColors(null, true, 0, 0, 0))
    }

    @Test
    fun `a palette is kept for opening without signal, and an odd one costs nothing else`() = runBlocking {
        fun brand(palette: String) { self = """{"id":"p","kind":"device","truck":{"id":"t","unitNumber":"12"},"brand":{"name":"Ridge","mainColor":"#1f6f43","palette":$palette}}""" }
        brand("""{"light":{},"menu":[1],"tablet":{"light":{"nav":"#1d2f66","text":null,"shade":0.5,"soft":{"a":"b"}},"dark":null,"dusk":{}}}""")
        val cab = cab()
        cab.sync()
        val kept = TabletSelf.Palette(TabletSelf.Shades(mapOf("nav" to "#1d2f66"), emptyMap()))
        assertEquals(kept, cab.state.value.self.brand?.palette)
        down = true
        val again = cab()
        again.load()
        assertEquals(kept, again.state.value.self.brand?.palette)
        down = false
        for (odd in listOf("[]", "null", "7", "\"red\"", "{}", """{"tablet":[]}""", """{"tablet":null}""")) {
            brand(odd)
            val next = cab()
            next.sync()
            assertEquals("12", next.state.value.self.truck?.unitNumber, odd)
            assertEquals("#1f6f43", next.state.value.self.brand?.mainColor, odd)
            assertNull(companyColors(next.state.value.self.brand?.palette, true, 0, 0, 0), odd)
        }
    }

    private fun leg(stop: String, progress: String) =
        """{"fromStopId":null,"stopId":"$stop","loaded":true,"kind":"road","progress":"$progress","miles":null,"hazmat":"none","issue":null,"driven":null,"ahead":null}"""

    private fun away(miles: String, minutes: Int? = null) = """{"provider":"valhalla","status":"ready","attribution":null,"legs":[${leg("a", "current")},${leg("b", "ahead")}],
        "truck":{"recordedAt":"$time","onRoute":true,"milesFromRoute":0,"milesToNextStop":$miles${minutes?.let { ""","minutesToNextStop":$it""" }.orEmpty()}}}"""

    @Test
    fun `when the truck should be there, from where it is`() = runBlocking {
        self = self.replace("\"hours\":false", "\"hours\":true")
        fun planned(warning: String = "no_hours", pause: Long = 0) = """{"verdict":"unknown","notice":"","plannedAt":"$time","timezone":"America/Chicago","averageSpeedMph":50,"drivers":[],"after":[],
            "startAt":"$time","finishAt":"$time","miles":5,"drivingMinutes":6,"cycleStrategy":null,"leaveBy":null,"splitSleeper":false,"splitSuggestion":null,
            "stops":[{"tripStopId":"a","name":"a","arriveAt":"${time.plusSeconds(90_000)}","departAt":"${time.plusSeconds(95_000)}","appointmentStart":null,"appointmentEnd":null,"lateMinutes":0,"miles":20,"hoursOnArrival":[]}],
            "events":[{"type":"pre_trip","from":"$time","to":"${time.plusSeconds(900)}","driver":0,"stop":null,"miles":0,"milesToStop":5},
            {"type":"rest","from":"$time","to":"${time.plusSeconds(pause)}","driver":null,"stop":null,"miles":0,"milesToStop":5},
            {"type":"rest","from":"${time.plusSeconds(95_000)}","to":"${time.plusSeconds(99_000)}","driver":null,"stop":null,"miles":0,"milesToStop":0}],
            "warnings":[{"code":"$warning","message":""}]}"""
        val cab = cab()
        fun there(after: Long = 0, driving: Boolean = true) = cab.state.value.run { eta(now!!.ahead!!, time.plusSeconds(after), driving) }
        cab.sync(miles = true)
        assertNull(there())
        // The router's own time beats the rule of thumb, and breaks come on top.
        route = away("5.0", minutes = 17)
        plan = planned(pause = 1_800)
        cab.sync(miles = true)
        assertEquals(time.plusSeconds(17 * 60 + 1_800), there())
        // Counted from where and when it was seen; never in the past, and gone when long overdue.
        route = away("5.0")
        plan = planned()
        cab.sync(miles = true)
        assertEquals(time.plusSeconds(600), there())
        assertEquals(time.plusSeconds(700), there(700))
        assertNull(there(1_300))
        // The rest before the stop counts, not the one after it, and not on old hours.
        plan = planned(pause = 36_000)
        cab.sync(miles = true)
        assertEquals(time.plusSeconds(36_600), there())
        plan = planned("hours_aged", 36_000)
        cab.sync(miles = true)
        assertEquals(time.plusSeconds(600), there())
        // Off the route, by the plan's miles; with none, nothing is made up.
        route = away("null")
        plan = planned()
        cab.sync(miles = true)
        assertEquals(1_200 + (10 / 55.0 * 3_600).toLong() + 1, java.time.Duration.between(time, there()).seconds)
        plan = null
        cab.sync(miles = true)
        assertNull(there())
        // Without a plan, what the law asks of a rested driver.
        route = away("505")
        cab.sync(miles = true)
        assertEquals(1_200 + 32_400 + 1_800, java.time.Duration.between(time, there()).seconds)
        // Told later than that, a standing truck keeps to it.
        trips = listOf(trip("t", "in_transit", stop("a", 1).copy(eta = "${time.plusSeconds(80_000)}"), stop("b", 2)))
        route = away("5.0")
        cab.sync(miles = true)
        assertEquals(listOf(600L, 80_000L), listOf(true, false).map { java.time.Duration.between(time, there(driving = it)).seconds })
        // The server has no word on the way: the last stands.
        route = null
        cab.sync(miles = true)
        assertEquals(time.plusSeconds(600), there())
    }

    @Test
    fun `miles to the next stop, while they are fresh`() = runBlocking {
        val cab = cab()
        cab.sync(miles = true)
        assertTrue(cab.state.value.online && cab.state.value.miles == null)
        route = away("161.6")
        cab.sync(miles = true)
        val s = cab.state.value
        assertEquals("1.4 mi left", s.copy(miles = Miles("a", 1.41, time)).milesTo(s.now!!.stops[0], time))
        assertEquals("162 mi left", s.milesTo(s.now!!.stops[0], time.plusSeconds(500)))
        assertEquals("1,761", s.copy(miles = Miles("a", 1761.2, time)).milesLeft(s.now!!.stops[0], time))
        assertEquals("1.4", s.copy(miles = Miles("a", 1.41, time)).milesLeft(s.now!!.stops[0], time))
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
    fun `a closed company is told, and loses nothing the driver did`() = runBlocking {
        val cab = cab()
        cab.sync()
        shut = "company-closed"
        cab.act(Action.Arrive("t", "a", time.toString()))
        cab.act(Action.Depart("t", "a", time.toString()))
        time = time.plusSeconds(10)
        asked = 0
        cab.sync()
        val s = cab.state.value
        assertEquals("Company closed", s.shut)
        assertEquals(1, asked, "one question a turn, however much there is to send")
        assertEquals(2, s.waiting)
        assertEquals(null, s.refused)
        assertEquals("Truck 1208" to "Company closed", summary(s, time))
        assertTrue(s.online && !s.removed)

        // Started again while closed, it may not even sign in, and that is no reason to ask for pairing.
        unlocked = false
        val again = cab()
        again.load()
        again.sync()
        assertEquals("Company closed", again.state.value.shut)
        assertEquals(2, again.state.value.waiting)
        assertFalse(again.state.value.removed)

        shut = null
        cab.sync()
        assertEquals(null, cab.state.value.shut)
        assertEquals(0, cab.state.value.waiting)
    }

    @Test
    fun `a closed company is told with nothing to send, and stays told without an answer`() = runBlocking {
        self = """{"id":"p","kind":"device","truck":{"id":"tr","unitNumber":"1208"},"tablet":{"trip":false,"checkCalls":false,"hours":false,"trailers":false,"permitBook":true}}"""
        val cab = cab()
        shut = "tenant-suspended"
        cab.sync()
        assertEquals("Company suspended", cab.state.value.shut)
        down = true
        cab.sync()
        assertEquals("Company suspended", cab.state.value.shut)
        down = false
        shut = null
        cab.sync()
        assertEquals(null, cab.state.value.shut)
    }

    @Test
    fun `with only trailers on, the tablet still knows where one is dropped`() = runBlocking {
        self = """{"id":"p","kind":"device","tablet":{"trip":false,"checkCalls":false,"hours":false,"trailers":true}}"""
        val cab = cab()
        cab.sync()
        assertEquals("a", cab.state.value.now?.current?.id)
        assertEquals(listOf("5312"), cab.state.value.trailers.map { it.unit })
        tripsDown = true
        office = listOf("77")
        cab.sync()
        assertEquals(listOf("77"), cab.state.value.trailers.map { it.unit })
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

    @Test
    fun `keeps the statement of lease for no signal`() = runBlocking {
        lease = """{"id":"l","number":null,"startsOn":"2026-01-01","endsOn":null,"carrier":{"id":"c","name":"Halden"},"documents":[{"id":"statement","type":"lease_statement","pages":1}]}"""
        val cab = cab()
        cab.sync()
        assertEquals(1, cab.state.value.papersMissing)
        cab.fetchPapers()
        down = true
        val again = cab()
        again.load()
        again.sync()
        val paper = again.state.value.book!!.papers().single()
        assertEquals("Halden", paper.about())
        assertEquals("%PDF- /v1/me/permit-book/documents/statement/pages/1", again.paper(paper.pages().single())!!.readText())
    }

    @Test
    fun `a leased truck shows the lease and what the carrier holds`() {
        val book = OllieJson.decodeFromString(
            org.olliefms.sdk.models.PermitBook.serializer(),
            """{"truck":{"id":"t","unitNumber":"101"},"trailers":[],"drivers":[],
            "lease":{"id":"l","number":"77","startsOn":"2027-06-01","endsOn":null,"carrier":{"id":"c","name":"Halden Lines","legalName":null,"mcNumber":"1",
            "dotNumber":"2","scac":null,"address":null,"phone":null,"email":null},"documents":[{"id":"d0","type":"lease_agreement","pages":1},{"id":"d2","type":"lease_statement","pages":1}]},
            "items":[{"id":"i","kind":"insurance","type":"auto_liability","label":"Auto liability","number":"9","issuer":null,"jurisdictions":[],
            "holder":{"kind":"carrier","id":"c","label":"Halden Lines"},"tripId":null,"validFrom":null,"expiresOn":null,"status":"active",
            "documents":[{"id":"d1","type":"insurance","pages":2}]}],
            "missing":[]}""",
        )
        val (lease, policy) = book.papers()
        assertEquals("Halden Lines, USDOT 2, MC 1, No. 77", lease.about())
        // On the tablet it may still be the day before the lease starts.
        assertNull(lease.term(time, java.time.ZoneOffset.UTC))
        assertEquals("Expires Dec 31, 2026" to true, lease.copy(expiresOn = "2026-12-31").term(time, java.time.ZoneOffset.UTC))
        assertEquals("No. 9, Halden Lines", policy.about())
        // The statement comes before the agreement, whatever order they were uploaded in.
        assertEquals(listOf(PaperPage("d2", 1), PaperPage("d0", 1), PaperPage("d1", 1), PaperPage("d1", 2)), book.pages())
        assertEquals(book.items, book.copy(lease = null).papers())
    }
}
