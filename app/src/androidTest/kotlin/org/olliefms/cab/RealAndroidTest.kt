package org.olliefms.cab

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.core.pair
import org.olliefms.cab.ui.draw
import org.olliefms.cab.ui.sheets
import org.olliefms.sdk.OllieJson
import org.olliefms.sdk.models.CheckCallCreate
import org.olliefms.sdk.models.Trip

/**
 * What only a real Android can tell: its patterns, Keystore, TLS and PDF drawing are its own. Not for a tablet in use:
 * the run puts a build of its own on it and leaves the test's pairing there.
 */
@RunWith(AndroidJUnit4::class)
class RealAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val asked = CopyOnWriteArrayList<String>()
    private val sent = CopyOnWriteArrayList<String>()
    private var time = Instant.now()
    private val own = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val server = MockWebServer().apply {
        useHttps(HandshakeCertificates.Builder().heldCertificate(own).build().sslSocketFactory(), false)
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                asked += "${request.method} $path"
                if (request.method == "POST" && path.startsWith("/v1/trips/")) sent += request.body.readUtf8()
                return when (path) {
                    "/v1/devices/pair" -> json("""{"device":{"id":"dev","name":"Cab 1208"},"truck":{"id":"tr","unitNumber":"1208"},"secret":"s3cret"}""")
                    "/v1/devices/dev/unlock" -> json("""{"token":"olldv_x","expiresAt":"2099-01-01T00:00:00Z"}""")
                    "/v1/me" -> json("""{"id":"p","kind":"device","truck":{"id":"tr","unitNumber":"1208"},"roster":[],"tablet":{}}""")
                    "/v1/trips" -> json("""{"items":[${OllieJson.encodeToString(Trip.serializer(), trip)}],"nextCursor":null}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        start()
    }
    private val http = OkHttpClient.Builder().postQuantum(
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("test", own.certificate)
        },
    ).build()
    private val dir = File(context.cacheDir, "real-android-test")

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @After
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    @Test
    fun pairsKeepsItsSecretReadsItsTripAndSendsWhatTheDriverDoes(): Unit = runBlocking {
        val link = PairingLink.parse("olliefms-cab://pair?server=https%3A%2F%2Flocalhost%3A${server.port}&code=7KQ2M-9XWTD")!!
        val paired = pair(link, http)
        assertEquals("s3cret", paired.secret)

        Vault(context).write(paired)
        assertEquals(paired, Vault(context).read())

        val cab = Cab(paired, dir, http, { time })
        cab.load()
        cab.sync()
        assertEquals("1208", cab.state.value.self.truck?.unitNumber)
        assertTrue("$asked", cab.state.value.online)
        assertEquals("T-1", cab.state.value.trips.single().tripNumber)

        cab.act(Action.CheckCall("t", CheckCallCreate(status = "en_route", recordedAt = "$time")))
        // Another start of the app finds it on the disk.
        val later = Cab(paired, dir, http, { time })
        later.load()
        assertEquals(1, later.state.value.waiting)
        time = time.plusSeconds(60)
        later.sync()
        assertEquals("$asked", 1, sent.size)
        assertTrue(sent.single(), "en_route" in sent.single())
    }

    @Test
    fun drawsPagesOfAPdf() {
        dir.mkdirs()
        val file = File(dir, "permit.pdf")
        PdfDocument().run {
            repeat(2) { n ->
                val page = startPage(PdfDocument.PageInfo.Builder(612, 792, n + 1).create())
                page.canvas.drawRect(100f, 100f, 500f, 700f, Paint().apply { color = Color.BLUE })
                finishPage(page)
            }
            file.outputStream().use(::writeTo)
            close()
        }
        val pages = sheets(file)
        assertEquals(2, pages.size)
        val picture = draw(pages[1]).getOrThrow()
        assertEquals(Color.BLUE, picture.getPixel(picture.width / 2, picture.height / 2))
        assertEquals(Color.WHITE, picture.getPixel(5, 5))
    }

    private val trip get() = Trip(
        id = "t", tripNumber = "T-1", status = "in_transit", truck = null, drivers = emptyList(), trailers = emptyList(),
        previousTripId = null, loadedMiles = null, deadheadMiles = null, loadedMilesSource = null, deadheadMilesSource = null,
        notes = null, stops = emptyList(), dispatch = null, startedAt = null, deliveredAt = null, unscheduledStops = 0,
        planVersion = null, trailersFollowTruck = true, completion = null, cancellation = null, createdBy = "u",
        createdAt = "2026-12-23T00:00:00Z", updatedAt = "2026-12-23T00:00:00Z",
    )
}
