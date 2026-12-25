package neth.iecal.curbox.apitester

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Asks for the details of a goal stake. Curbox keeps them and sends them back with each miss. */
class SampleStakeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val expectedCaller = getSharedPreferences(SampleRequirementActivity.PREFS, MODE_PRIVATE)
            .getString(SampleRequirementActivity.KEY_CURBOX_PACKAGE, null)
        if (expectedCaller == null || callingPackage != expectedCaller ||
            intent.action != "neth.iecal.curbox.api.SET_UP_GOAL_STAKE" ||
            intent.getStringExtra("stake_id") != "sample_note") {
            finish()
            return
        }
        val note = EditText(this).apply { setText(intent.getStringExtra("payload").orEmpty()) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.api_tester_stake_title)
            .setView(note)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = note.text.toString().trim()
                if (text.isNotEmpty()) {
                    setResult(RESULT_OK, Intent().putExtra("payload", text).putExtra("summary", text.take(200)))
                }
                finish()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
