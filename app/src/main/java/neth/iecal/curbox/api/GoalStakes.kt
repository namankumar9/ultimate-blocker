package neth.iecal.curbox.api

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import neth.iecal.curbox.data.models.GoalAppStake
import neth.iecal.curbox.data.models.GoalMiss
import neth.iecal.curbox.data.models.GoalStakeProvider
import neth.iecal.curbox.utils.DataStoreManager

/** Stakes other apps offer for goals. The rules are in CURBOX_API.md under Goal stakes. */
object GoalStakes {
    const val ACTION_SET_UP = "neth.iecal.curbox.api.SET_UP_GOAL_STAKE"
    const val ACTION_MISSED = "neth.iecal.curbox.api.GOAL_MISSED"
    const val EXTRA_STAKE_ID = "stake_id"
    const val EXTRA_GOAL_NAME = "goal_name"
    const val EXTRA_PAYLOAD = "payload"
    const val EXTRA_SUMMARY = "summary"

    suspend fun register(context: Context, packageName: String, args: Bundle) {
        val definition = ExternalUnlockProviders.readDefinition(context, packageName, args)
        DataStoreManager(context).registerGoalStakeProvider(
            GoalStakeProvider(
                definition.packageName, definition.id, definition.label,
                definition.activityName, definition.signingCertificates
            )
        )
    }

    fun isAvailable(context: Context, provider: GoalStakeProvider): Boolean = ExternalUnlockProviders.isAvailable(
        context, provider.packageName, provider.activityName, provider.signingCertificates
    )

    fun setUpIntent(provider: GoalStakeProvider, goalName: String, current: GoalAppStake?): Intent =
        Intent(ACTION_SET_UP)
            .setComponent(ComponentName(provider.packageName, provider.activityName))
            .putExtra(EXTRA_STAKE_ID, provider.id)
            .putExtra(EXTRA_GOAL_NAME, goalName)
            .putExtra(EXTRA_PAYLOAD, current?.payload)

    /** The stake as the other app's screen returned it, or null when it is not usable. */
    fun readSetUp(provider: GoalStakeProvider, result: Intent?): GoalAppStake? {
        val payload = result?.getStringExtra(EXTRA_PAYLOAD) ?: return null
        if (payload.isEmpty() || payload.length > GoalAppStake.MAX_PAYLOAD_LENGTH) return null
        return GoalAppStake(
            packageName = provider.packageName,
            stakeId = provider.id,
            label = provider.label,
            signingCertificates = provider.signingCertificates,
            payload = payload,
            summary = ExternalUnlockProviders.cleanLabel(result.getStringExtra(EXTRA_SUMMARY).orEmpty())
                .take(GoalAppStake.MAX_SUMMARY_LENGTH)
        )
    }

    /** The misses [callerPackages] may read. The signer has to be the one the user picked. */
    fun missesFor(context: Context, misses: List<GoalMiss>, callerPackages: Set<String>): List<GoalMiss> =
        misses.filter {
            it.packageName in callerPackages && isSignedBy(context, it.packageName, it.signingCertificates)
        }

    private fun isSignedBy(context: Context, packageName: String, certificates: List<String>): Boolean =
        certificates.isNotEmpty() && runCatching {
            certificates == ApiPackageIdentity.signingCertificates(context, packageName)
        }.getOrDefault(false)

    /**
     * Blocker process: starts the apps that have misses to collect by binding their
     * [ACTION_MISSED] service for a short while. Nothing is sent over the binding. The app reads
     * its misses through the API, which checks that the user still allows it.
     */
    class Waker(private val context: Context) {
        private val main = Handler(Looper.getMainLooper())
        private val bound = mutableMapOf<String, ServiceConnection>()
        private val lastWake = mutableMapOf<String, Pair<Set<String>, Long>>()

        fun wake(misses: List<GoalMiss>) {
            if (misses.isEmpty()) return
            main.post {
                for ((packageName, waiting) in misses.groupBy { it.packageName }) {
                    val ids = waiting.map { it.id }.toSet()
                    val now = SystemClock.elapsedRealtime()
                    val last = lastWake[packageName]
                    val hasNew = last == null || !last.first.containsAll(ids)
                    if (!hasNew && now - last!!.second < RETRY_MS) continue
                    lastWake[packageName] = ids to now
                    if (isSignedBy(context, packageName, waiting.last().signingCertificates)) bind(packageName)
                }
            }
        }

        private fun bind(packageName: String) {
            unbind(packageName)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
                override fun onServiceDisconnected(name: ComponentName?) = Unit
            }
            try {
                val intent = Intent(ACTION_MISSED).setPackage(packageName)
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                if (context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                    bound[packageName] = connection
                    main.postDelayed({ if (bound[packageName] === connection) unbind(packageName) }, HOLD_MS)
                } else {
                    runCatching { context.unbindService(connection) }
                }
            } catch (e: Exception) {
                Log.w("GoalStakes", "Could not wake $packageName", e)
            }
        }

        private fun unbind(packageName: String) {
            bound.remove(packageName)?.let { runCatching { context.unbindService(it) } }
        }

        fun stop() {
            main.removeCallbacksAndMessages(null)
            bound.keys.toList().forEach(::unbind)
        }

        private companion object {
            const val HOLD_MS = 2 * 60_000L
            const val RETRY_MS = 30 * 60_000L
        }
    }
}
