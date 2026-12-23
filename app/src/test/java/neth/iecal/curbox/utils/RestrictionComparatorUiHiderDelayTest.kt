package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionComparatorUiHiderDelayTest {
    private val max = SettingsChangeDelayConfig.MAX_DELAY_MINUTES

    private fun script(id: String, delay: Int? = null, password: String? = null) = UiHiderScript(
        id = id, packageName = "a.app", label = id, source = "hide(root())",
        isEnabled = true, passwordHash = password, changeDelayMinutes = delay
    )

    private fun config(vararg scripts: UiHiderScript) = UiHiderConfig(isActive = true, scripts = scripts.toList())

    private fun UiHiderConfig.off(id: String) =
        copy(scripts = scripts.map { if (it.id == id) it.copy(isEnabled = false) else it })

    @Test
    fun ownDelayWinsOverMainDelay() {
        assertEquals(10, RestrictionComparator.uiHiderScriptDelayMinutes(script("s", delay = 10), 720))
        assertEquals(720, RestrictionComparator.uiHiderScriptDelayMinutes(script("s"), 720))
    }

    @Test
    fun ownDelayWorksWhileMainDelayIsOff() {
        assertEquals(10, RestrictionComparator.uiHiderScriptDelayMinutes(script("s", delay = 10), 0))
    }

    @Test
    fun passwordWithoutDelayWaitsLongest() {
        assertEquals(max, RestrictionComparator.uiHiderScriptDelayMinutes(script("s", delay = 0, password = "h"), 0))
        assertEquals(max, RestrictionComparator.uiHiderScriptDelayMinutes(script("s", password = "h"), 0))
        assertEquals(0, RestrictionComparator.uiHiderScriptDelayMinutes(script("s", delay = 0), 720))
    }

    @Test
    fun turningOffWaitsForThatScriptOnly() {
        val old = config(script("quick", delay = 10), script("slow", delay = 1440))
        assertEquals(10, RestrictionComparator.uiHiderDelayMinutes(old, old.off("quick"), 720))
        assertEquals(1440, RestrictionComparator.uiHiderDelayMinutes(old, old.off("slow"), 720))
    }

    @Test
    fun turningFeatureOffWaitsForLongestScript() {
        val old = config(script("quick", delay = 10), script("slow", delay = 1440))
        assertEquals(1440, RestrictionComparator.uiHiderDelayMinutes(old, old.copy(isActive = false), 0))
    }

    @Test
    fun shorterOwnDelayIsWeaker() {
        val old = config(script("s", delay = 60))
        assertFalse(RestrictionComparator.uiHider(old, config(script("s", delay = 10)), 0))
        assertTrue(RestrictionComparator.uiHider(old, config(script("s", delay = 240)), 0))
        assertEquals(60, RestrictionComparator.uiHiderDelayMinutes(old, config(script("s", delay = 10)), 0))
    }

    @Test
    fun usingMainDelayWhenMainIsShorterIsWeaker() {
        val old = config(script("s", delay = 1440))
        assertFalse(RestrictionComparator.uiHider(old, config(script("s")), 720))
    }

    @Test
    fun newOrChangedPasswordIsWeakerWhenScriptHasAWait() {
        val old = config(script("s", delay = 60, password = "a"))
        assertFalse(RestrictionComparator.uiHider(old, config(script("s", delay = 60, password = "b")), 0))
        assertTrue(RestrictionComparator.uiHider(old, config(script("s", delay = 60, password = "a")), 0))
        assertFalse(RestrictionComparator.uiHider(config(script("s", delay = 60)), config(script("s", delay = 60, password = "a")), 0))
    }

    @Test
    fun scriptWithNoHurdleCanGainAny() {
        assertTrue(RestrictionComparator.uiHider(config(script("s", delay = 0)), config(script("s", delay = 0, password = "a")), 0))
    }

    @Test
    fun oldScriptsWithoutDelayFollowMainDelay() {
        val json = """{"id":"s","packageName":"a.app","source":"x","isEnabled":true}"""
        val parsed = com.google.gson.Gson().fromJson(json, UiHiderScript::class.java)
        assertEquals(null, parsed.changeDelayMinutes)
        assertEquals(720, RestrictionComparator.uiHiderScriptDelayMinutes(parsed, 720))
    }
}
