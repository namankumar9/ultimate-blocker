package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionComparatorUiHiderTest {
    private val feed = UiHiderScript(id = "feed", packageName = "a.app", label = "Feed", source = "hide(root())")
    private val stories = UiHiderScript(id = "stories", packageName = "a.app", source = "back()")

    private fun config(vararg scripts: UiHiderScript) = UiHiderConfig(scripts = scripts.toList())

    private fun group(id: String, vararg scriptIds: String, isActive: Boolean = true) = AppGroup(
        id = id, isActive = isActive, uiHiderScriptIds = scriptIds.toList(), config = AppGroupConfig()
    )

    private fun allowed(old: UiHiderConfig, new: UiHiderConfig, inForce: Set<String> = setOf("feed")) =
        RestrictionComparator.uiHider(old, new, inForce)

    @Test
    fun addingAndRenamingApplyRightAway() {
        assertTrue(allowed(config(feed), config(feed.copy(label = "New"), stories)))
    }

    @Test
    fun writingNotesAppliesRightAway() {
        assertTrue(allowed(config(feed), config(feed.copy(notes = "Hide the feed"))))
    }

    @Test
    fun editingOrDeletingAScriptInUseWaits() {
        assertFalse(allowed(config(feed), config()))
        assertFalse(allowed(config(feed), config(feed.copy(source = "log(1)"))))
        assertFalse(allowed(config(feed), config(feed.copy(packageName = "b.app"))))
    }

    @Test
    fun aScriptNoActiveBlockUsesCanBeDeleted() {
        val settings = Settings(
            uiHiderConfig = config(feed), blockedAppGroups = listOf(group("off", "feed", isActive = false))
        )
        assertTrue(RestrictionComparator.isSameOrStricter(
            GatedSettingsField.UI_HIDER, settings, settings.copy(uiHiderConfig = config())
        ))
    }

    @Test
    fun onlyBlocksThatUseALoosenedScriptHoldTheChange() {
        val settings = Settings(
            uiHiderConfig = config(feed, stories),
            blockedAppGroups = listOf(
                group("a", "feed", "ig_feed"), group("b", "stories"), group("off", "feed", isActive = false)
            )
        )
        fun holding(new: UiHiderConfig) =
            RestrictionComparator.groupsLoosenedByScripts(settings, new).map { it.id }
        assertEquals(listOf("a"), holding(config(stories)))
        assertEquals(listOf("a", "b"), holding(config()))
        assertEquals(emptyList<String>(), holding(config(feed.copy(label = "New"), stories)))
    }

    @Test
    fun takingAScriptOutOfABlockLoosensIt() {
        val both = listOf(group("a", "feed", "stories"))
        assertFalse(RestrictionComparator.appGroups(both, listOf(group("a", "feed"))))
        assertTrue(RestrictionComparator.appGroups(listOf(group("a", "feed")), both))
    }
}
