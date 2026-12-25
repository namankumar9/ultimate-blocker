package neth.iecal.curbox.utils

import android.content.Context
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.Settings
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Judges goals whose day or week is over. Only the blocker service runs it. Time the service was
 * off is noted when it starts again, so anything else could judge a day before that is known.
 */
object GoalJudge {

    suspend fun judgeDue(context: Context, dataStore: DataStoreManager) {
        val settings = dataStore.settings.first()
        val now = LocalDateTime.now()
        for (goal in settings.goals) {
            if (!isTracked(goal, settings)) continue
            val record = settings.goalRecords.find { it.goalId == goal.id }
            val periods = GoalRules.duePeriods(goal, record?.judgedThrough.orEmpty(), now)
            if (periods.isEmpty()) continue
            val judged = periods.map { Triple(it, GoalUsage.usedMs(context, goal, it), unknownMs(settings, it)) }
            dataStore.saveGoalResults(goal, record, GoalRules.results(goal, judged))
        }
    }

    /** Without tracking there is nothing to judge a goal by, so it is on hold. */
    fun isTracked(goal: Goal, settings: Settings): Boolean =
        (goal.packages.isEmpty() || settings.isAppUsageTrackingEnabled) &&
            (goal.websites.isEmpty() || settings.isWebsiteUsageTrackingEnabled)

    private fun unknownMs(settings: Settings, period: GoalPeriod): Long {
        val zone = ZoneId.systemDefault()
        val start = period.start.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = period.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return settings.missedUsageGaps.sumOf {
            (minOf(it.endMs, end) - maxOf(it.startMs, start)).coerceAtLeast(0L)
        }
    }
}
