package neth.iecal.curbox.ui.fragments.main.reducers.blockertools

import android.content.Context
import neth.iecal.curbox.R

/**
 * The own change delays an app group or UI Hider script can pick, in minutes. Null is "same as
 * the main delay"; the rest match the main delay's choices.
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
    return if (label != null) getString(label)
    else getString(R.string.group_change_delay_minutes, minutes ?: 0)
}
