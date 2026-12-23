package org.olliefms.cab.manager

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.UserManager

class Admin : DeviceAdminReceiver()

/** Applies what docs/managed-tablets.md asks of a company's device manager. Its result says what Android made of each. */
class Apply : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val policy = context.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(context, Admin::class.java)
        val done = mutableListOf<String>()
        for (permission in permissions()) {
            val granted = policy.setPermissionGrantState(admin, CAB, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
            done += "${permission.substringAfterLast('.')}=$granted"
        }
        // Android 16 applies this a moment later, so asking for it back here says no. The test tries to uninstall instead.
        policy.setUninstallBlocked(admin, CAB, true)
        if (Build.VERSION.SDK_INT >= 30) {
            policy.setUserControlDisabledPackages(admin, listOf(CAB))
            done += "userControlDisabled=${CAB in policy.getUserControlDisabledPackages(admin)}"
            policy.setLocationEnabled(admin, true)
        }
        listOf(UserManager.DISALLOW_FACTORY_RESET, UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_CONFIG_LOCATION)
            .forEach { policy.addUserRestriction(admin, it) }
        policy.setApplicationRestrictions(admin, CAB, Bundle().apply { putString("server", SERVER) })
        setResult(1, done.joinToString(" "), null)
    }

    // In this order: Android gives location all the time only to an app that has location.
    private fun permissions() = listOfNotNull(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        Manifest.permission.CAMERA,
        Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 },
    )

    private companion object {
        const val CAB = "org.olliefms.cab"
        const val SERVER = "https://fms.example.com"
    }
}
