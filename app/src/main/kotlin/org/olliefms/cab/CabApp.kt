package org.olliefms.cab

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.PairedTablet
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.core.pair

/** What the location service sees, for the screens. */
data class Truck(
    val driving: Boolean = false,
    /** Location is running, rather than off, blocked or not started. */
    val located: Boolean = false,
    /** Paused by the company's choice, off the charger. */
    val paused: Boolean = false,
    val lat: Double? = null,
    val lng: Double? = null,
)

class CabApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", "OllieFMS-Cab/${BuildConfig.VERSION_NAME}").build())
            }
            .build()
    }

    private val vault by lazy { Vault(this) }
    private val pairing = MutableStateFlow<Pairing>(Pairing.Loading)
    val cab: StateFlow<Pairing> = pairing.asStateFlow()

    /** Set by [CabService] alone. */
    val truck = MutableStateFlow(Truck())

    /** Whether the app can be seen, in part of the screen or all of it. */
    val onScreen = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                onScreen.value = true
                (pairing.value as? Pairing.Done)?.cab?.hurry()
            }

            override fun onStop(owner: LifecycleOwner) {
                onScreen.value = false
            }
        })
        scope.launch(Dispatchers.IO) {
            val paired = vault.read()
            pairing.value = if (paired == null) Pairing.None else Pairing.Done(open(paired))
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

    @VisibleForTesting
    internal fun use(cab: Cab) {
        pairing.value = Pairing.Done(cab)
    }

    private suspend fun open(paired: PairedTablet): Cab {
        require(DEVICE_ID.matches(paired.deviceId)) { "Not a device id" }
        return Cab(paired, File(filesDir, "tablets/${paired.deviceId}"), http).also { it.load() }
    }

    private companion object {
        val DEVICE_ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}

sealed interface Pairing {
    data object Loading : Pairing
    data object None : Pairing
    data class Done(val cab: Cab) : Pairing
}
