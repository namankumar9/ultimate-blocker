package neth.iecal.curbox.data.models

data class BrowserUrlBarInfo(
    val displayUrlBarId: String,
    // Sheets that show their own site over the page, such as Chrome's "Preview page".
    // Checked first, because the URL bar behind them can still be found.
    val overlayUrlBarIds: List<String> = emptyList(),
    // Edge is read only when the user turns on KeywordBlocker.supportEdge. While the user types,
    // Edge fills in a site it guesses, such as "mail.google.com" after "m", so its bar is also
    // ignored until the user leaves it.
    val isEdge: Boolean = false,
)
