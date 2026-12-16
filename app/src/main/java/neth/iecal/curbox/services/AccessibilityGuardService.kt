package neth.iecal.curbox.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.models.ServiceProtectionConfig
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.ServiceProtectionManager

/**
 * Turns the blocker's accessibility service back on the moment it is switched off, for "Keep
 * accessibility on". The watchdog job only looks every 15 minutes, and nothing of the blocker is
 * left running once its service is off, so this stays running in the blocker's process and holds
 * the app's one ongoing notification while it does. [BaseBlockingService] hands it the notification
 * when this starts and takes it back when this stops.
 */
class AccessibilityGuardService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val restore = Runnable { restoreIfOff() }

    // A change in the list or the master switch can mean the blocker was turned off. Both often
    // change together, so the check waits for them to settle.
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(restore)
            handler.postDelayed(restore, SETTLE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        isRunning = true
        try {
            // Shizuku hands its connection to the process that holds its provider. The blocker asks
            // for it in this process too, but the blocker may be the thing that is off.
            rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(this)
        } catch (e: Exception) {
            Log.w(TAG, "Could not ask Shizuku for its connection", e)
        }
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer
        )
        scope.launch {
            try {
                DataStoreManager(this@AccessibilityGuardService).settings
                    .map { shouldRun(it.serviceProtectionConfig) }
                    .distinctUntilChanged()
                    .collect { keepRunning -> if (!keepRunning) stopSelf() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(this@AccessibilityGuardService).logNonFatalError(e)
            }
        }
        handler.post(restore)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(restore)
        try {
            contentResolver.unregisterContentObserver(observer)
        } catch (_: Exception) {
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun restoreIfOff() {
        try {
            if (ServiceProtectionManager.isAppBlockerEnabled(this)) return
            if (!ServiceProtectionManager.canSelfHeal(this)) return
            ServiceProtectionManager.reEnableAccessibilityServices(this)
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
        }
    }

    private fun startInForeground() {
        val notification = BaseBlockingService.buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "AccessibilityGuard"
        private const val SETTLE_MS = 500L
        private const val NOTIFICATION_ID = 7713

        /** True while this runs. The blocker lives in the same process, so it can read this. */
        @Volatile
        var isRunning = false
            private set

        /** Play does not allow undoing the user turning accessibility off, see `SUPPORTS_SHIZUKU_SELF_HEAL`. */
        fun shouldRun(config: ServiceProtectionConfig): Boolean =
            BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL && config.isEnabled && config.keepAccessibilityOn

        /** Reads the settings first, then does what [sync] does. Returns at once. */
        fun syncFromSettings(context: Context) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    sync(app, DataStoreManager(app).settings.first().serviceProtectionConfig)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read settings for the guard", e)
                }
            }
        }

        /** Starts or stops this to match [config]. Safe to call from anywhere, any number of times. */
        fun sync(context: Context, config: ServiceProtectionConfig) {
            try {
                if (shouldRun(config)) {
                    ContextCompat.startForegroundService(
                        context, Intent(context, AccessibilityGuardService::class.java)
                    )
                } else {
                    context.stopService(Intent(context, AccessibilityGuardService::class.java))
                }
            } catch (e: Exception) {
                // Android refuses to start a foreground service from the background in some cases.
                // The next app launch, restart or blocker start tries again.
                Log.w(TAG, "Could not sync the guard", e)
            }
        }
    }
}
