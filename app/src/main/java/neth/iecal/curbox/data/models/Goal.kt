package neth.iecal.curbox.data.models

/**
 * Time to spend on some apps and websites, at least or at most, each day or week. Goals block
 * nothing. They are judged once a day or week is over, see [neth.iecal.curbox.utils.GoalRules].
 * All days are written like 2026-12-25.
 */
data class Goal(
    val id: String = "",
    val name: String = "",
    val packages: List<String> = listOf(),
    val websites: List<String> = listOf(),
    val isAtLeast: Boolean = true,
    /** Per day, or per week when [isWeekly]. */
    val minutes: Int = 60,
    val isWeekly: Boolean = false,
    /** The weekdays a daily goal is for, 0 being Sunday. */
    val days: List<Int> = ALL_DAYS,
    /** The day it was made. It counts from the day after, unless [startDay] is set. */
    val createdDay: String = "",
    val startDay: String = "",
    /** The last day it counts. Empty means it never ends. */
    val endDay: String = "",
    /** The text that is deleted for good on a miss. Empty when nothing is at stake. */
    val stakeText: String = "",
    /** Only days and weeks that begin after this one can cost the text. */
    val stakeSince: String = "",
    /** What another app does on a miss. Can stand next to [stakeText]. */
    val appStake: GoalAppStake? = null
) {
    companion object {
        val ALL_DAYS = (0..6).toList()
        const val MAX_DAY_MINUTES = 24 * 60
        const val MAX_WEEK_MINUTES = 7 * MAX_DAY_MINUTES
    }
}

enum class GoalOutcome { MET, MISSED, UNCHECKED }

data class GoalResult(
    val startDay: String = "",
    val endDay: String = "",
    val usedMinutes: Int = 0,
    val outcome: GoalOutcome = GoalOutcome.UNCHECKED,
    val lostText: Boolean = false,
    /** The name of the app stake this miss set off, or empty. */
    val appStakeLabel: String = ""
)

/** How a goal went so far. Kept apart from [Goal], since goals can wait for the change delay. */
data class GoalRecord(
    val goalId: String = "",
    val judgedThrough: String = "",
    /** Oldest first, only the latest [MAX_RESULTS]. */
    val results: List<GoalResult> = listOf()
) {
    companion object {
        const val MAX_RESULTS = 60
    }
}
