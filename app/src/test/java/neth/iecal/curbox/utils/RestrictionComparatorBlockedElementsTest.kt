package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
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

    private fun allowed(old: List<BlockedElement>, new: List<BlockedElement>, inForce: Set<String> = setOf("tab")) =
        RestrictionComparator.blockedElements(old, new, inForce)

    private fun group(id: String, vararg elementIds: String, isActive: Boolean = true) = AppGroup(
        id = id, isActive = isActive, blockedElementIds = elementIds.toList(), config = AppGroupConfig()
    )

    @Test
    fun addingAndRenamingApplyRightAway() {
        assertTrue(allowed(listOf(tab), listOf(tab, ad)))
        assertTrue(allowed(listOf(tab), listOf(tab.copy(name = "New"))))
        assertTrue(allowed(listOf(tab.copy(isGreyedOut = true)), listOf(tab)))
    }

    @Test
    fun weakerChangesWait() {
        assertFalse(allowed(listOf(tab), emptyList()))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(isGreyedOut = true))))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(leavesTab = false))))
        assertFalse(allowed(listOf(tab), listOf(tab.copy(label = "calls"))))
    }

    @Test
    fun aPartNoBlockUsesCanBeDeleted() {
        assertTrue(allowed(listOf(tab), emptyList(), inForce = emptySet()))
        val settings = Settings(
            blockedElements = listOf(tab), blockedAppGroups = listOf(group("off", "tab", isActive = false))
        )
        assertTrue(RestrictionComparator.isSameOrStricter(
            GatedSettingsField.BLOCKED_ELEMENTS, settings, settings.copy(blockedElements = emptyList())
        ))
    }

    @Test
    fun onlyBlocksThatUseALoosenedPartHoldTheChange() {
        val settings = Settings(
            blockedElements = listOf(tab, ad),
            blockedAppGroups = listOf(
                group("tabs", "tab"), group("ads", "ad"), group("off", "tab", isActive = false)
            )
        )
        fun holding(new: List<BlockedElement>) =
            RestrictionComparator.groupsLoosenedByElements(settings, new).map { it.id }
        assertEquals(listOf("tabs"), holding(listOf(ad)))
        assertEquals(listOf("tabs", "ads"), holding(emptyList()))
        assertEquals(emptyList<String>(), holding(listOf(tab.copy(name = "New"), ad)))
    }

    @Test
    fun takingAPartOutOfABlockLoosensIt() {
        val both = listOf(group("a", "tab", "ad"))
        assertFalse(RestrictionComparator.appGroups(both, listOf(group("a", "ad"))))
        assertTrue(RestrictionComparator.appGroups(listOf(group("a", "ad")), both))
    }

    @Test
    fun aNewPartDoesNotWaitForAnotherPartsDeletion() {
        val blocks = listOf(group("a", "tab"))
        val result = RestrictionComparator.applyStricterGroups(
            GatedSettingsField.BLOCKED_ELEMENTS,
            Settings(blockedElements = listOf(tab), blockedAppGroups = blocks),
            Settings(blockedElements = listOf(ad), blockedAppGroups = blocks)
        )
        assertEquals(listOf(tab, ad), result.blockedElements)
    }
}
