package neth.iecal.curbox.utils

import com.google.gson.Gson
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GoalAppStake
import neth.iecal.curbox.data.models.GoalOutcome
import neth.iecal.curbox.data.models.GoalRecord
import neth.iecal.curbox.data.models.GoalStakeProvider
import neth.iecal.curbox.data.models.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class GoalRulesTest {
    // 2026-12-21 is a Monday.
    private val daily = Goal(
        id = "g", name = "Read", packages = listOf("a.reader"), minutes = 30, createdDay = "2026-12-21"
    )
    private val weekly = daily.copy(isWeekly = true, minutes = 120)
    private val noon26 = LocalDateTime.of(2026, 12, 26, 12, 0)
    private val minute = 60_000L

    private fun day(text: String) = LocalDate.parse(text)
    private fun due(goal: Goal, through: String = "", now: LocalDateTime = noon26) =
        GoalRules.duePeriods(goal, through, now).map { it.start.toString() }

    @Test
    fun theDayItIsMadeDoesNotCount() {
        assertEquals(listOf("2026-12-22", "2026-12-23", "2026-12-24", "2026-12-25"), due(daily))
        assertEquals("2026-12-21", due(daily.copy(startDay = "2026-12-21")).first())
    }

    @Test
    fun eachDayIsJudgedOnce() {
        assertEquals(listOf("2026-12-25"), due(daily, through = "2026-12-24"))
        assertTrue(due(daily, through = "2026-12-25").isEmpty())
    }

    @Test
    fun aDayWaitsForTheLastMinutesToBeSaved() {
        assertTrue(due(daily, "2026-12-24", LocalDateTime.of(2026, 12, 26, 0, 10)).isEmpty())
        assertEquals(listOf("2026-12-25"), due(daily, "2026-12-24", LocalDateTime.of(2026, 12, 26, 0, 16)))
    }

    @Test
    fun onlyChosenWeekdaysCount() {
        // Tuesday and Friday
        assertEquals(listOf("2026-12-22", "2026-12-25"), due(daily.copy(days = listOf(2, 5))))
        // Sunday is stored as 0
        val sunday = daily.copy(days = listOf(0))
        assertEquals(day("2026-12-27"), GoalRules.nextPeriod(sunday, day("2026-12-26"))?.start)
    }

    @Test
    fun onlyFullWeeksCount() {
        val afterTwoWeeks = LocalDateTime.of(2027, 1, 5, 12, 0)
        assertEquals(listOf("2026-12-28"), due(weekly, now = afterTwoWeeks))
        assertEquals(
            listOf("2026-12-21", "2026-12-28"), due(weekly.copy(startDay = "2026-12-21"), now = afterTwoWeeks)
        )
        assertTrue(due(weekly.copy(endDay = "2027-01-02"), now = afterTwoWeeks).isEmpty())
        assertTrue(due(weekly, now = LocalDateTime.of(2027, 1, 3, 23, 0)).isEmpty())
    }

    @Test
    fun theLastDayCounts() {
        assertEquals("2026-12-23", due(daily.copy(endDay = "2026-12-23")).last())
        assertNull(GoalRules.nextPeriod(daily.copy(endDay = "2026-12-23"), day("2026-12-24")))
    }

    @Test
    fun meetsAtLeastAndAtMost() {
        assertEquals(GoalOutcome.MET, GoalRules.outcome(daily, 30 * minute, 0))
        assertEquals(GoalOutcome.MISSED, GoalRules.outcome(daily, 30 * minute - 1, 0))
        val atMost = daily.copy(isAtLeast = false)
        assertEquals(GoalOutcome.MET, GoalRules.outcome(atMost, 30 * minute, 0))
        assertEquals(GoalOutcome.MISSED, GoalRules.outcome(atMost, 31 * minute, 0))
    }

    @Test
    fun timeTheServiceWasOffCostsNothingWhenItMatters() {
        assertEquals(GoalOutcome.UNCHECKED, GoalRules.outcome(daily, 10 * minute, 20 * minute))
        assertEquals(GoalOutcome.MISSED, GoalRules.outcome(daily, 10 * minute, 5 * minute))
        assertEquals(GoalOutcome.UNCHECKED, GoalRules.outcome(daily.copy(isAtLeast = false), 0, 60 * minute))
    }

    @Test
    fun onlyTheFirstMissCostsTheText() {
        val goal = daily.copy(stakeText = "poem", stakeSince = "2026-12-22")
        val judged = GoalRules.duePeriods(goal, "", noon26).map { Triple(it, 0L, 0L) }
        val results = GoalRules.results(goal, judged)
        assertEquals(listOf(false, true, false, false), results.map { it.lostText })
        assertEquals("2026-12-25", GoalRules.addResults(GoalRecord("g"), results).judgedThrough)
        assertTrue(GoalRules.results(daily, judged).none { it.lostText })
    }

    @Test
    fun stricterGoalsApplyAtOnceAndEasierOnesWait() {
        fun ok(old: Goal, new: Goal) = GoalRules.isSameOrStricter(old, new)
        assertTrue(ok(daily, daily.copy(name = "New", minutes = 45)))
        assertFalse(ok(daily, daily.copy(minutes = 20)))
        assertFalse(ok(daily, daily.copy(packages = listOf("a.reader", "b.reader"))))
        assertFalse(ok(daily, daily.copy(days = listOf(1, 2))))
        assertFalse(ok(daily, daily.copy(endDay = "2026-12-30")))
        assertFalse(ok(daily, daily.copy(isAtLeast = false)))
        val atMost = daily.copy(isAtLeast = false)
        assertTrue(ok(atMost, atMost.copy(packages = listOf("a.reader", "b.reader"), minutes = 10)))
        assertFalse(ok(atMost, atMost.copy(minutes = 40)))
        assertFalse(ok(atMost, atMost.copy(packages = emptyList(), websites = listOf("a.com"))))
    }

    @Test
    fun theTextCannotBeSwappedOut() {
        val staked = daily.copy(stakeText = "my poem", stakeSince = "2026-12-22")
        assertTrue(GoalRules.isSameOrStricter(daily, staked))
        assertTrue(GoalRules.isSameOrStricter(staked, staked.copy(stakeText = "my poem and more")))
        assertFalse(GoalRules.isSameOrStricter(staked, staked.copy(stakeText = "x")))
        assertFalse(GoalRules.isSameOrStricter(staked, staked.copy(stakeText = "")))
        assertFalse(GoalRules.isSameOrStricter(staked, staked.copy(stakeSince = "2026-12-26")))
    }

    @Test
    fun deletingWaitsUntilTheLastDayIsJudged() {
        val ending = listOf(daily.copy(endDay = "2026-12-25"))
        assertFalse(RestrictionComparator.goals(listOf(daily), emptyList(), day("2026-12-26")))
        assertFalse(RestrictionComparator.goals(ending, emptyList(), day("2026-12-26")))
        assertTrue(RestrictionComparator.goals(ending, emptyList(), day("2026-12-27")))
    }

    @Test
    fun backupsLeaveOutTheText() {
        val settings = Settings(goals = listOf(daily.copy(stakeText = "my poem", stakeSince = "2026-12-22")))
        val bytes = SettingsBackupCodec.encode(settings)
        assertFalse(String(bytes).contains("my poem"))
        assertEquals("Read", SettingsBackupCodec.decode(bytes.inputStream()).goals.single().name)
    }

    @Test
    fun olderSettingsLoadWithoutGoals() {
        assertTrue(Gson().fromJson("{}", Settings::class.java).goals.isEmpty())
    }

    private val firstMiss = GoalAppStake(
        "mail.app", "mail", "Mail", listOf("cert"), payload = "a@example.com", since = "2026-12-22"
    )
    private val everyMiss = firstMiss.copy(isEveryMiss = true)

    private fun allMissed(goal: Goal) =
        GoalRules.results(goal, GoalRules.duePeriods(goal, "", noon26).map { Triple(it, 0L, 0L) })

    @Test
    fun anAppStakeCountsForTheFirstMissOrAllOfThem() {
        fun days(goal: Goal) = GoalRules.misses(goal, allMissed(goal)).map { it.startDay }
        assertEquals(listOf("2026-12-23"), days(daily.copy(appStake = firstMiss)))
        assertEquals(listOf("2026-12-23", "2026-12-24", "2026-12-25"), days(daily.copy(appStake = everyMiss)))
        assertTrue(days(daily).isEmpty())
    }

    @Test
    fun aDayThatCannotBeJudgedTellsNobody() {
        val goal = daily.copy(appStake = everyMiss)
        val judged = GoalRules.duePeriods(goal, "", noon26).map { Triple(it, 0L, 40 * minute) }
        assertTrue(GoalRules.misses(goal, GoalRules.results(goal, judged)).isEmpty())
    }

    @Test
    fun aMissCarriesWhatTheOtherAppNeeds() {
        val goal = daily.copy(appStake = firstMiss)
        val miss = GoalRules.misses(goal, allMissed(goal)).single()
        assertEquals("g.2026-12-23.2026-12-23", miss.id)
        assertEquals("a@example.com", miss.payload)
        assertEquals("mail.app", miss.packageName)
        assertEquals("Read", miss.goalName)
    }

    @Test
    fun onlyAStakeForTheFirstMissIsUsedUp() {
        val first = daily.copy(appStake = firstMiss, stakeText = "poem", stakeSince = "2026-12-22")
        val left = GoalRules.withoutUsedStakes(first, allMissed(first))
        assertNull(left.appStake)
        assertEquals("", left.stakeText)
        val every = daily.copy(appStake = everyMiss)
        assertEquals(every, GoalRules.withoutUsedStakes(every, allMissed(every)))
        // A waiting change that asks for every miss keeps its stake.
        assertEquals(everyMiss, GoalRules.withoutUsedStakes(every, allMissed(first)).appStake)
    }

    @Test
    fun looseningAnAppStakeWaits() {
        fun ok(old: GoalAppStake?, new: GoalAppStake?) =
            GoalRules.isSameOrStricter(daily.copy(appStake = old), daily.copy(appStake = new))
        assertTrue(ok(null, firstMiss))
        assertTrue(ok(firstMiss, everyMiss))
        assertTrue(ok(firstMiss, firstMiss.copy(label = "New name")))
        assertFalse(ok(everyMiss, firstMiss))
        assertFalse(ok(firstMiss, null))
        assertFalse(ok(firstMiss, firstMiss.copy(payload = "me@example.com")))
        assertFalse(ok(firstMiss, firstMiss.copy(packageName = "other.app")))
        assertFalse(ok(firstMiss, firstMiss.copy(since = "2026-12-26")))
    }

    @Test
    fun backupsLeaveOutAppStakes() {
        val goal = daily.copy(appStake = firstMiss)
        val settings = Settings(
            goals = listOf(goal),
            goalStakeProviders = listOf(GoalStakeProvider("mail.app", "mail", "Mail")),
            goalMisses = GoalRules.misses(goal, allMissed(goal))
        )
        val bytes = SettingsBackupCodec.encode(settings)
        assertFalse(String(bytes).contains("example.com"))
        val restored = SettingsBackupCodec.decode(bytes.inputStream())
        assertNull(restored.goals.single().appStake)
        assertTrue(restored.goalStakeProviders.isEmpty() && restored.goalMisses.isEmpty())
    }

    @Test
    fun goalsSavedBeforeAppStakesStillLoad() {
        val goal = Gson().fromJson("{\"id\":\"g\",\"stakeText\":\"poem\"}", Goal::class.java)
        assertNull(goal.appStake)
        assertEquals(60, goal.minutes)
    }
}
