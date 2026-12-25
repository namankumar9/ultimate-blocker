package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionComparatorBlockedElementsTest {
    private val tab = BlockedElement(id = "tab", packageName = "a.app", label = "updates", leavesTab = true)
    private val ad = BlockedElement(id = "ad", packageName = "a.app", viewId = "a.app:id/ad")

    private fun allowed(old: List<BlockedElement>, new: List<BlockedElement>) =
        RestrictionComparator.blockedElements(old, new)

    @Test
    fun addingAndRestylingApplyRightAway() {
        assertTrue(allowed(listOf(tab), listOf(tab, ad)))
        assertTrue(allowed(listOf(tab), listOf(tab.copy(name = "New", isGreyedOut = true))))
    }

    @Test
    fun weakerChangesWait() {
        assertFalse(allowed(listOf(tab), emptyList()))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(isEnabled = false))))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(leavesTab = false))))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(label = "calls"))))
    }

    @Test
    fun aRuleThatIsOffCanBeDeleted() {
        assertTrue(allowed(listOf(tab.copy(isEnabled = false)), emptyList()))
    }

    @Test
    fun aNewRuleDoesNotWaitForAnotherRulesDeletion() {
        val result = RestrictionComparator.applyStricterGroups(
            GatedSettingsField.BLOCKED_ELEMENTS,
            Settings(blockedElements = listOf(tab)),
            Settings(blockedElements = listOf(ad))
        )
        assertEquals(listOf(tab, ad), result.blockedElements)
    }
}
