package neth.iecal.curbox.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import dev.sieve.link.ISieveLink
import dev.sieve.link.ISieveLinkListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.CrashLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * Blocker process: hands page rules to Sieve, the user's DNS and page filter app, which can see
 * full addresses in Edge. Curbox decides when a group blocks and Sieve only does the blocking, so
 * every schedule, limit and hurdle stays here. Sieve keeps the last rules while Curbox is stopped.
 *
 * The user allows this once, in Sieve. Sieve's side and the rule format are in its `link` package.
 */
class SieveLink(
    private val context: Context,
    /** A page [groupId] blocks is in front of the user. */
    private val onBlocked: (groupId: String, url: String, packageName: String) -> Unit,
    private val onStatusChanged: () -> Unit
) {
    data class Group(val id: String, val isBlocked: Boolean, val rules: PathRules)

    @Volatile private var sieve: ISieveLink? = null
    @Volatile private var status = STATUS_OFF
    @Volatile private var notWorkingSince = SystemClock.elapsedRealtime()
    private var connection: ServiceConnection? = null
    private var boundAt = 0L

    /** Sieve cannot block pages. Its short restarts, such as after a settings change, do not count. */
    val isDown: Boolean
        get() = status != STATUS_OK && SystemClock.elapsedRealtime() - notWorkingSince >= GRACE_MS

    private val listener = object : ISieveLinkListener.Stub() {
        override fun onStatus(status: String?) = setStatus(status ?: STATUS_OFF)

        override fun onBlocked(group: String?, url: String?, app: String?) {
            if (group != null && url != null && app != null) this@SieveLink.onBlocked(group, url, app)
        }
    }

    private fun setStatus(new: String) {
        synchronized(this) {
            if (new == status) return
            Log.i(TAG, "Sieve is $new")
            if (status == STATUS_OK) notWorkingSince = SystemClock.elapsedRealtime()
            status = new
        }
        onStatusChanged()
    }

    /** Sends the rules, or connects first. Then [onStatusChanged] asks for them again. */
    fun update(packages: Set<String>, groups: List<Group>): Boolean {
        val rules = toJson(packages, groups)
        if (rules.length > MAX_LENGTH) {
            // Android cannot pass more. Not blocking them would go unnoticed.
            setStatus(STATUS_TOO_LARGE)
            return false
        }
        val current = sieve
        if (current == null) {
            connect()
            return false
        }
        return try {
            setStatus(current.update(rules, listener))
            true
        } catch (e: Exception) {
            if (e !is DeadObjectException) CrashLogger(context).logNonFatalError(e)
            sieve = null
            setStatus(STATUS_OFF)
            false
        }
    }

    @Synchronized
    private fun connect() {
        val now = SystemClock.elapsedRealtime()
        if (connection != null) {
            // Android does not always bind again by itself, such as after Sieve was force stopped.
            if (now - boundAt < REBIND_MS) return
            disconnect()
        }
        boundAt = now
        val new = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                sieve = ISieveLink.Stub.asInterface(service)
                onStatusChanged()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                sieve = null
                setStatus(STATUS_OFF)
            }

            override fun onBindingDied(name: ComponentName?) {
                // Usually an update of Sieve. The next update() connects again.
                disconnect()
                setStatus(STATUS_OFF)
            }
        }
        if (bind(context, new)) connection = new
    }

    @Synchronized
    fun disconnect() {
        sieve = null
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
    }

    companion object {
        private const val TAG = "SieveLink"
        const val PACKAGE = "dev.sieve"
        const val ACTION_CONNECT = "dev.sieve.link.CONNECT"

        // Sieve's names for what is in the way. See LinkStatus there.
        const val STATUS_OK = "OK"
        const val STATUS_NOT_ALLOWED = "NOT_ALLOWED"
        const val STATUS_OFF = "OFF"
        const val STATUS_NO_FULL_TUNNEL = "NO_FULL_TUNNEL"
        const val STATUS_NO_PAGE_FILTER = "NO_PAGE_FILTER"
        const val STATUS_NO_CERTIFICATE = "NO_CERTIFICATE"
        const val STATUS_PROXY = "PROXY"
        const val STATUS_BYPASSED = "BYPASSED"
        private const val STATUS_TOO_LARGE = "TOO_LARGE"

        const val GRACE_MS = 10_000L
        private const val REBIND_MS = 5_000L
        private const val MAX_LENGTH = 300_000
        private const val STATUS_TIMEOUT_MS = 5_000L

        fun isInstalled(context: Context): Boolean =
            runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

        private fun bind(context: Context, connection: ServiceConnection): Boolean {
            val ok = runCatching {
                context.bindService(
                    Intent().setClassName(PACKAGE, "$PACKAGE.link.LinkService"), connection, Context.BIND_AUTO_CREATE
                )
            }.getOrDefault(false)
            if (!ok) runCatching { context.unbindService(connection) }
            return ok
        }

        /** Any process: asks Sieve once. Null when it is not installed or too old for this. */
        suspend fun readStatus(context: Context): String? = withContext(Dispatchers.IO) {
            val connected = CompletableDeferred<ISieveLink?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    connected.complete(ISieveLink.Stub.asInterface(service))
                }

                override fun onServiceDisconnected(name: ComponentName?) = Unit
            }
            if (!bind(context, connection)) return@withContext null
            try {
                withTimeoutOrNull(STATUS_TIMEOUT_MS) { connected.await() }
                    ?.let { sieve -> runCatching { sieve.status() }.getOrNull() } ?: STATUS_OFF
            } finally {
                runCatching { context.unbindService(connection) }
            }
        }

        private fun toJson(packages: Set<String>, groups: List<Group>): String = JSONObject()
            .put("apps", JSONArray(packages.sorted()))
            .put("groups", JSONArray(groups.map { group ->
                JSONObject()
                    .put("id", group.id)
                    .put("blocked", group.isBlocked)
                    .put("sites", JSONArray(group.rules.sites.toList()))
                    .put("patterns", JSONArray(group.rules.patterns))
                    .put("words", JSONArray(group.rules.words))
            }))
            .toString()
    }
}
