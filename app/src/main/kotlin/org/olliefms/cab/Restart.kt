package org.olliefms.cab

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Starts location again after a reboot, an update, or Android closing the app. Where it cannot, the driver is told to open the app. */
class Restart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, WATCH)) return
        if (!(context.applicationContext as CabApp).mayBePaired()) return
        if (!CabService.sees || !CabService.allowed(context)) CabService.start(context)
        watch(context)
    }

    companion object {
        private const val WATCH = "org.olliefms.cab.WATCH"
        private const val EVERY = 15 * 60_000L

        /** Asks to be woken in a while, to see that the service still runs. Each waking asks for the next. */
        fun watch(context: Context) {
            val again = PendingIntent.getBroadcast(
                context, 0, Intent(WATCH, null, context, Restart::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            context.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + EVERY, again)
        }
    }
}
