package org.olliefms.cab

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.LocationPlan
import org.olliefms.cab.core.MotionGate
import org.olliefms.cab.core.TabletChoices
import org.olliefms.cab.core.summary

/**
 * Runs for as long as the tablet is on: follows the truck, sends its location
 * and what the driver did, and keeps the trip up to date, whatever app is in
 * front. Everything here runs on the main thread but the sending.
 */
class CabService : Service() {
    private val app get() = application as CabApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = MotionGate()
    private var plan = LocationPlan()
    private var cab: Cab? = null

    private var offPowerSince: Duration? = null
    private var sensing: Duration? = null
    private var awake: PowerManager.WakeLock? = null
    private var shown: Pair<String, String>? = null

    private val listener = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderDisabled(provider: String) = app.truck.update { it.copy(located = false) }
        override fun onProviderEnabled(provider: String) = Unit
    }

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onPower(intent)
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            cab?.hurry()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.running), NotificationManager.IMPORTANCE_LOW),
        )
        // Only Android can send this one, and it answers with how things stand now.
        registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::onPower)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        Restart.watch(this)

        scope.launch {
            app.cab.collectLatest { pairing ->
                cab = (pairing as? Pairing.Done)?.cab
                plan = LocationPlan()
                when (pairing) {
                    is Pairing.Done -> follow(pairing.cab)
                    Pairing.None -> stopSelf()
                    Pairing.Loading -> Unit
                }
            }
        }
        scope.launch { app.onScreen.collect { sense() } }
        scope.launch {
            while (true) {
                delay(5.seconds)
                val driving = gate.tick(running())
                app.truck.update { it.copy(driving = driving, paused = paused()) }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTE, note(shown ?: (getString(R.string.app_name) to "")), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: RuntimeException) {
            // Location was taken away, or Android will not have it from here now.
            // The next waking, or the app being opened, tries again.
            Log.w("Cab", "Location cannot start", e)
            stopSelf()
            return START_NOT_STICKY
        }
        // The permission may have changed since the last start.
        sensing = null
        sense()
        return START_STICKY
    }

    private suspend fun follow(cab: Cab): Unit = coroutineScope {
        launch(Dispatchers.Default) { cab.run { app.onScreen.value } }
        launch(Dispatchers.Default) { cab.reporter.run() }
        cab.state.collect(::tell)
    }

    // Location

    private fun sense() {
        val every = LocationPlan.sense(offPowerSince == null, app.onScreen.value)
        if (every == sensing || !allowed(this)) return
        val manager = getSystemService(LocationManager::class.java)
        val provider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            LocationManager.GPS_PROVIDER in manager.allProviders -> LocationManager.GPS_PROVIDER
            else -> {
                Log.w("Cab", "This tablet has no GPS")
                return
            }
        }
        val request = LocationRequestCompat.Builder(every.inWholeMilliseconds)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(every.inWholeMilliseconds / 2)
            .build()
        try {
            LocationManagerCompat.requestLocationUpdates(manager, provider, request, listener, Looper.getMainLooper())
            sensing = every
        } catch (e: SecurityException) {
            Log.w("Cab", "Location is not allowed", e)
        }
    }

    private fun onFix(fix: Location) {
        val at = fix.elapsedRealtimeNanos.nanoseconds
        val driving = gate.fix(if (fix.hasSpeed()) fix.speed * MPH else null, at)
        app.truck.update { it.copy(driving = driving, located = true, paused = paused(), lat = fix.latitude, lng = fix.longitude) }

        val cab = cab ?: return
        // A guess from phone masts, a mile or more wide, would put the truck at stops it passed.
        if (fix.hasAccuracy() && fix.accuracy > ROUGH_METERS) return
        if (!plan.keep(at, driving, offPowerFor(), cab.choices())) return
        app.scope.launch {
            try {
                cab.reporter.record(
                    lat = fix.latitude,
                    lng = fix.longitude,
                    recordedAt = Instant.ofEpochMilli(fix.time),
                    accuracyMeters = if (fix.hasAccuracy()) fix.accuracy.toDouble() else null,
                    headingDegrees = if (fix.hasBearing()) fix.bearing.toDouble() else null,
                    speedMph = if (fix.hasSpeed()) fix.speed * MPH else null,
                )
            } catch (e: IOException) {
                Log.e("Cab", "A point could not be saved", e)
            } catch (e: IllegalArgumentException) {
                Log.w("Cab", "Not a position", e)
            }
        }
    }

    private fun Cab.choices(): TabletChoices = state.value.self.tablet

    private fun paused(): Boolean =
        cab?.choices()?.locationOffCharger == TabletChoices.PAUSED && (offPowerFor() ?: Duration.ZERO) >= LocationPlan.GRACE

    // Power

    // Held for as long as the tablet has power, and let go in onDestroy.
    @SuppressLint("Wakelock")
    private fun onPower(intent: Intent) {
        val on = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (on) offPowerSince = null else if (offPowerSince == null) offPowerSince = running()
        // On power the battery is no worry, and a sleeping processor would hold points back.
        if (on && awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cab:location").apply {
                setReferenceCounted(false)
                @Suppress("WakelockTimeout") acquire()
            }
        } else if (!on) {
            awake?.release()
            awake = null
        }
        sense()
    }

    private fun offPowerFor(): Duration? = offPowerSince?.let { running() - it }

    private fun running(): Duration = SystemClock.elapsedRealtime().milliseconds

    // The notification, which is all that shows of the app behind a GPS or ELD app

    private fun tell(state: CabState) {
        val next = summary(state, Instant.now())
        if (next == shown) return
        shown = next
        getSystemService(NotificationManager::class.java).notify(NOTE, note(next))
    }

    private fun note(text: Pair<String, String>): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_truck)
            .setContentTitle(text.first)
            .setContentText(text.second)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()

    override fun onDestroy() {
        try {
            LocationManagerCompat.removeUpdates(getSystemService(LocationManager::class.java), listener)
        } catch (e: SecurityException) {
            Log.w("Cab", "Location was taken away", e)
        }
        unregisterReceiver(power)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        awake?.release()
        app.truck.value = Truck()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "location"
        private const val NOTE = 1
        private const val MPH = 2.2369363
        private const val ROUGH_METERS = 500f

        fun allowed(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Starts it, or does nothing where it may not run yet. Harmless when it already runs. */
        fun start(context: Context) {
            if (!allowed(context)) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, CabService::class.java))
            } catch (e: RuntimeException) {
                // Android 12 and later refuse this from the background, unless the
                // battery exemption was given. Opening the app starts it.
                Log.w("Cab", "Location cannot start from here", e)
            }
        }
    }
}
