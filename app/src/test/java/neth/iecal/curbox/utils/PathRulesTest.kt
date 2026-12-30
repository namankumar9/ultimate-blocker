package neth.iecal.curbox.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PathRulesTest {

    // How Sieve matches: see LinkedRules there.
    private fun matches(rules: PathRules, url: String): Boolean {
        val address = KeywordMatcher.normalize(url)
        return rules.patterns.any { Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(address) } ||
            rules.words.any { address.contains(it) }
    }

    @Test
    fun matchesWhatTheKeywordBlockerMatches() {
        val keywords = listOf(
            "abc.com/xyz", "https://www.Abc.com/xyz/", "/shorts", "reddit.com/r/*", "*.reddit.com/r/*",
            "google.com/search?q=cats", "r:(?:shorts|reels)$", "youtube", "a.com/b.c"
        )
        val urls = listOf(
            "https://abc.com", "https://www.abc.com/xyz", "https://abc.com/xyz/1", "https://abc.com/xyzzy",
            "https://abc.com/xyz?a=1", "https://m.abc.com/xyz", "https://youtube.com/shorts/1", "https://b.com/a/shorts",
            "https://reddit.com/r/x", "https://old.reddit.com/r/x", "https://reddit.com/user/x",
            "https://google.com/search?q=cats", "https://google.com/search?q=dogs", "https://c.com/reels",
            "https://d.com/?q=youtube", "https://a.com/b.c", "https://a.com/bxc"
        )
        for (keyword in keywords) for (url in urls) assertEquals(
            "$keyword on $url",
            KeywordMatcher.matchesPatterns(KeywordMatcher.compileKeywords(listOf(keyword)), url),
            matches(PathRules.of(listOf(keyword)), url)
        )
    }

    @Test
    fun namesTheSitesToWatch() {
        val rules = PathRules.of(listOf("https://www.abc.com/xyz", "*.reddit.com/r/*", "/shorts", "whole.com", "*x*.com/a"))
        assertEquals(setOf("abc.com", "*.reddit.com"), rules.sites)
        assertTrue(rules.namesSite("abc.com"))
        assertFalse(rules.namesSite("m.abc.com"))
        assertTrue(rules.namesSite("reddit.com"))
        assertTrue(rules.namesSite("old.reddit.com"))
        assertFalse(rules.namesSite("notreddit.com"))
    }

    @Test
    fun wholeWebsitesAreLeftOut() {
        assertTrue(PathRules.of(listOf("abc.com", "https://www.abc.com/", " ")).isEmpty)
    }
}
