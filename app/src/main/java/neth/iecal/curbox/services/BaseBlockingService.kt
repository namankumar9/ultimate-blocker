package neth.iecal.curbox.services

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.api.GoalStakes
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GoalJudge
import neth.iecal.curbox.utils.ServiceProtectionManager
import neth.iecal.curbox.utils.WebAppResolver
import kotlin.lazy

@SuppressLint("AccessibilityPolicy")
open class BaseBlockingService : AccessibilityService() {

    val dataStoreManager  by lazy {
        DataStoreManager(this)
    }

    val webAppResolver by lazy { WebAppResolver(this) }

    private val protectionScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var lastHeartbeatMs = 0L
    private val goalStakeWaker by lazy { GoalStakes.Waker(this) }
    private val connectedAtMs = SystemClock.uptimeMillis()

    var lastBackPressTimeStamp: Long =
        SystemClock.uptimeMillis() // prevents repetitive global actions

    override fun onServiceConnected() {
        super.onServiceConnected()
        startForegroundService()
        protectionScope.launch { setupProtectionOnConnect() }
        protectionScope.launch { shareNotificationWithGuard() }
    }

    /**
     * The app shows one ongoing notification. While "Keep accessibility on" runs, the guard holds it,
     * since it has to outlive this service. Otherwise this service holds it, as before.
     */
    private suspend fun shareNotificationWithGuard() {
        try {
            dataStoreManager.settings
                .map { it.serviceProtectionConfig }
                .distinctUntilChanged { old, new ->
                    AccessibilityGuardService.shouldRun(old) == AccessibilityGuardService.shouldRun(new)
                }
                .collect { config ->
                    if (AccessibilityGuardService.shouldRun(config)) {
                        AccessibilityGuardService.sync(this, config)
                        // Keep this notification until the guard shows its own, so it never goes missing.
                        var waitedMs = 0L
                        while (!AccessibilityGuardService.isRunning && waitedMs < GUARD_START_WAIT_MS) {
                            delay(100)
                            waitedMs += 100
                        }
                        if (AccessibilityGuardService.isRunning) {
                            withContext(Dispatchers.Main) { stopForeground(STOP_FOREGROUND_REMOVE) }
                        }
                    } else {
                        withContext(Dispatchers.Main) { startForegroundService() }
                        AccessibilityGuardService.sync(this, config)
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
        }
    }

    private suspend fun setupProtectionOnConnect() {
        try {
            // Always scheduled: it also restarts this service if Android leaves it stuck.
            ServiceWatchdogJob.schedule(this)
            val config = dataStoreManager.settings.first().serviceProtectionConfig
            if (config.isEnabled) {
                ServiceProtectionManager.reinforceBackgroundExecution(this)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Writes the service's "alive" stamp and keeps the background execution exemptions fresh.
     * Throttled so it runs at most twice a minute.
     */
    private fun maybeHeartbeat() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHeartbeatMs < 30_000L) return
        lastHeartbeatMs = now
        protectionScope.launch { runHeartbeat() }
    }

    private suspend fun judgeGoals() {
        // Lets the usage tracker note first how long the service was off.
        if (SystemClock.uptimeMillis() - connectedAtMs < 60_000L) return
        try {
            GoalJudge.judgeDue(this, dataStoreManager)
            goalStakeWaker.wake(dataStoreManager.settings.first().goalMisses)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
        }
    }

    private suspend fun runHeartbeat() {
        judgeGoals()
        // Lands settings changes whose delay has run out, even when the UI is never opened
        try {
            dataStoreManager.applyDuePendingChanges()
            // JobScheduler can defer the re-enable job by hours under Doze, so the
            // heartbeat also ends temporary breaks that have run out
            dataStoreManager.restoreDueTemporaryAppGroups(rescheduleAlways = false)
            // Likewise fires any autostart whose time has passed, in case its job was deferred
            dataStoreManager.restoreDueAutostarts(rescheduleAlways = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
        }
        try {
            val config = dataStoreManager.settings.first().serviceProtectionConfig
            if (!config.isEnabled) return

            val nowMs = System.currentTimeMillis()
            dataStoreManager.updateServiceProtectionConfig {
                it.copy(appBlockerLastAliveMs = nowMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun startForegroundService() {
        val notification = buildNotification(this)

        val notificationId = this.javaClass.simpleName.hashCode()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(notificationId, notification)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        maybeHeartbeat()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            protectionScope.cancel()
        } catch (_: Exception) {
        }
        try {
            goalStakeWaker.stop()
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
        }
    }

    override fun onInterrupt() {
    }

    companion object {
        private const val CHANNEL_ID = "blocking_service_channel"
        private const val GUARD_START_WAIT_MS = 3_000L

        /** The app's ongoing "is active" notification, shared with [AccessibilityGuardService]. */
        fun buildNotification(context: Context): Notification {
            val notificationManager = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.blocking_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.blocking_service_channel_description)
            }
            notificationManager.createNotificationChannel(channel)

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(
                    context.getString(R.string.blocking_service_notification_title, AppBlockerService::class.simpleName)
                )
                .setContentText(context.getString(R.string.blocking_service_notification_text))
                .setSmallIcon(R.drawable.icon)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOngoing(true)
                .build()
        }
    }


    /** The app in the active window, telling an installed web app apart from its browser. */
    @Suppress("DEPRECATION")
    fun activeAppPackage(): String? {
        val root = rootInActiveWindow ?: return null
        return try {
            webAppResolver.appPackageOf(root)
        } finally {
            root.recycle()
        }
    }

    fun isDelayOver( delay: Int): Boolean {
        val currentTime = SystemClock.uptimeMillis().toFloat()
        return currentTime - lastBackPressTimeStamp > delay
    }

    fun pressHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
        lastBackPressTimeStamp = SystemClock.uptimeMillis()
    }

    fun pressBack() {
            performGlobalAction(GLOBAL_ACTION_BACK)
            lastBackPressTimeStamp = SystemClock.uptimeMillis()

    }
}
