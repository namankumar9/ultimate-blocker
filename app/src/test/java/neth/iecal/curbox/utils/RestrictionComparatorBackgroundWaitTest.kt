package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background wait clause of [RestrictionComparator.warningConfig]: true = same or stricter. */
class RestrictionComparatorBackgroundWaitTest {
    private val base = AppBlockerWarningScreenConfig()
    private val waiting = base.copy(isBackgroundWaitRequirementEnabled = true, backgroundWaitMinutes = 30)

    @Test
    fun `adding a wait is stricter and removing it is weaker`() {
        assertTrue(RestrictionComparator.warningConfig(base, waiting))
        assertFalse(RestrictionComparator.warningConfig(waiting, base))
    }

    @Test
    fun `only a longer wait is stricter`() {
        assertTrue(RestrictionComparator.warningConfig(waiting, waiting.copy(backgroundWaitMinutes = 31)))
        assertFalse(RestrictionComparator.warningConfig(waiting, waiting.copy(backgroundWaitMinutes = 29)))
    }

    @Test
    fun `switching from another task is weaker`() {
        val typing = base.copy(isTypingRequirementEnabled = true, typingSentence = "hello")
        assertFalse(RestrictionComparator.warningConfig(typing, waiting))
    }
}
