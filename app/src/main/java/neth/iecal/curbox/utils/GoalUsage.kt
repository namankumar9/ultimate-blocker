package neth.iecal.curbox.utils

import android.content.Context
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.Goal

/** The time spent on a goal, from the same records as the usage screen. */
object GoalUsage {
    suspend fun usedMs(context: Context, goal: Goal, period: GoalPeriod): Long {
        val dates = period.days.map { TimeTools.dayKey(it) }
        val packages = goal.packages.toSet()
        val db = AppDatabase.getInstance(context)
        val apps = if (packages.isEmpty()) 0L
        else db.appUsageDao().getForDates(dates).filter { it.packageName in packages }.sumOf { it.totalTime }
        val patterns = KeywordMatcher.compileKeywords(goal.websites)
        if (patterns.isEmpty) return apps
        // Time in a browser that is itself part of the goal is already in the app time.
        return apps + db.websiteStatsDao().getStatsForDates(dates)
            .filter { it.packageName !in packages && KeywordMatcher.matchesPatterns(patterns, it.urlIdentifier) }
            .sumOf { it.totalTime }
    }
}
