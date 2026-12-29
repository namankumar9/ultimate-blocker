package neth.iecal.curbox.data.models

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiHiderMigrationTest {
    private fun script(id: String, delay: Int? = null, password: String? = null, isEnabled: Boolean = true) =
        UiHiderScript(id, "a.app", id, "hide(root())", isEnabled, password, delay)

    private fun settings(vararg scripts: UiHiderScript, presets: List<String> = emptyList(), mainDelay: Int = 0) = Settings(
        uiHiderConfig = UiHiderConfig(scripts.toList(), isActive = true, enabledPresetIds = presets),
        settingsChangeDelayConfig2 = SettingsChangeDelayConfig(isEnabled = mainDelay > 0, delayMinutes = mainDelay)
    )

    private fun Settings.delayOf(scriptId: String) = groupsRunningScript(scriptId).single().changeDelayMinutes

    @Test
    fun scriptsThatWereOnMoveIntoABlockThatAlwaysBlocks() {
        val moved = settings(script("on"), script("off", isEnabled = false), presets = listOf("ig_feed"))
            .moveUiHiderScriptsIntoAppGroups()
        val group = moved.blockedAppGroups.single()
        assertEquals(setOf("on", "ig_feed"), group.uiHiderScriptIds.toSet())
        assertTrue(group.isActive)
        assertEquals(AppTimeConfig.allDay(), group.config?.schedule)
        assertTrue(group.warningScreenConfig.isProceedDisabled)
        assertFalse(moved.uiHiderConfig.isActive)
        assertEquals(listOf("on", "off"), moved.uiHiderConfig.scripts.map { it.id })
    }

    @Test
    fun eachDifferentWaitGetsItsOwnBlock() {
        val moved = settings(script("main"), script("a", delay = 60), script("b", delay = 60), script("c", delay = 1440))
            .moveUiHiderScriptsIntoAppGroups()
        assertEquals(3, moved.blockedAppGroups.size)
        assertNull(moved.delayOf("main"))
        assertEquals(60, moved.delayOf("a"))
        assertEquals(moved.groupsRunningScript("a"), moved.groupsRunningScript("b"))
        assertEquals(1440, moved.delayOf("c"))
    }

    @Test
    fun aPasswordBecomesTheWaitItHadWithoutThePassword() {
        val max = SettingsChangeDelayConfig.MAX_DELAY_MINUTES
        val scripts = arrayOf(script("own", 60, "h"), script("none", 0, "h"), script("main", null, "h"))
        val withoutMain = settings(*scripts).moveUiHiderScriptsIntoAppGroups()
        assertEquals(60, withoutMain.delayOf("own"))
        assertEquals(max, withoutMain.delayOf("none"))
        assertEquals(max, withoutMain.delayOf("main"))
        assertEquals(720, settings(*scripts, mainDelay = 720).moveUiHiderScriptsIntoAppGroups().delayOf("main"))
        assertTrue(withoutMain.uiHiderConfig.scripts.all { it.passwordHash == null && it.changeDelayMinutes == null })
    }

    @Test
    fun nothingMovesWhenUiHiderWasOffOrAlreadyMoved() {
        val off = settings(script("on")).let { it.copy(uiHiderConfig = it.uiHiderConfig.copy(isActive = false)) }
        assertEquals(off, off.moveUiHiderScriptsIntoAppGroups())
        val moved = settings(script("on")).moveUiHiderScriptsIntoAppGroups()
        assertEquals(moved, moved.moveUiHiderScriptsIntoAppGroups())
    }

    @Test
    fun settingsFromOlderVersionsStillLoad() {
        val json = """{"uiHiderConfig":{"isActive":true,"scripts":[{"id":"s","packageName":"a.app","source":"x"}]},
            "blockedAppGroups":[{"id":"g"}]}"""
        val moved = Gson().fromJson(json, Settings::class.java).moveUiHiderScriptsIntoAppGroups()
        assertEquals(emptyList<String>(), moved.blockedAppGroups.first().uiHiderScriptIds)
        assertEquals(listOf("s"), moved.blockedAppGroups.last().uiHiderScriptIds)
    }
}
