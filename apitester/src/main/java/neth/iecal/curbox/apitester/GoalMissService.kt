package neth.iecal.curbox.apitester

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import neth.iecal.curbox.api.ICurboxApi
import org.json.JSONArray
import java.util.concurrent.Executors

/**
 * Curbox binds this for a short while when a goal was missed. Any app can bind it, so it takes
 * nothing from the caller and only makes this app read its misses from the chosen Curbox.
 */
class GoalMissService : Service() {
    private val io = Executors.newSingleThreadExecutor()
    private var isBound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val api = ICurboxApi.Stub.asInterface(service)
            io.execute { runCatching { collect(api) }.onFailure { Log.w(TAG, "Could not read misses", it) } }
        }

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder {
        val curbox = getSharedPreferences(SampleRequirementActivity.PREFS, MODE_PRIVATE)
            .getString(SampleRequirementActivity.KEY_CURBOX_PACKAGE, null)
        if (curbox != null && !isBound) {
            isBound = bindService(
                Intent("neth.iecal.curbox.api.BIND").setPackage(curbox), connection, Context.BIND_AUTO_CREATE
            )
        }
        return Binder()
    }

    /** Save first, confirm second. A miss that comes twice has the same id and is skipped. */
    private fun collect(api: ICurboxApi) {
        val misses = JSONArray(api.list("GOAL_MISSES") ?: return)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        for (i in 0 until misses.length()) {
            val miss = misses.getJSONObject(i)
            val id = miss.getString("id")
            if (!prefs.contains(id)) {
                if (!prefs.edit().putString(id, miss.toString()).commit()) continue
                Log.w(TAG, "New miss: $miss")
            }
            val status = api.execute("CONFIRM_GOAL_MISS", Bundle().apply { putString("id", id) })
            Log.w(TAG, "Confirmed $id: $status")
        }
    }

    override fun onDestroy() {
        if (isBound) runCatching { unbindService(connection) }
        io.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "GoalMissService"
        const val PREFS = "goal_misses"
    }
}
