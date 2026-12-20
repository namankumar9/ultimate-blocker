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
}
