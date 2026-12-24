package org.olliefms.cab

import android.app.Application
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.MotionGate
import org.olliefms.cab.core.PairedTablet
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.core.pair

/** What the location service sees, for the screens. */
data class Truck(
    val driving: Boolean = false,
    /** Taken as driving, with no speed from the GPS for minutes: the driver may say it is parked. */
    val lost: Boolean = false,
    /** Where the truck is is known now. */
    val located: Boolean = false,
    /** Location is allowed and switched on, whether or not the GPS has found the truck. */
    val on: Boolean = false,
    /** Paused by the company's choice, off the charger. */
    val paused: Boolean = false,
    val lat: Double? = null,
    val lng: Double? = null,
)

class CabApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().postQuantum().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", "OllieFMS-Cab/${BuildConfig.VERSION_NAME}").build())
            }
            .build()
    }

    private val vault by lazy { Vault(this) }
    private val pairing = MutableStateFlow<Pairing>(Pairing.Loading)
    val cab: StateFlow<Pairing> = pairing.asStateFlow()

    private val kept by lazy { getSharedPreferences("truck", MODE_PRIVATE) }

    /** Used on the main thread alone. */
    val gate by lazy { MotionGate(kept.getBoolean(DRIVING, false)) }

    /** Set by [CabService], and by [parked]. */
    val truck by lazy { MutableStateFlow(Truck(driving = gate.driving, lost = gate.driving)) }

    // The satellites' time when this tablet had been running for so many milliseconds.
    @Volatile private var satellites: Pair<Long, Long>? = null

    fun satelliteTime(millis: Long, running: Long) {
        satellites = millis to running
    }

    /** The time: the tablet's own, unless the satellites say that is more than a minute off. */
    fun now(): Instant {
        val own = Instant.now()
        val told = satellites?.let { (time, running) -> Instant.ofEpochMilli(time + SystemClock.elapsedRealtime() - running) }
        return if (told != null && Duration.between(own, told).abs() > CLOCK_OFF) told else own
    }

    /** Keeps whether the truck is driven, for a restart. */
    fun driven(driving: Boolean) {
        if (kept.getBoolean(DRIVING, false) != driving) kept.edit { putBoolean(DRIVING, driving) }
    }

    /** The driver says so, with the GPS lost. */
    fun parked() {
        gate.park()
        driven(false)
        truck.update { it.copy(driving = false, lost = false) }
    }

    /** False only when it is certain that no truck has been paired. */
    fun mayBePaired(): Boolean = pairing.value is Pairing.Done || vault.exists()

    /** Whether the app can be seen, in part of the screen or all of it. */
    val onScreen = MutableStateFlow(false)

    // Whether this process has been on screen.
    private var opened = false

    // Whether the last process ended with the app on screen. An update covers the screen a moment before it ends the app.
    private fun leftOpen(): Boolean {
        if (kept.getBoolean(OPEN, false)) return true
        val left = kept.getLong(LEFT, 0)
        return left > 0 && packageManager.getPackageInfo(packageName, 0).lastUpdateTime - left in 0..UPDATING
    }

    /**
     * Whatever this process was started for may never come: an update can end the screen it was meant for, and lose the
     * message that would start location again. Soon, as Android stops a process that has nothing to do.
     */
    private suspend fun comeBack(leftOpen: Boolean) {
        delay(5_000)
        if (!mayBePaired()) return
        // One that runs and still waits for its first location is left to it.
        if (!CabService.runs) {
            Log.i("Cab", "Starting location again: nothing else did")
            CabService.start(this)
        }
        if (!leftOpen) return
        // Until then the driver is asked to open it for the location, if for anything.
        do delay(5_000) while (!CabService.sees && !opened)
        if (opened) return
        kept.edit { putBoolean(OPEN, false).remove(LEFT) }
        CabService.sayClosed(this)
    }

    @VisibleForTesting
    internal fun shown() {
        onScreen.value = true
        opened = true
        kept.edit { putBoolean(OPEN, true) }
        CabService.opened(this)
        (pairing.value as? Pairing.Done)?.cab?.hurry()
    }

    @VisibleForTesting
    internal fun hidden() {
        onScreen.value = false
        // Behind a dark screen it is still the app that the driver left open.
        if (getSystemService(PowerManager::class.java).isInteractive) {
            kept.edit { putBoolean(OPEN, false).putLong(LEFT, System.currentTimeMillis()) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val leftOpen = leftOpen()
        scope.launch(Dispatchers.Main) { comeBack(leftOpen) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = shown()

            override fun onStop(owner: LifecycleOwner) = hidden()
        })
        scope.launch(Dispatchers.IO) {
            var wait = 1_000L
            while (true) {
                try {
                    val paired = vault.read()
                    val next = if (paired == null) Pairing.None else Pairing.Done(open(paired))
                    // Paired anew in the meantime, that one stands.
                    pairing.compareAndSet(Pairing.Loading, next) || pairing.compareAndSet(Pairing.Stuck, next)
                    return@launch
                } catch (e: GeneralSecurityException) {
                    // The Keystore can fail for a while, as just after a start. It must not cost the pairing.
                    Log.w("Cab", "The saved pairing cannot be read yet", e)
                } catch (e: IOException) {
                    Log.w("Cab", "The saved pairing cannot be read yet", e)
                } catch (e: ProviderException) {
                    Log.w("Cab", "The Keystore does not answer yet", e)
                } catch (e: IllegalStateException) {
                    Log.w("Cab", "The Keystore does not answer yet", e)
                }
                pairing.compareAndSet(Pairing.Loading, Pairing.Stuck)
                delay(wait)
                wait = (wait * 2).coerceAtMost(60_000)
            }
        }
    }

    /** Trades the office's code for this tablet's sign-in and starts as that truck's tablet. */
    suspend fun pairWith(link: PairingLink) {
        val paired = pair(link, http)
        withContext(Dispatchers.IO) {
            vault.write(paired)
            pairing.value = Pairing.Done(open(paired))
            // The last truck's points and actions are not this one's.
            File(filesDir, "tablets").listFiles()?.filter { it.name != paired.deviceId }?.forEach { it.deleteRecursively() }
        }
        CabService.start(this)
    }

    /** Gives up on a pairing that cannot be read. It stays saved until a new one takes its place. */
    fun pairAgain() {
        pairing.compareAndSet(Pairing.Stuck, Pairing.None)
    }

    @VisibleForTesting
    internal fun use(cab: Cab) {
        pairing.value = Pairing.Done(cab)
    }

    private suspend fun open(paired: PairedTablet): Cab {
        require(DEVICE_ID.matches(paired.deviceId)) { "Not a device id" }
        return Cab(paired, File(filesDir, "tablets/${paired.deviceId}"), http).also { it.load() }
    }

    private companion object {
        const val DRIVING = "driving"
        const val OPEN = "open"
        const val LEFT = "left"
        const val UPDATING = 15_000L
        val CLOCK_OFF: Duration = Duration.ofMinutes(1)
        val DEVICE_ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}

sealed interface Pairing {
    data object Loading : Pairing

    /** There is a pairing, which cannot be read just now. */
    data object Stuck : Pairing
    data object None : Pairing
    data class Done(val cab: Cab) : Pairing
}
