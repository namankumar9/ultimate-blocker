package neth.iecal.curbox.utils

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.google.gson.Gson
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.BackgroundWait
import neth.iecal.curbox.data.models.WaitClock
import neth.iecal.curbox.receivers.BackgroundWaitReceiver

/**
 * Keeps the waits started on the warning screen, and tells the user when one is over.
 * Only use it from the main process, since SharedPreferences are not shared between processes.
 */
object BackgroundWaits {
    private const val PREFS = "background_waits"
    private const val CHANNEL_ID = "background_wait"
    private const val NOTIFICATION_ID = 7740
    private const val KEY_SCHEME = "wait"
    private val gson = Gson()

    /** Turning a block off has its own wait, so a wait for going in cannot be spent on it. */
    fun key(mode: Int, targetId: String, isForTurningOff: Boolean): String =
        "$mode:$targetId" + if (isForTurningOff) ":off" else ""

    fun start(
        context: Context,
        key: String,
        waitMs: Long,
        launchPackage: String,
        isForTurningOff: Boolean
    ): BackgroundWait {
        val clock = WaitClock().now()
        val wait = BackgroundWait(clock.timeMs + waitMs, clock, launchPackage, isForTurningOff)
        save(context, key, wait)
        schedule(context, key, wait)
        return wait
    }

    /** The wait as of now, or null when none was started or it was not used in time. */
    fun get(context: Context, key: String): BackgroundWait? {
        val stored = prefs(context).getString(key, null) ?: return null
        val wait = runCatching { gson.fromJson(stored, BackgroundWait::class.java) }.getOrNull()
            ?.let { it.copy(clock = it.clock.now()) }
        if (wait == null || wait.usableForMs == 0L) {
            clear(context, key)
            return null
        }
        // Saving the clock keeps the time counted so far if the phone restarts.
        save(context, key, wait)
        return wait
    }

    fun clear(context: Context, key: String) {
        prefs(context).edit { remove(key) }
        alarmManager(context).cancel(alarmIntent(context, key))
        notificationManager(context).cancel(key, NOTIFICATION_ID)
    }

    /** Android forgets alarms when the phone restarts. */
    fun rescheduleAll(context: Context) {
        prefs(context).all.keys.toList().forEach { onAlarm(context, it) }
    }

    fun onAlarm(context: Context, key: String) {
        val wait = get(context, key) ?: return
        if (wait.isReady) notifyReady(context, key, wait) else schedule(context, key, wait)
    }

    fun keyFrom(intent: Intent?): String? = intent?.data?.schemeSpecificPart

    // Android may run this a little late to save battery. The warning screen does not depend on it.
    private fun schedule(context: Context, key: String, wait: BackgroundWait) {
        alarmManager(context).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + wait.remainingMs,
            alarmIntent(context, key)
        )
    }

    private fun notifyReady(context: Context, key: String, wait: BackgroundWait) {
        val manager = notificationManager(context)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.background_wait_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        val packageManager = context.packageManager
        val appName = wait.launchPackage.takeIf { it.isNotEmpty() }?.let { name ->
            runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString()
            }.getOrNull()
        }
        val title = if (appName != null && !wait.isForTurningOff) {
            context.getString(R.string.background_wait_app_ready, appName)
        } else {
            context.getString(R.string.background_wait_over)
        }
        val text = context.getString(
            if (wait.isForTurningOff) R.string.background_wait_turn_off_text
            else R.string.background_wait_ready_text,
            formatRemaining(wait.usableForMs)
        )
        val packageToOpen = if (wait.isForTurningOff) context.packageName else wait.launchPackage
        val openIntent = packageToOpen.takeIf { it.isNotEmpty() }
            ?.let(packageManager::getLaunchIntentForPackage)
            ?.let {
                PendingIntent.getActivity(
                    context, key.hashCode(), it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
        manager.notify(
            key,
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.icon)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(openIntent)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setTimeoutAfter(wait.usableForMs)
                .build()
        )
    }

    /** Rounds up, so the time shown is never too short. Only the last minute shows seconds. */
    fun formatRemaining(ms: Long): String {
        val unit = if (ms > 60_000L) 60_000L else 1_000L
        return TimeTools.formatTime((ms + unit - 1) / unit * unit)
    }

    private fun save(context: Context, key: String, wait: BackgroundWait) {
        prefs(context).edit { putString(key, gson.toJson(wait)) }
    }

    private fun alarmIntent(context: Context, key: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, BackgroundWaitReceiver::class.java).setData(Uri.fromParts(KEY_SCHEME, key, null)),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun alarmManager(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun notificationManager(context: Context) =
        context.getSystemService(NotificationManager::class.java)
}
