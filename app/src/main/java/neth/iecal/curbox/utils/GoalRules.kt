package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GoalAppStake
import neth.iecal.curbox.data.models.GoalMiss
import neth.iecal.curbox.data.models.GoalOutcome
import neth.iecal.curbox.data.models.GoalRecord
import neth.iecal.curbox.data.models.GoalResult
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/** One day or one Monday to Sunday week of a goal. Both days count. */
data class GoalPeriod(val start: LocalDate, val end: LocalDate) {
    val days: List<LocalDate> get() = generateSequence(start) { it.plusDays(1) }.takeWhile { it <= end }.toList()
}

/** When a goal counts, and whether it was met. */
object GoalRules {

    /** Gives the trackers time to save the last minutes of a day. */
    private const val GRACE_MINUTES = 15L

    /** Older days are passed over, such as after a long time without the phone. */
    private const val MAX_DAYS_BACK = 16L

    fun parseDay(day: String): LocalDate? = runCatching { LocalDate.parse(day) }.getOrNull()

    fun firstDay(goal: Goal): LocalDate? = parseDay(goal.startDay) ?: parseDay(goal.createdDay)?.plusDays(1)

    fun hasEnded(goal: Goal, today: LocalDate): Boolean = parseDay(goal.endDay)?.let { it < today } ?: false

    /** The day or week [day] is in, whether or not it counts for the goal. */
    fun periodAround(goal: Goal, day: LocalDate): GoalPeriod {
        if (!goal.isWeekly) return GoalPeriod(day, day)
        val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return GoalPeriod(monday, monday.plusDays(6))
    }

    /** A week only counts when all of it lies between the goal's first and last day. */
    fun counts(goal: Goal, period: GoalPeriod): Boolean {
        val first = firstDay(goal) ?: return false
        if (period.start < first) return false
        parseDay(goal.endDay)?.let { if (period.end > it) return false }
        return goal.isWeekly || period.start.dayOfWeek.value % 7 in goal.days
    }

    /** The first day or week from [today] on that counts, or null when none is left. */
    fun nextPeriod(goal: Goal, today: LocalDate): GoalPeriod? {
        val from = maxOf(today, firstDay(goal) ?: return null)
        return (0L..14L).asSequence()
            .map { periodAround(goal, from.plusDays(it)) }
            .firstOrNull { it.start >= periodAround(goal, today).start && counts(goal, it) }
    }

    /** The days or weeks that are over and still have to be judged, oldest first. */
    fun duePeriods(goal: Goal, judgedThrough: String, now: LocalDateTime): List<GoalPeriod> {
        val today = now.minusMinutes(GRACE_MINUTES).toLocalDate()
        val from = listOfNotNull(
            firstDay(goal) ?: return emptyList(),
            parseDay(judgedThrough)?.plusDays(1),
            today.minusDays(MAX_DAYS_BACK)
        ).max()
        return generateSequence(from) { it.plusDays(1) }
            .takeWhile { it < today }
            .map { periodAround(goal, it) }
            .filter { it.start >= from && it.end < today && counts(goal, it) }
            .distinct()
            .toList()
    }

    /**
     * [unknownMs] is how long the blocker was off in that time. When it could have made the
     * difference, the goal is neither met nor missed, so nobody loses text to a stopped service.
     */
    fun outcome(goal: Goal, usedMs: Long, unknownMs: Long): GoalOutcome {
        val met = isMet(goal, usedMs)
        return when {
            met != isMet(goal, usedMs + unknownMs) -> GoalOutcome.UNCHECKED
            met -> GoalOutcome.MET
            else -> GoalOutcome.MISSED
        }
    }

    private fun isMet(goal: Goal, usedMs: Long): Boolean {
        val used = usedMs / 60_000L
        return if (goal.isAtLeast) used >= goal.minutes else used <= goal.minutes
    }

    fun isTextAtRisk(goal: Goal, period: GoalPeriod): Boolean =
        goal.stakeText.isNotEmpty() && isAfter(period, goal.stakeSince)

    private fun isAppStakeAtRisk(goal: Goal, period: GoalPeriod): Boolean =
        goal.appStake?.let { isAfter(period, it.since) } ?: false

    private fun isAfter(period: GoalPeriod, day: String): Boolean = parseDay(day)?.let { period.start > it } ?: true

    /**
     * Marks the first miss that costs the staked text. After it there is nothing left to lose.
     * An app stake counts for the first miss too, or for all of them when the user chose that.
     */
    fun results(goal: Goal, judged: List<Triple<GoalPeriod, Long, Long>>): List<GoalResult> {
        var isLost = false
        var isAppStakeUsed = false
        return judged.map { (period, usedMs, unknownMs) ->
            val outcome = outcome(goal, usedMs, unknownMs)
            val losesText = !isLost && outcome == GoalOutcome.MISSED && isTextAtRisk(goal, period)
            isLost = isLost || losesText
            val setsOffApp = !isAppStakeUsed && outcome == GoalOutcome.MISSED && isAppStakeAtRisk(goal, period)
            isAppStakeUsed = isAppStakeUsed || (setsOffApp && goal.appStake?.isEveryMiss == false)
            GoalResult(
                startDay = period.start.toString(),
                endDay = period.end.toString(),
                usedMinutes = (usedMs / 60_000L).toInt(),
                outcome = outcome,
                lostText = losesText,
                appStakeLabel = if (setsOffApp) goal.appStake?.label.orEmpty() else ""
            )
        }
    }

    /** What the other app gets to know about the misses in [results] that set it off. */
    fun misses(goal: Goal, results: List<GoalResult>): List<GoalMiss> {
        val stake = goal.appStake ?: return emptyList()
        return results.filter { it.appStakeLabel.isNotEmpty() }.map {
            GoalMiss(
                id = "${goal.id}.${it.startDay}.${it.endDay}",
                packageName = stake.packageName,
                signingCertificates = stake.signingCertificates,
                stakeId = stake.stakeId,
                label = stake.label,
                payload = stake.payload,
                goalId = goal.id,
                goalName = goal.name,
                isAtLeast = goal.isAtLeast,
                targetMinutes = goal.minutes,
                usedMinutes = it.usedMinutes,
                startDay = it.startDay,
                endDay = it.endDay
            )
        }
    }

    /**
     * [goal] without the stakes that [results] used up. Also run on a waiting change of the goal.
     * One that asks for every miss stays there, since the user wants it to go on.
     */
    fun withoutUsedStakes(goal: Goal, results: List<GoalResult>): Goal {
        val lostText = results.any { it.lostText }
        val usedApp = results.any { it.appStakeLabel.isNotEmpty() } && goal.appStake?.isEveryMiss == false
        return goal.copy(
            stakeText = if (lostText) "" else goal.stakeText,
            stakeSince = if (lostText) "" else goal.stakeSince,
            appStake = if (usedApp) null else goal.appStake
        )
    }

    fun addResults(record: GoalRecord, results: List<GoalResult>): GoalRecord = record.copy(
        judgedThrough = results.lastOrNull()?.endDay ?: record.judgedThrough,
        results = (record.results + results).takeLast(GoalRecord.MAX_RESULTS)
    )

    /** Whether [new] asks at least as much as [old]. Used by the change delay. */
    fun isSameOrStricter(old: Goal, new: Goal): Boolean {
        if (old.isAtLeast != new.isAtLeast || old.isWeekly != new.isWeekly) return false
        val amountOk = if (old.isAtLeast) new.minutes >= old.minutes else new.minutes <= old.minutes
        // More apps make it easier to reach a time, and harder to stay under one.
        val (smaller, larger) = if (old.isAtLeast) new to old else old to new
        val targetsOk = larger.packages.containsAll(smaller.packages) && larger.websites.containsAll(smaller.websites)
        val daysOk = old.isWeekly || new.days.containsAll(old.days)
        val oldFirst = firstDay(old)
        val newFirst = firstDay(new)
        val startOk = oldFirst == null || (newFirst != null && newFirst <= oldFirst)
        val oldEnd = parseDay(old.endDay)
        val newEnd = parseDay(new.endDay)
        val endOk = newEnd == null || (oldEnd != null && newEnd >= oldEnd)
        val stakeOk = old.stakeText.isEmpty() ||
            (new.stakeText.contains(old.stakeText) && new.stakeSince <= old.stakeSince)
        return amountOk && targetsOk && daysOk && startOk && endOk && stakeOk &&
            isSameOrStricter(old.appStake, new.appStake)
    }

    /** Any other details count as weaker, since only the other app knows what they mean. */
    private fun isSameOrStricter(old: GoalAppStake?, new: GoalAppStake?): Boolean {
        if (old == null) return true
        if (new == null) return false
        return old.packageName == new.packageName && old.signingCertificates == new.signingCertificates &&
            old.stakeId == new.stakeId && old.payload == new.payload &&
            (new.isEveryMiss || !old.isEveryMiss) && new.since <= old.since
    }
}
