package org.olliefms.cab

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.util.Log

/**
 * Starts location again after a reboot, an update, or Android closing the app. Where it cannot, the driver is told to open the app.
 *
 * Android tells of an update once, and that is lost when the app is opened in the middle of it. So the running
 * service keeps putting off an alarm: whatever ends the service, the alarm then goes off.
 */
class Restart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, WATCH)) return
        if (!(context.applicationContext as CabApp).mayBePaired()) return
        // First, so that nothing that goes wrong below ends the watch.
        watch(context)
        if (!CabService.sees || !CabService.allowed(context)) {
            Log.i("Cab", "Starting location again: ${intent.action}")
            CabService.start(context)
        }
    }

    companion object {
        private const val WATCH = "org.olliefms.cab.WATCH"
        private const val SOON = 3 * 60_000L
        private const val EVERY = AlarmManager.INTERVAL_FIFTEEN_MINUTES

        /**
         * Puts off the waking that sees whether the service still runs, by 15 minutes, or by 3 for a service that
         * follows the truck on power. Only that one may keep putting it off: the waking also asks the driver to open the app.
         */
        @SuppressLint("MissingPermission") // The battery exemption stands in for it, and is asked about first.
        fun watch(context: Context, following: Boolean = false) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val at = SystemClock.elapsedRealtime() + if (following && powered(context)) SOON else EVERY
            // To the minute only with the battery exemption, which the app asks for. Else Android may take 10 more.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                try {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, waking(context, 0))
                } catch (_: SecurityException) {
                    // Taken away just now.
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, waking(context, 0))
                }
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, waking(context, 0))
            }
            // Behind it, one that repeats by itself: a waking can be lost as an update's message can.
            alarms.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + EVERY, EVERY, waking(context, 1))
        }

        private fun waking(context: Context, which: Int) = PendingIntent.getBroadcast(
            context, which, Intent(WATCH, null, context, Restart::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun powered(context: Context) =
            context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }
}
