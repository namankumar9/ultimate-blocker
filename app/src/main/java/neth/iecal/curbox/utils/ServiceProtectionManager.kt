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
 * service is and, when Shizuku is available, repairs the things an OEM battery manager tends to
 * break: it turns the accessibility service back on and re keeps the app out of doze and background
 * limits.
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
            canSelfHeal() -> {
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

    /** Shizuku is the only thing that lets us silently turn services back on, so it gates self healing. */
    fun canSelfHeal(): Boolean =
        PermissionUtils.isShizukuAvailable() && PermissionUtils.hasShizukuPermission()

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
    private fun canRequestIgnoreBatteryOptimizations(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Checks both services and, if either is off and Shizuku can help, turns them back on. Always
     * re applies the doze and background exemptions so they survive system house keeping.
     *
     * Safe to call from anywhere. The actual shell work runs on its own thread inside [ShizukuRunner].
     */
    fun healNow(context: Context) {
        try {
            if (!canSelfHeal()) return
            reinforceBackgroundExecution(context)
            if (!isAppBlockerEnabled(context)) {
                reEnableAccessibilityServices(context)
            }
        } catch (e: Exception) {
            Log.e(TAG, "healNow failed", e)
        }
    }

    /** Adds the Curbox accessibility service back into the secure settings list, via Shizuku. */
    private fun reEnableAccessibilityServices(context: Context) {
        val wanted = listOf(
            ComponentName(context, AppBlockerService::class.java).flattenToString()
        )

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
        existing.addAll(wanted)

        val merged = existing.joinToString(":")
        runShell(
            "settings put secure enabled_accessibility_services '$merged'; " +
                "settings put secure accessibility_enabled 1"
        )
        Log.i(TAG, "Re enabled accessibility service via Shizuku")
    }

    /** Keeps the app out of doze and lets it run freely in the background. Needs Shizuku. */
    fun reinforceBackgroundExecution(context: Context) {
        if (!canSelfHeal()) return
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
        if (!canSelfHeal()) return
        val admin = ComponentName(context, AdminReceiver::class.java).flattenToString()
        runShell("dpm set-device-owner '$admin'")
    }

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    /** Returns false when tamper protection still requires the device admin. */
    @Suppress("DEPRECATION")
    suspend fun removeDeviceAdmin(context: Context): Boolean {
        if (!BuildConfig.SUPPORTS_ANTI_UNINSTALL) return false
        if (DataStoreManager(context).settings.first().antiUninstallConfig2.isEnabled) return false

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isDeviceOwnerApp(context.packageName)) {
            dpm.clearDeviceOwnerApp(context.packageName)
        } else {
            AntiUninstallManager.removeProtection(context)
        }
        return true
    }

    private fun runShell(command: String) {
        ShizukuRunner.executeCommand(command, object : ShizukuRunner.CommandResultListener {
            override fun onCommandError(error: String) {
                Log.e(TAG, "shell error: $error")
            }
        })
    }
}
