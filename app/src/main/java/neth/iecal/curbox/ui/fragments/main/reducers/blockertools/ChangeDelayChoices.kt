package neth.iecal.curbox.ui.fragments.main.reducers.blockertools

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.databinding.DialogCustomChangeDelayBinding

/**
 * The own change delays an app group or UI Hider script can pick, in minutes. Null is "same as
 * the main delay"; the rest match the main delay's choices.
 * Any other length comes from [showCustomChangeDelayDialog].
 */
val OWN_CHANGE_DELAY_CHOICES = listOf<Pair<Int?, Int>>(
    null to R.string.group_change_delay_main,
    0 to R.string.change_delay_none,
    10 to R.string.change_delay_10m,
    60 to R.string.change_delay_1h,
    240 to R.string.change_delay_4h,
    720 to R.string.change_delay_12h,
    1440 to R.string.change_delay_1d,
    2880 to R.string.change_delay_2d,
)

fun Context.ownChangeDelayLabel(minutes: Int?): String {
    val label = OWN_CHANGE_DELAY_CHOICES.find { it.first == minutes }?.second
    return if (label != null) getString(label) else changeDelayLength(minutes ?: 0)
}

/** A delay in words, down to the minute, such as "1 day 2 hours 30 minutes". */
fun Context.changeDelayLength(minutes: Int): String = listOf(
    R.plurals.focus_stats_days to minutes / 1440,
    R.plurals.usage_limit_hours to minutes % 1440 / 60,
    R.plurals.usage_limit_minutes to minutes % 60,
).filter { (_, amount) -> amount > 0 }
    .joinToString(" ") { (unit, amount) -> resources.getQuantityString(unit, amount, amount) }

/** Asks for an exact delay, starting from [currentMinutes], and gives it in minutes. */
fun showCustomChangeDelayDialog(
    context: Context,
    inflater: LayoutInflater,
    currentMinutes: Int,
    onPicked: (Int) -> Unit,
) {
    val binding = DialogCustomChangeDelayBinding.inflate(inflater)
    val inputs = listOf(
        binding.inputDays to 1440,
        binding.inputHours to 60,
        binding.inputMinutes to 1,
    )
    var rest = currentMinutes
    inputs.forEach { (input, unitMinutes) ->
        if (rest >= unitMinutes) input.setText((rest / unitMinutes).toString())
        rest %= unitMinutes
        input.doAfterTextChanged { binding.textError.isVisible = false }
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.change_delay_custom_title)
        .setView(binding.root)
        .setPositiveButton(R.string.done, null)
        .setNegativeButton(R.string.cancel, null)
        .show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val minutes = inputs.sumOf { (input, unitMinutes) ->
            (input.text?.toString()?.toIntOrNull() ?: 0) * unitMinutes
        }
        if (minutes in 1..SettingsChangeDelayConfig.MAX_DELAY_MINUTES) {
            dialog.dismiss()
            onPicked(minutes)
        } else {
            binding.textError.isVisible = true
        }
    }
}
