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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.FixCheck
import org.olliefms.cab.core.LocationPlan
import org.olliefms.cab.core.TabletChoices
import org.olliefms.cab.core.summary
import org.olliefms.sdk.Opt
import org.olliefms.sdk.models.TabletHealth
import org.olliefms.sdk.orNull

/**
 * Runs for as long as the tablet is on: follows the truck, sends its location
 * and what the driver did, and keeps the trip up to date, whatever app is in
 * front. Everything here runs on the main thread but the sending.
 */
class CabService : Service() {
    private val app get() = application as CabApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate get() = app.gate
    private var plan = LocationPlan()
    private val fixes = FixCheck()
    private var cab: Cab? = null

    private var offPowerSince: Duration? = null
    private val powered = MutableStateFlow(false)
    private val health = MutableStateFlow<TabletHealth?>(null)
    private var sensing: Duration? = null
    // The last one worth believing: a rough one must not keep an old place alive.
    private var lastFix: Duration? = null
    private var begun = false
    private var found = false
    private var awake: PowerManager.WakeLock? = null
    private val sending by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cab:sending").apply { setReferenceCounted(false) }
    }
    private var shown: Pair<String, String>? = null

    private val listener = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderDisabled(provider: String) = refresh()
        override fun onProviderEnabled(provider: String) = refresh()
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
        runs = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.running), NotificationManager.IMPORTANCE_LOW),
        )
        // Only Android can send this one, and it answers with how things stand now.
        registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::onPower)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        Restart.watch(this)
    }

    // Only once in the foreground: Android takes a service that stops before that for a crash.
    private fun begin() {
        if (begun) return
        begun = true
        scope.launch {
            app.cab.collectLatest { pairing ->
                cab = (pairing as? Pairing.Done)?.cab
                plan = LocationPlan()
                when (pairing) {
                    is Pairing.Done -> follow(pairing.cab)
                    Pairing.None -> stopSelf()
                    Pairing.Loading, Pairing.Stuck -> Unit
                }
            }
        }
        scope.launch { app.onScreen.collect { sense() } }
        // While this gets location, the waking that would start it again stays ahead.
        scope.launch {
            while (true) {
                if (sees) Restart.watch(this@CabService, following = true)
                delay(60.seconds)
            }
        }
        scope.launch {
            while (true) {
                refresh()
                // The charger's grace runs out, and the company's choices change.
                sense()
                delay(5.seconds)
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
            sees = false
            askToOpen(this)
            stopSelf()
            return START_NOT_STICKY
        }
        // Allowed only while the app is in use, a service started from behind other apps runs but gets no location.
        if (allowed(this) && (sees || app.onScreen.value || always(this))) {
            seen()
        } else {
            sees = false
            // Without an intent Android itself brought the service back, and lets it see what it saw before.
            // The first location shows it. Otherwise Restart's next turn asks.
            if (intent != null) askToOpen(this)
        }
        // The permission may have changed since the last start.
        sensing = null
        sense()
        begin()
        return START_STICKY
    }

    // What the screens show, from what is known this moment.
    private fun refresh() {
        val now = running()
        val driving = gate.tick(now)
        app.driven(driving)
        val on = allowed(this) && LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))
        val fresh = lastFix?.let { now - it < maxOf(90.seconds, (sensing ?: Duration.ZERO) * 3) } == true
        app.truck.update {
            val seen = it.copy(driving = driving, lost = gate.lost(now), on = on, located = on && fresh, paused = paused())
            if (seen.located) seen else seen.copy(lat = null, lng = null)
        }
    }

    private suspend fun follow(cab: Cab): Unit = coroutineScope {
        // Once it has settled: a loose plug in a shaking mount comes and goes many times a minute.
        launch {
            health.filterNotNull().collectLatest {
                delay(5.seconds)
                powered.value = it.onPower.orNull() == true
                cab.report(it)
            }
        }
        launch(Dispatchers.Default) { cab.run { app.onScreen.value } }
        launch(Dispatchers.Default) { cab.reporter.run() }
        // Held open only where the battery does not pay for it, or somebody is looking.
        launch(Dispatchers.Default) { combine(app.onScreen, powered) { seen, on -> seen || on }.distinctUntilChanged().collectLatest { if (it) cab.listen() } }
        cab.state.collect(::tell)
    }

    // Location

    private fun sense() {
        val every = LocationPlan.sense(offPowerFor(), app.onScreen.value, cab?.choices() ?: TabletChoices())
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

    private fun seen() {
        sees = true
        // At once: with the battery exemption just given, the waking set before it could come many minutes late.
        Restart.watch(this, following = true)
        getSystemService(NotificationManager::class.java).cancel(OPEN)
    }

    private fun onFix(fix: Location) {
        if (!found) Log.i("Cab", "Location arrives")
        found = true
        if (!sees) seen()
        val at = fix.elapsedRealtimeNanos.nanoseconds
        val driving = gate.fix(if (fix.hasSpeed()) fix.speed * MPH else null, at)
        // A fix from phone masts or Wi-Fi has neither, and carries the tablet's own clock.
        if (fix.hasSpeed() && fix.hasAltitude()) app.satelliteTime(fix.time, at.inWholeMilliseconds)
        val believed = fixes.believe(if (fix.hasAccuracy()) fix.accuracy.toDouble() else null, at)
        if (believed) {
            lastFix = at
            app.truck.update { it.copy(lat = fix.latitude, lng = fix.longitude) }
        }
        refresh()

        val cab = cab ?: return
        val keep = believed && plan.keep(at, driving, offPowerFor(), cab.choices())
        // Without points, such as when location pauses, the office still hears of the tablet now and then.
        val turn = cab.catchUp(if (keep) TURN else SLOW_TURN)
        // Android lets the tablet sleep again as soon as this returns, with nothing sent yet.
        if (keep || turn) sending.acquire(SEND_MILLIS)
        if (!keep) return
        Log.d("Cab", "Point kept")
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
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val full = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        health.value = TabletHealth(
            batteryPercent = Opt.of(if (level >= 0 && full > 0) (level * 100L / full).coerceIn(0, 100) else null),
            onPower = Opt.of(on),
            appVersion = BuildConfig.VERSION_NAME,
            osVersion = Opt.of("Android ${Build.VERSION.RELEASE}"),
        )
        sense()
    }

    private fun offPowerFor(): Duration? = offPowerSince?.let { running() - it }

    private fun running(): Duration = SystemClock.elapsedRealtime().milliseconds

    // The notification, which is all that shows of the app behind a GPS or ELD app

    private fun tell(state: CabState) {
        val next = summary(state, app.now())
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
        runs = false
        sees = false
        try {
            LocationManagerCompat.removeUpdates(getSystemService(LocationManager::class.java), listener)
        } catch (e: SecurityException) {
            Log.w("Cab", "Location was taken away", e)
        }
        unregisterReceiver(power)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        awake?.release()
        // Still locked if it was: nothing here now to say the truck has stopped.
        app.truck.value = Truck(driving = gate.driving, lost = gate.driving)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "location"
        private val TURN = java.time.Duration.ofMinutes(5)
        private val SLOW_TURN = java.time.Duration.ofMinutes(30)

        // The reporter gathers points for 30 seconds, and then they have to go.
        private const val SEND_MILLIS = 60_000L
        private const val NOTE = 1
        private const val OPEN = 2
        private const val OPEN_CHANNEL = "stopped"
        private const val CLOSED = 3
        private const val CLOSED_CHANNEL = "closed"
        private const val MPH = 2.2369363

        fun allowed(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Whether it runs, with or without the location. */
        @Volatile
        var runs = false
            private set

        /** Whether it runs and Android gives it the location. */
        @Volatile
        var sees = false
            private set

        // Before Android 11 a location service may see wherever it was started from.
        private fun always(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Says that nothing is sent until somebody opens the app, which a tap on it does. */
        private fun askToOpen(context: Context) =
            tapToOpen(context, OPEN, OPEN_CHANNEL, NotificationManager.IMPORTANCE_HIGH, R.string.stopped, R.string.open_to_send)

        /** Says that the app went off the screen by itself. Android lets no app come back there without a tap. */
        fun sayClosed(context: Context) =
            tapToOpen(context, CLOSED, CLOSED_CHANNEL, NotificationManager.IMPORTANCE_DEFAULT, R.string.closed, R.string.open_again)

        /** Somebody opened the app. */
        fun opened(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(CLOSED)

        private fun tapToOpen(context: Context, id: Int, channel: String, importance: Int, title: Int, text: Int) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(channel, context.getString(title), importance))
            manager.notify(
                id,
                NotificationCompat.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_truck)
                    .setContentTitle(context.getString(title))
                    .setContentText(context.getString(text))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                    .build(),
            )
        }

        /** Starts it, or does nothing where it may not run yet. Harmless when it already runs. */
        fun start(context: Context) {
            if (!(context.applicationContext as CabApp).mayBePaired()) return
            // While the app is open, it asks for this itself.
            if (!allowed(context)) return if ((context.applicationContext as CabApp).onScreen.value) Unit else askToOpen(context)
            try {
                ContextCompat.startForegroundService(context, Intent(context, CabService::class.java))
            } catch (e: RuntimeException) {
                // Android 12 and later refuse this from the background, unless the
                // battery exemption was given. Opening the app starts it.
                Log.w("Cab", "Location cannot start from here", e)
                if (!sees) askToOpen(context)
            }
        }
    }
}
