package neth.iecal.curbox.utils

/**
 * A group's keywords that need a page's full address, for an app that can see it, see [SieveLink].
 * Whole websites are left out, since Curbox blocks those itself. [patterns] are regexes matched
 * against the address as [KeywordMatcher] normalizes it.
 */
data class PathRules(
    /** The websites the rules name, like "abc.com" or "*.abc.com". */
    val sites: Set<String>,
    val patterns: List<String>,
    /** Plain words matched anywhere in the address. */
    val words: List<String>
) {
    val isEmpty: Boolean get() = patterns.isEmpty() && words.isEmpty()

    /** Whether a rule is about part of [host], given without "www.". */
    fun namesSite(host: String): Boolean = sites.any { site ->
        val domain = site.removePrefix("*.")
        host == domain || (site != domain && host.endsWith(".$domain"))
    }

    companion object {
        val EMPTY = PathRules(emptySet(), emptyList(), emptyList())
        private const val END = "(?=$|[/?#])"

        fun of(keywords: Iterable<String>): PathRules {
            val sites = linkedSetOf<String>()
            val patterns = mutableListOf<String>()
            val words = mutableListOf<String>()
            for (input in keywords) {
                val keyword = input.trim()
                if (keyword.isEmpty()) continue
                if (keyword.startsWith("r:", ignoreCase = true)) {
                    val regex = keyword.substring(2)
                    if (runCatching { Regex(regex) }.isSuccess) patterns += regex
                    continue
                }
                val literal = KeywordMatcher.normalize(keyword)
                val isWildcard = keyword.contains('*') || keyword.contains('?')
                val host = literal.takeWhile { it !in "/?#" }
                val isWholeAddress = host.length == literal.length
                if (!isWholeAddress && host.contains('.') && !host.removePrefix("*.").contains('*')) sites += host
                when {
                    isWildcard -> patterns += KeywordMatcher.wildcardToRegex(literal).pattern
                    literal.startsWith("/") -> patterns += "^[^/]*" + Regex.escape(literal) + END
                    !isWholeAddress -> patterns += "^" + Regex.escape(literal) + END
                    !literal.contains('.') -> words += literal
                }
            }
            return PathRules(sites, patterns, words)
        }
    }
}
