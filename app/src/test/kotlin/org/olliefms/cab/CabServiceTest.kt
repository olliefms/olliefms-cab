package org.olliefms.cab

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.file.Files
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.olliefms.cab.core.Cab
import org.olliefms.cab.core.PairedTablet
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

@RunWith(AndroidJUnit4::class)
@Config(sdk = [29, 36])
class CabServiceTest {
    private val app = ApplicationProvider.getApplicationContext<CabApp>()
    private val started = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    private val gps = app.getSystemService(LocationManager::class.java)

    // A port nothing listens on: the tablet has no signal.
    private val cab = Cab(PairedTablet("http://127.0.0.1:9", "dev", "Cab", "s"), Files.createTempDirectory("svc").toFile(), OkHttpClient())

    @Before
    fun power() {
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, 1))
    }

    private fun drive(mph: Double, lat: Double) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(15))
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER).first { it in gps.allProviders }
        shadowOf(gps).simulateLocation(
            Location(provider).apply {
                latitude = lat
                longitude = -90.0
                accuracy = 5f
                speed = (mph / 2.2369363).toFloat()
                time = started + SystemClock.elapsedRealtime()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            },
        )
        ShadowLooper.runUiThreadTasks()
    }

    @Test
    fun `follows the truck and keeps its points without signal`() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        app.use(cab)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        ShadowLooper.runUiThreadTasks()
        val note: Notification = shadowOf(service.get()).lastForegroundNotification
        assertNotNull(note)
        drive(60.0, 35.0)
        drive(60.0, 35.01)
        assertTrue(app.truck.value.driving && app.truck.value.located)
        withTimeout(10_000) { while (cab.reporter.status.value.queued < 2) delay(50) }
        assertEquals(2, cab.reporter.status.value.queued)
        service.destroy()
        // Stopping the service does not unlock the screen of a moving truck.
        assertTrue(!app.truck.value.located && app.truck.value.driving)
        app.parked()
        assertFalse(app.truck.value.driving)
    }

    @Test
    fun `opening the app starts it, even when the pairing is read later`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertEquals(null, shadowOf(app).nextStartedService)
        app.use(cab)
        ShadowLooper.runUiThreadTasks()
        assertEquals(CabService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        screen.destroy()
    }

    private fun after(seconds: Long) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))
        ShadowLooper.runUiThreadTasks()
    }

    @Test
    fun `a process that nothing came to starts location by itself`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.use(cab)
        ShadowLooper.runUiThreadTasks()
        after(4)
        assertEquals(null, shadowOf(app).nextStartedService)
        after(2)
        assertEquals(CabService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }

    @Test
    fun `ended on screen, it says so until it is opened`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        app.use(cab)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        val kept = app.getSharedPreferences("truck", Context.MODE_PRIVATE)
        fun again() {
            app.onCreate()
            ShadowLooper.runUiThreadTasks()
            after(6)
            after(6)
        }
        // Closed by a person, long before.
        kept.edit().putBoolean("open", false).putLong("left", 1).commit()
        again()
        assertEquals(null, notes.getNotification(3))
        kept.edit().putBoolean("open", true).commit()
        again()
        assertEquals("OllieFMS Cab closed", notes.getNotification(3).extras.getString(Notification.EXTRA_TITLE))
        CabService.opened(app)
        assertEquals(null, notes.getNotification(3))
        // Said once.
        again()
        assertEquals(null, notes.getNotification(3))
        // Opened and left again before that: the driver closed it.
        kept.edit().putBoolean("open", true).commit()
        app.onCreate()
        ShadowLooper.runUiThreadTasks()
        app.shown()
        assertTrue(app.onScreen.value && kept.getBoolean("open", false))
        app.hidden()
        after(6)
        after(6)
        assertFalse(app.onScreen.value || kept.getBoolean("open", false))
        assertEquals(null, notes.getNotification(3))
        service.destroy()
    }

    @Test
    fun `ended just as an update covered it, or behind a dark screen, it says so too`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        app.use(cab)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        val kept = app.getSharedPreferences("truck", Context.MODE_PRIVATE)
        fun again() {
            app.onCreate()
            ShadowLooper.runUiThreadTasks()
            after(6)
            after(6)
        }
        // Covered by the update a moment before it ended the app.
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).lastUpdateTime = 1_000_500
        kept.edit().putLong("left", 1_000_000).commit()
        again()
        assertNotNull(notes.getNotification(3))
        app.shown()
        assertEquals(null, notes.getNotification(3))
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        app.hidden()
        assertTrue(!app.onScreen.value && kept.getBoolean("open", false))
        service.destroy()
    }

    @Test
    fun `without a pairing it is never started`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        Restart().onReceive(app as Context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(null, shadowOf(app).nextStartedService)
    }

    @Test
    fun `does nothing without leave to use location`() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        Restart().onReceive(app as Context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(null, shadowOf(app).nextStartedService)
    }

    @Test
    @Config(sdk = [36])
    fun `started behind other apps without location all the time, it asks to be opened`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.use(cab)
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        assertFalse(CabService.sees)
        assertEquals("Location stopped", notes.getNotification(2).extras.getString(Notification.EXTRA_TITLE))
        // Opened, it sees, and goes on seeing once another app is in front.
        app.onScreen.value = true
        service.startCommand(0, 2)
        app.onScreen.value = false
        service.startCommand(0, 3)
        assertTrue(CabService.sees)
        assertEquals(null, notes.getNotification(2))
        service.destroy()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val always = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        assertTrue(CabService.sees)
        always.destroy()
        assertFalse(CabService.sees)
    }

    @Test
    fun `without precise location it asks to be opened, whatever else is allowed`() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        app.use(cab)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        assertFalse(CabService.sees)
        assertNotNull(shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(2))
        service.destroy()
    }

    @Test
    @Config(sdk = [36])
    fun `brought back by Android, it asks nothing and the first location settles it`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.use(cab)
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        val service = Robolectric.buildService(CabService::class.java).create()
        service.get().onStartCommand(null, 0, 1)
        ShadowLooper.runUiThreadTasks()
        // The look after 5 seconds leaves it alone.
        after(6)
        assertEquals(null, shadowOf(app).nextStartedService)
        assertEquals(null, notes.getNotification(2))
        assertFalse(CabService.sees)
        drive(0.0, 35.0)
        assertTrue(CabService.sees)
        service.destroy()
    }

    @Test
    fun `a reboot starts it, a stranger's broadcast does not`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.use(cab)
        Restart().onReceive(app as Context, Intent("something.else"))
        assertEquals(null, shadowOf(app).nextStartedService)
        Restart().onReceive(app as Context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(CabService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }

    @Test
    fun `wakings stand ready to start it again, sooner on power`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.use(cab)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        fun minutes() = alarms.scheduledAlarms.map { (it.triggerAtMs - SystemClock.elapsedRealtime()) / 60_000 }.sorted()
        Restart().onReceive(app as Context, Intent(Intent.ACTION_BOOT_COMPLETED))
        // Not sooner: each waking may ask the driver to open the app.
        assertEquals(listOf(15L, 15L), minutes())
        Restart.watch(app, following = true)
        assertEquals(listOf(3L, 15L), minutes())
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, 0))
        Restart.watch(app, following = true)
        assertEquals(listOf(15L, 15L), minutes())
    }

    @Test
    @Config(sdk = [36])
    fun `a service without location lets the waking come, which asks again`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        app.use(cab)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        ShadowLooper.runUiThreadTasks()
        assertFalse(CabService.sees)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val at = alarms.scheduledAlarms.minOf { it.triggerAtMs }
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.MINUTES)
        assertEquals(at, alarms.scheduledAlarms.minOf { it.triggerAtMs })
        service.destroy()
    }

    @Test
    @Config(sdk = [36])
    fun `once the battery exemption is given, opening the app makes the waking exact`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, 1))
        app.use(cab)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        fun exact() = alarms.scheduledAlarms.minBy { it.triggerAtMs }.windowLengthMs == 0L
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val service = Robolectric.buildService(CabService::class.java).create().startCommand(0, 1)
        try {
            ShadowLooper.runUiThreadTasks()
            assertFalse(exact())
            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            service.startCommand(0, 2)
            assertTrue(exact())
        } finally {
            service.destroy()
        }
    }
}
