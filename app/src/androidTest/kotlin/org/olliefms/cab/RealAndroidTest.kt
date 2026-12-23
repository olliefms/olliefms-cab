package org.olliefms.cab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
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
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.core.pair

/** What only a real Android can tell: that the tablet pairs, keeps its secret and reads its truck there. */
@RunWith(AndroidJUnit4::class)
class RealAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val asked = CopyOnWriteArrayList<String>()
    private val own = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val server = MockWebServer().apply {
        useHttps(HandshakeCertificates.Builder().heldCertificate(own).build().sslSocketFactory(), false)
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                asked += "${request.method} $path"
                return when (path) {
                    "/v1/devices/pair" -> json("""{"device":{"id":"dev","name":"Cab 1208"},"truck":{"id":"tr","unitNumber":"1208"},"secret":"s3cret"}""")
                    "/v1/devices/dev/unlock" -> json("""{"token":"olldv_x","expiresAt":"2099-01-01T00:00:00Z"}""")
                    "/v1/me" -> json("""{"id":"p","kind":"device","truck":{"id":"tr","unitNumber":"1208"},"roster":[],"tablet":{}}""")
                    "/v1/trips" -> json("""{"items":[],"nextCursor":null}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        start()
    }
    private val http = HandshakeCertificates.Builder().addTrustedCertificate(own.certificate).build()
        .let { OkHttpClient.Builder().sslSocketFactory(it.sslSocketFactory(), it.trustManager).build() }
    private val dir = File(context.cacheDir, "real-android-test")

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @After
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
        File(context.noBackupFilesDir, "paired").delete()
    }

    @Test
    fun pairsKeepsItsSecretAndReadsItsTruck() = runBlocking {
        val link = PairingLink.parse("olliefms-cab://pair?server=https%3A%2F%2Flocalhost%3A${server.port}&code=7KQ2M-9XWTD")!!
        val paired = pair(link, http)
        assertEquals("s3cret", paired.secret)

        Vault(context).write(paired)
        assertEquals(paired, Vault(context).read())

        val cab = Cab(paired, dir, http)
        cab.load()
        cab.sync()
        assertEquals("1208", cab.state.value.self.truck?.unitNumber)
        assertTrue("$asked", cab.state.value.online && "GET /v1/trips" in asked)
    }
}
