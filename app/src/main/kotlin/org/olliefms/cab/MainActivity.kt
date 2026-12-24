package org.olliefms.cab

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.RestrictionsManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.CallStatus
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.core.PaperPage
import org.olliefms.cab.core.TripNow
import org.olliefms.cab.core.checkCall
import org.olliefms.cab.core.geo
import org.olliefms.cab.core.shut
import org.olliefms.cab.core.told
import org.olliefms.cab.ui.AboutScreen
import org.olliefms.cab.ui.Bar
import org.olliefms.cab.ui.CabTheme
import org.olliefms.cab.ui.Doing
import org.olliefms.cab.ui.DrivingScreen
import org.olliefms.cab.ui.Need
import org.olliefms.cab.ui.Notice
import org.olliefms.cab.ui.PairScreen
import org.olliefms.cab.ui.Press
import org.olliefms.cab.ui.Scanner
import org.olliefms.cab.ui.SetupScreen
import org.olliefms.cab.ui.StoppedScreen
import org.olliefms.cab.ui.Words
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.OllieException
import org.olliefms.sdk.models.TripStop

class MainActivity : ComponentActivity() {
    private val app get() = application as CabApp
    private val needs = mutableStateOf<List<Need>>(emptyList())
    private val later = mutableStateOf<Set<Need>>(emptySet())
    private val camera = mutableStateOf(false)
    private val about = mutableStateOf(false)
    // The server, where the company's device manager says which.
    private val managed = mutableStateOf("")

    @OptIn(ExperimentalCoroutinesApi::class)
    private val company by lazy {
        app.cab.flatMapLatest { (it as? Pairing.Done)?.cab?.state ?: flowOf(null) }.map { it?.self?.brand?.mainColor }.distinctUntilChanged()
    }

    private var askedAt = 0L
    private val asking = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        // Refused for good, Android answers by itself, faster than a person can: its settings page is the only way.
        // Any of them: with only the approximate place allowed, the exact one is still refused.
        val refused = answers.values.any { !it }
        if (refused && SystemClock.elapsedRealtime() - askedAt < NO_DIALOG && answers.keys.none(::shouldShowRequestPermissionRationale)) {
            show(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        look()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // No screensaver over the next stop, for as long as the app shows, beside another app too.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The pairing may be read only after the app is up, and pairing is done on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { app.cab.collect { if (it is Pairing.Done) CabService.start(this@MainActivity) } }
        }
        // Known already when the tablet is turned: no flash of another colour.
        val known = (app.cab.value as? Pairing.Done)?.cab?.state?.value?.self?.brand?.mainColor
        setContent {
            val main by company.collectAsStateWithLifecycle(known)
            CabTheme(day = !isSystemInDarkTheme(), main) {
                Root()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        look()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The tablet's own clock and battery, over the app's colours, turn light or dark with them.
        enableEdgeToEdge()
    }

    private fun has(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // What Android still has to be asked for, and the service started once it may run.
    private fun look() {
        camera.value = has(Manifest.permission.CAMERA)
        managed.value = getSystemService(RestrictionsManager::class.java).applicationRestrictions?.getString("server").orEmpty()
        needs.value = listOfNotNull(
            Need.LOCATION.takeUnless { CabService.allowed(this) },
            Need.ALWAYS.takeUnless { has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
            Need.NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS) },
            Need.BATTERY.takeUnless { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) },
        )
        if (app.cab.value is Pairing.Done) CabService.start(this)
    }

    @SuppressLint("BatteryLife")
    private fun allow(need: Need) {
        val permissions = when (need) {
            Need.LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            Need.ALWAYS -> arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            Need.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else return
            Need.BATTERY -> return show(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
        }
        ask(permissions)
    }

    private fun ask(permissions: Array<String>) {
        askedAt = SystemClock.elapsedRealtime()
        asking.launch(permissions)
    }

    private fun show(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w("Cab", "Nothing on this tablet opens $intent", e)
        }
    }

    @Composable
    private fun Root() {
        val pairing by app.cab.collectAsStateWithLifecycle()
        when (val now = pairing) {
            Pairing.Loading -> Unit
            Pairing.Stuck -> Stuck()
            Pairing.None -> Pairs()
            is Pairing.Done -> {
                val state by now.cab.state.collectAsStateWithLifecycle()
                val need = needs.value.firstOrNull { it !in later.value }
                val truck by app.truck.collectAsStateWithLifecycle()
                // Left open, it does not hide the stop once the truck gets there, or the truck just paired.
                LaunchedEffect(truck.driving) { about.value = false }
                when {
                    // First, so that nothing opens the keyboard on the road.
                    truck.driving -> Main(now.cab, state, truck)
                    state.removed -> Pairs()
                    about.value -> About()
                    need != null -> SetupScreen(need, { allow(need) }, { later.value += need })
                    else -> Main(now.cab, state, truck)
                }
            }
        }
    }

    @Composable
    private fun About() = AboutScreen({ show(Intent(Intent.ACTION_VIEW, it.toUri())) }) { about.value = false }

    @Composable
    private fun Stuck() {
        val long by produceState(false) {
            delay(60_000)
            value = true
        }
        Column(Modifier.fillMaxSize().padding(40.dp), Arrangement.spacedBy(24.dp)) {
            Words("Cannot read this tablet's pairing yet", 40, lines = 4)
            if (long) Press("Pair again", app::pairAgain, Modifier.fillMaxWidth(), 104.dp, 36)
        }
    }

    @Composable
    private fun Pairs() {
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        // The camera reads a code many times a second. One that failed is not sent again.
        var tried by remember { mutableStateOf<PairingLink?>(null) }
        val pair: (PairingLink) -> Unit = { link ->
            if (!busy) {
                busy = true
                problem = null
                // Not this screen's scope: the answer comes once, and turning the tablet must not lose it.
                val work = app.scope.async { app.pairWith(link) }
                work.invokeOnCompletion { e ->
                    if (e != null) logged(e)
                    runOnUiThread {
                        busy = false
                        problem = e?.let(::said)
                        // Unless the server knows the code to be bad, it may still do.
                        val answer = e as? OllieApiException
                        if (e is OllieException && answer?.status !in setOf(401, 404)) lifecycleScope.launch {
                            delay(answer?.retryAfterMillis ?: if (answer == null) 5_000 else 30_000)
                            tried = null
                        }
                    }
                }
            }
        }
        // In here, so that what was tried and what came of it are kept meanwhile.
        if (about.value) About() else PairScreen(
            busy, problem,
            if (camera.value) { modifier ->
                Scanner(modifier) { text ->
                    val link = PairingLink.parse(text)
                    if (link == null) {
                        if (!busy) problem = "Not a pairing code"
                    } else if (link != tried && !busy) {
                        tried = link
                        pair(link)
                    }
                }
            } else null,
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) ({ ask(arrayOf(Manifest.permission.CAMERA)) }) else null,
            managed.value,
            { about.value = true },
            pair,
        )
    }

    private fun said(e: Throwable): String = when {
        e is OllieApiException && e.status == 401 -> "Wrong or expired code"
        // A demo company's code can be used up for the day.
        e is OllieApiException && e.status == 429 ->
            if ((e.retryAfterMillis ?: 0) > 15 * 60_000) "Too many tries. Try again tomorrow." else "Too many tries. Wait a few minutes."
        e is OllieApiException && e.status == 404 -> "This server cannot pair tablets yet"
        e is OllieException -> e.shut() ?: "No answer from the server"
        else -> "Pairing failed"
    }

    // Without the messages: one about an answer that cannot be read may quote the secret in it.
    // Each cause by itself, since Android cuts a long entry short.
    private fun logged(e: Throwable) = generateSequence(e) { it.cause }.take(5).forEachIndexed { i, cause ->
        val answer = (cause as? OllieApiException)?.let { " ${it.status} ${it.code}" }.orEmpty()
        val at = cause.stackTrace.take(25).joinToString("") { "\n    at $it" }
        Log.e("Cab", "${if (i == 0) "Pairing failed" else "Caused by"}: ${cause.javaClass.name}$answer$at")
    }

    @Composable
    private fun Main(cab: Cab, state: CabState, truck: Truck) {
        val now by produceState(app.now()) {
            while (true) {
                value = app.now()
                delay(1_000L * (60 - value.epochSecond % 60))
            }
        }
        // What was just done, with its key while it can be undone.
        var done by remember { mutableStateOf<Pair<String?, String>?>(null) }
        LaunchedEffect(done) {
            if (done != null) {
                delay(8_000)
                done = null
            }
        }
        val doing = remember(cab) {
            object : Doing {
                override fun act(action: Action, said: String) {
                    // Not this screen's scope: closing the app just after pressing must not lose it.
                    val work = app.scope.async {
                        try {
                            cab.act(action)
                        } catch (e: IOException) {
                            Log.e("Cab", "An action could not be saved", e)
                            throw e
                        }
                    }
                    // Said only once it is on the disk.
                    lifecycleScope.launch {
                        done = try {
                            work.await() to said
                        } catch (_: IOException) {
                            null to "Not saved. The tablet's storage may be full."
                        }
                    }
                }

                override fun checkCall(now: TripNow, status: CallStatus, reason: String?, eta: Instant?) {
                    val at = app.truck.value
                    act(checkCall(now, status, reason, eta, app.now(), at.lat, at.lng), "Check call saved")
                }

                override fun now(): Instant = app.now()

                override suspend fun findTrailers(unit: String) = cab.findTrailers(unit)

                override fun paper(page: PaperPage) = cab.paper(page)

                override fun navigate(stop: TripStop) = map(stop.geo())

                override fun map(geo: String) {
                    show(Intent(Intent.ACTION_VIEW, geo.toUri()))
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            Bar(state, truck, now, if (truck.driving) null else ({ about.value = true }))
            if (truck.driving) {
                DrivingScreen(state, now, if (truck.lost) app::parked else null)
            }
            else {
                val refused = state.refused
                val last = done
                val notice: (@Composable () -> Unit)? = when {
                    last != null -> ({ Notice(last.second, if (last.first == null) "OK" else "Undo", {
                        done = null
                        last.first?.let { key -> lifecycleScope.launch { if (!cab.undo(key)) done = null to "Already sent" } }
                    }) })
                    // After what was just done, which is gone in seconds.
                    refused != null -> ({ Notice(state.told(refused), "OK", { lifecycleScope.launch { cab.dismiss(refused) } }) })
                    else -> null
                }
                StoppedScreen(state, now, doing, notice)
            }
        }
    }

    private companion object {
        /** Milliseconds: nobody reads and answers a question faster. */
        const val NO_DIALOG = 600
    }
}
