package org.olliefms.cab.core

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.OllieClient
import org.olliefms.sdk.OllieException
import org.olliefms.sdk.auth.StaticToken

class OutboxTest {
    private val server = MockWebServer().apply { start() }
    private val dir: File = Files.createTempDirectory("outbox").toFile()
    private var time = Instant.parse("2026-12-23T18:00:00Z")

    private fun outbox() = Outbox(
        File(dir, "q"), OllieClient(server.url("/").toString().trimEnd('/'), StaticToken("t")), { time },
    )

    @AfterTest
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun problem(status: Int, code: String) = MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/problem+json")
        .setBody("""{"type":"https://olliefms.org/problems/$code","title":"No","status":$status}""")

    private fun arrive(stop: String) = Action.Arrive("t", stop, "2026-12-23T18:00:00Z")

    @Test
    fun `waits out Undo, then keeps an action until the server has it, with one key`() = runBlocking {
        val key = outbox().add(arrive("a")).single().key
        outbox().flush()
        assertEquals(0, server.requestCount)

        time = time.plusSeconds(8)
        server.enqueue(MockResponse().setResponseCode(503))
        assertFailsWith<OllieException> { outbox().flush() }
        // Another object, as after a restart.
        assertEquals(key, outbox().waiting().single().key)
        server.enqueue(problem(409, "idempotency-in-progress"))
        assertFailsWith<OllieException> { outbox().flush() }
        val keys = List(2) { server.takeRequest() }.map { it.getHeader("Idempotency-Key") }
        assertEquals(listOf<String?>(key, key), keys)
        assertEquals(1, outbox().waiting().size)
    }

    @Test
    fun `a refused action is kept until dismissed and does not hold up the next`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"), arrive("b"))
        time = time.plusSeconds(8)
        server.enqueue(problem(409, "trip-state"))
        server.enqueue(MockResponse().setResponseCode(503))
        assertFailsWith<OllieException> { box.flush() }
        val refused = outbox().refused().single()
        assertEquals("a", (refused.queued.action as Action.Arrive).stopId)
        assertEquals("No", refused.reason)
        outbox().dismiss(refused.queued.key)
        assertTrue(outbox().refused().isEmpty())
        assertEquals("b", (box.waiting().single().action as Action.Arrive).stopId)
        server.takeRequest()
        val sent = server.takeRequest()
        assertEquals("/v1/trips/t/stops/b", sent.path)
        assertEquals("""{"actualArrival":"2026-12-23T18:00:00Z"}""", sent.body.readUtf8())
    }

    @Test
    fun `a refused field says what is wrong with it`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"))
        time = time.plusSeconds(8)
        server.enqueue(
            problem(400, "validation").setBody(
                """{"type":"https://olliefms.org/problems/validation","title":"Validation failed","status":400,"detail":"One or more fields are invalid",
                    "errors":[{"path":"trailers.0.unitNumber","message":"No trailer 88 is recorded: give ownerName, ownership and type to add it"}]}""",
            ),
        )
        box.flush()
        assertEquals("No trailer 88 is recorded", box.refused().single().reason)
    }

    @Test
    fun `a page from the truck stop's Wi-Fi, or a lost sign-in, loses nothing`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"))
        time = time.plusSeconds(8)
        server.enqueue(MockResponse().setResponseCode(403).setBody("<html>Buy Wi-Fi</html>"))
        assertFailsWith<OllieApiException> { box.flush() }
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>Buy Wi-Fi</html>"))
        assertFailsWith<OllieException> { box.flush() }
        repeat(2) { server.enqueue(problem(401, "unauthenticated")) }
        assertFailsWith<OllieException> { box.flush() }
        assertEquals(1, box.waiting().size)
        assertTrue(box.refused().isEmpty())
    }

    @Test
    fun `Undo takes back what has not gone, and a clock set back does not hold it`() = runBlocking {
        val box = outbox()
        val (a, b) = box.add(arrive("a"), arrive("b"))
        assertTrue(box.undo(a.key))
        assertFalse(box.undo(a.key))
        assertEquals(listOf(b.key), box.waiting().map { it.key })
        time = time.minusSeconds(86_400)
        server.enqueue(problem(404, "not-found"))
        box.flush()
        assertEquals(1, server.requestCount)
        assertTrue(box.waiting().isEmpty())
    }

    @Test
    fun `one the server already took counts as sent`() = runBlocking {
        val sent = mutableListOf<String>()
        val box = Outbox(File(dir, "q"), OllieClient(server.url("/").toString().trimEnd('/'), StaticToken("t")), { time }, onSent = { sent += it.key })
        val key = box.add(arrive("a")).single().key
        time = time.plusSeconds(8)
        server.enqueue(problem(422, "idempotency-mismatch"))
        box.flush()
        assertEquals(listOf(key), sent)
        assertTrue(box.waiting().isEmpty() && box.refused().isEmpty())
    }

    @Test
    fun `one the server cannot take now waits longer each time, and holds up only its own trip`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"), arrive("b"), Action.Arrive("other", "c", "2026-12-23T18:00:00Z"))
        time = time.plusSeconds(8)
        server.enqueue(problem(500, "internal"))
        server.enqueue(MockResponse().setResponseCode(503))
        assertFailsWith<OllieException> { box.flush() }
        assertEquals(listOf("/v1/trips/t/stops/a", "/v1/trips/other/stops/c"), List(2) { server.takeRequest().path })

        // Still held: only the other trip's is tried.
        server.enqueue(problem(404, "not-found"))
        box.flush()
        assertEquals("/v1/trips/other/stops/c", server.takeRequest().path)

        time = time.plusSeconds(18)
        server.enqueue(problem(429, "rate-limited").setHeader("Retry-After", "300"))
        assertFailsWith<OllieException> { box.flush() }
        time = time.plusSeconds(290)
        box.flush()
        assertEquals(4, server.requestCount)

        assertEquals(10_000, box.nextIn())

        // A day of the same fault, and it is set aside for the driver to see.
        time = time.plusSeconds(86_400)
        server.enqueue(problem(500, "internal"))
        server.enqueue(problem(404, "not-found"))
        box.flush()
        assertTrue(box.waiting().isEmpty())
        assertEquals(3, box.refused().size)
    }

    @Test
    fun `one that waited days for signal is not given up on at the server's first fault`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"))
        time = time.plusSeconds(200_000)
        server.enqueue(problem(500, "internal"))
        assertFailsWith<OllieException> { box.flush() }
        assertEquals(1, outbox().waiting().size)
        assertTrue(box.refused().isEmpty())
    }

    @Test
    fun `days the company was closed do not count as the server failing`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"), Action.Arrive("other", "c", "2026-12-23T18:00:00Z"))
        time = time.plusSeconds(8)
        repeat(2) { server.enqueue(problem(500, "internal")) }
        assertFailsWith<OllieException> { box.flush() }
        time = time.plusSeconds(200_000)
        server.enqueue(problem(403, "company-closed"))
        assertFailsWith<OllieException> { box.flush() }
        box.forgive()
        repeat(2) { server.enqueue(problem(500, "internal")) }
        assertFailsWith<OllieException> { box.flush() }
        assertEquals(2, box.waiting().size)
        assertTrue(box.refused().isEmpty())
    }

    @Test
    fun `a damaged file is set aside`() = runBlocking {
        val box = outbox()
        box.add(arrive("a"))
        val file = File(dir, "q").listFiles()!!.single()
        file.writeText("{")
        box.flush()
        assertEquals(listOf(file.name + ".bad"), File(dir, "q").list()!!.toList())
    }
}
