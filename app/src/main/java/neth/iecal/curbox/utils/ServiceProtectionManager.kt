package neth.iecal.curbox.utils

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.receivers.AdminReceiver
import neth.iecal.curbox.services.AppBlockerService

/**
 * The brain behind the Service Protection screen and the watchdog. It checks how well protected the
 * service is and repairs the things an OEM battery manager tends to break: it turns the
 * accessibility service back on through its own secure settings access (granted once from a
 * computer), Shizuku or the Commitment Lock app, and with Shizuku
 * also keeps the app out of doze and background limits. The Play Store build does neither through
 * Shizuku, see `BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL`.
 *
 * Nothing here can make the app truly un killable. A force stop still wins. The goal is only to make
 * the service hard to kill and fast to bring back.
 */
object ServiceProtectionManager {

    private const val TAG = "ServiceProtection"
    private const val RESTART_GAP_MS = 1_000L

    fun isAppBlockerEnabled(context: Context): Boolean =
        PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)

    /**
     * True only while Android has the service connected. After the system kills it, Android can
     * mark it as crashed and leave it unbound, yet it still shows as on in settings.
     */
    fun isAppBlockerRunning(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val wanted = ComponentName(context, AppBlockerService::class.java)
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                val service = info.resolveInfo?.serviceInfo ?: return@any false
                service.packageName == wanted.packageName && service.name == wanted.className
            }
    }

    private fun canWriteSecureSettings(context: Context): Boolean =
        BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS &&
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Brings back a service that is on in settings but not running, by switching it off and on,
     * which is the only thing that clears Android's crashed mark. Uses the app's own secure settings
     * access when granted, otherwise Shizuku. Returns false when neither is available.
     */
    suspend fun restartStuckAppBlocker(context: Context): Boolean {
        if (!isAppBlockerEnabled(context) || isAppBlockerRunning(context)) return false
        val component = ComponentName(context, AppBlockerService::class.java).flattenToString()
        val others = enabledAccessibilityServices(context).filter { it != component }
        val without = others.joinToString(":")
        val with = (others + component).joinToString(":")
        return when {
            canWriteSecureSettings(context) -> {
                val resolver = context.contentResolver
                Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, without)
                delay(RESTART_GAP_MS)
                Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, with)
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.i(TAG, "Restarted stuck accessibility service")
                true
            }
            canHealThroughShizuku() -> {
                runShell(
                    "settings put secure enabled_accessibility_services '$without'; sleep 1; " +
                        "settings put secure enabled_accessibility_services '$with'; " +
                        "settings put secure accessibility_enabled 1"
                )
                Log.i(TAG, "Restarted stuck accessibility service via Shizuku")
                true
            }
            else -> false
        }
    }

    private fun enabledAccessibilityServices(context: Context): List<String> {
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        if (current.isNullOrEmpty()) return emptyList()
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(current)
        return splitter.toList()
    }

    /**
     * The app's own secure settings access, Shizuku or the Commitment Lock app can silently turn the
     * service back on, so any of them allows self healing.
     */
    fun canSelfHeal(context: Context): Boolean =
        canHealThroughPermission(context) || canHealThroughShizuku() || AntiUninstallBridge.canWriteSettings(context)

    /** Unlike Shizuku, a permission granted once from a computer still works after a restart. */
    fun canHealThroughPermission(context: Context): Boolean =
        BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL && canWriteSecureSettings(context)

    fun hasShizuku(): Boolean =
        PermissionUtils.isShizukuAvailable() && PermissionUtils.hasShizukuPermission()

    private fun canHealThroughShizuku(): Boolean = BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL && hasShizuku()

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Intent that lets the user drop battery optimization for the app. When we hold the
     * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission (full and fdroid flavors) we can show the one
     * tap allow dialog. The playstore flavor ships without that permission, so we open the battery
     * optimization list instead, which needs no permission.
     */
    fun ignoreBatteryOptimizationsIntent(context: Context): Intent =
        if (canRequestIgnoreBatteryOptimizations(context)) {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }

    /** True only when the permission is declared in the merged manifest (install time grant). */
    fun canRequestIgnoreBatteryOptimizations(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Checks the service and, if it is off and Shizuku or the anti uninstall app can help, turns it
     * back on. With Shizuku it always re applies the doze and background exemptions so they survive
     * system house keeping.
     *
     * Safe to call from anywhere. The repair itself runs on another thread.
     */
    fun healNow(context: Context) {
        try {
            if (!canSelfHeal(context)) return
            reinforceBackgroundExecution(context)
            if (!isAppBlockerEnabled(context)) {
                reEnableAccessibilityServices(context)
            }
        } catch (e: Exception) {
            Log.e(TAG, "healNow failed", e)
        }
    }

    /** Adds the Curbox accessibility service back into the secure settings list. */
    fun reEnableAccessibilityServices(context: Context) {
        if (canHealThroughPermission(context)) {
            val resolver = context.contentResolver
            Settings.Secure.putString(
                resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, servicesWithAppBlocker(context)
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "Re enabled accessibility service through secure settings")
            return
        }
        if (!AntiUninstallBridge.canWriteSettings(context)) {
            if (canHealThroughShizuku()) reEnableThroughShizuku(context)
            return
        }
        val app = context.applicationContext
        // Waits for the anti uninstall app's answer, so it runs off the caller's thread.
        Thread {
            if (AntiUninstallBridge.turnOnAccessibility(app)) {
                Log.i(TAG, "Re enabled accessibility service via the anti uninstall app")
            } else if (canHealThroughShizuku()) {
                reEnableThroughShizuku(app)
            }
        }.start()
    }

    /** The enabled accessibility services as they are now, with Curbox's blocker added. */
    private fun servicesWithAppBlocker(context: Context): String {
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )

        val existing = linkedSetOf<String>()
        if (!current.isNullOrEmpty()) {
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(current)
            while (splitter.hasNext()) existing.add(splitter.next())
        }
        existing.add(ComponentName(context, AppBlockerService::class.java).flattenToString())
        return existing.joinToString(":")
    }

    private fun reEnableThroughShizuku(context: Context) {
        val merged = servicesWithAppBlocker(context)
        runShell(
            "settings put secure enabled_accessibility_services '$merged'; " +
                "settings put secure accessibility_enabled 1"
        )
        Log.i(TAG, "Re enabled accessibility service via Shizuku")
    }

    /** Keeps the app out of doze and lets it run freely in the background. Needs Shizuku. */
    fun reinforceBackgroundExecution(context: Context) {
        if (!canHealThroughShizuku()) return
        val pkg = context.packageName
        runShell(
            "dumpsys deviceidle whitelist +$pkg; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                "cmd appops set $pkg RUN_IN_BACKGROUND allow"
        )
    }

    /**
     * The strongest tier. Makes Curbox a device owner, which survives force stop and blocks uninstall
     * outright. Only works on a device with no added accounts and is hard to undo, so it stays behind
     * a clear warning in the UI. Needs Shizuku.
     */
    fun setDeviceOwner(context: Context) {
        if (!hasShizuku()) return
        val admin = ComponentName(context, AdminReceiver::class.java).flattenToString()
        runShell("dpm set-device-owner '$admin'")
    }

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    private fun adminComponent(context: Context) =
        ComponentName(context.applicationContext, AdminReceiver::class.java)

    fun isAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(adminComponent(context))
    }

    @Suppress("DEPRECATION")
    fun removeDeviceAdmin(context: Context) {
        if (!BuildConfig.SUPPORTS_ANTI_UNINSTALL) return
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isDeviceOwnerApp(context.packageName)) {
            dpm.clearDeviceOwnerApp(context.packageName)
        } else if (dpm.isAdminActive(adminComponent(context))) {
            dpm.removeActiveAdmin(adminComponent(context))
        }
    }

    /**
     * Older versions had a lock that made Curbox a device admin. The lock is now the Commitment Lock
     * app, so give that admin back. Device ownership stays, since the user set it up on
     * the service protection screen and removes it there.
     */
    fun releaseOldLock(context: Context) {
        if (!BuildConfig.SUPPORTS_ANTI_UNINSTALL) return
        try {
            if (!isDeviceOwner(context) && isAdminActive(context)) removeDeviceAdmin(context)
        } catch (e: Exception) {
            Log.w(TAG, "Could not release the old lock", e)
        }
    }

    private fun runShell(command: String) {
        ShizukuRunner.executeCommand(command, object : ShizukuRunner.CommandResultListener {
            override fun onCommandError(error: String) {
                Log.e(TAG, "shell error: $error")
            }
        })
    }
}
