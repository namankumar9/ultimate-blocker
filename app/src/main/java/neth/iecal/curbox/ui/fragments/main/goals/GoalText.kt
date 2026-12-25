package neth.iecal.curbox.ui.fragments.main.goals

import android.content.Context
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GoalOutcome
import neth.iecal.curbox.data.models.GoalResult
import neth.iecal.curbox.utils.GoalRules
import neth.iecal.curbox.utils.TimeTools
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Monday first. The stored values run from Sunday, 0, to Saturday, 6. */
internal val GOAL_DAYS_SHOWN = listOf(1, 2, 3, 4, 5, 6, 0)

internal fun goalDate(day: LocalDate): String =
    day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

internal fun goalTime(minutes: Int): String = TimeTools.formatDuration(minutes * 60_000L)

internal fun Context.goalSummary(goal: Goal): String {
    val kind = getString(if (goal.isAtLeast) R.string.goal_at_least else R.string.goal_at_most)
    val time = goalTime(goal.minutes)
    if (goal.isWeekly) return getString(R.string.goal_summary_week, kind, time)
    if (goal.days.containsAll(Goal.ALL_DAYS)) return getString(R.string.goal_summary_day, kind, time)
    val labels = resources.getStringArray(R.array.autostart_day_labels)
    val days = GOAL_DAYS_SHOWN.withIndex().filter { it.value in goal.days }.joinToString(", ") { labels[it.index] }
    return getString(R.string.goal_summary_days, kind, time, days)
}

internal fun Context.goalResultText(result: GoalResult): String {
    val start = GoalRules.parseDay(result.startDay)?.let(::goalDate).orEmpty()
    val date = if (result.startDay == result.endDay) start
    else getString(R.string.goal_date_range, start, GoalRules.parseDay(result.endDay)?.let(::goalDate).orEmpty())
    val text = when {
        result.lostText -> R.string.goal_history_lost
        result.outcome == GoalOutcome.MET -> R.string.goal_history_met
        result.outcome == GoalOutcome.MISSED -> R.string.goal_history_missed
        else -> R.string.goal_history_unchecked
    }
    return getString(text, date, goalTime(result.usedMinutes))
}
