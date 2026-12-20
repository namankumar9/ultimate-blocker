package neth.iecal.curbox.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.utils.BackgroundWaits

/** Runs when a wait started on the warning screen should be over. */
class BackgroundWaitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val key = BackgroundWaits.keyFrom(intent) ?: return
        try {
            BackgroundWaits.onAlarm(context, key)
        } catch (e: Exception) {
            CrashLogger(context.applicationContext).logNonFatalError(e)
        }
    }
}
