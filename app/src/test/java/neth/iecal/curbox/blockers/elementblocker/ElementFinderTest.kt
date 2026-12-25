package neth.iecal.curbox.blockers.elementblocker

import org.junit.Assert.assertEquals
import org.junit.Test

class ElementFinderTest {
    @Test
    fun countsDoNotChangeALabel() {
        assertEquals("updates", ElementFinder.labelKey("Updates"))
        assertEquals("updates", ElementFinder.labelKey("Updates, 3 new updates"))
        assertEquals("inbox", ElementFinder.labelKey("Inbox (12)"))
        assertEquals("likes", ElementFinder.labelKey("1,234 likes"))
    }

    @Test
    fun labelsWithoutLettersAreEmpty() {
        assertEquals("", ElementFinder.labelKey("1,234"))
        assertEquals("", ElementFinder.labelKey(null))
    }

    @Test
    fun labelStaysAPieceOfTheOriginalText() {
        assertEquals("level 3 boss", ElementFinder.labelKey("Level 3 boss"))
    }
}
