package neth.iecal.curbox.blockers

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGroupOverlapTest {
    private val simple = AppGroupOverlap.Group("simple", AppBlockerWarningScreenConfig(), 1L)
    private val waiting = AppGroupOverlap.Group(
        "waiting", AppBlockerWarningScreenConfig(isBackgroundWaitRequirementEnabled = true), 2L
    )

    @Test
    fun `a background wait leads and is never covered by a simpler warning`() {
        assertEquals("waiting", AppGroupOverlap.leader(listOf(simple, waiting)).id)
        assertEquals(listOf("simple"), AppGroupOverlap.combine(waiting, listOf(simple)).coveredGroupIds)
        assertTrue(AppGroupOverlap.combine(simple, listOf(waiting)).coveredGroupIds.isEmpty())
    }

    @Test
    fun `a password group is never unlocked by another warning`() {
        val password = AppGroupOverlap.Group(
            "password", AppBlockerWarningScreenConfig(isPasswordRequirementEnabled = true), 2L
        )
        assertEquals("password", AppGroupOverlap.leader(listOf(simple, password)).id)
        assertTrue(AppGroupOverlap.combine(simple, listOf(password)).coveredGroupIds.isEmpty())
        assertTrue(AppGroupOverlap.combine(waiting, listOf(password)).coveredGroupIds.isEmpty())
    }
}
