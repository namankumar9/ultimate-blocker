package neth.iecal.curbox.data.models

data class KeywordBlocker(
    val isActive: Boolean = false,
    val keywordGroups: List<KeywordGroup> = emptyList(),
    val blockAllExceptSupported: Boolean = false,
    /**
     * Reads Microsoft Edge's address bar, so website blocks work there. Off, Edge is not read at
     * all, as before Edge was supported. See [BrowserUrlBarInfo.isEdge]. Turning it off waits.
     */
    val supportEdge: Boolean = false
)

data class KeywordGroup(
    val id: String = "",
    val name: String = "name",
    val selectedKeywords: List<String> = listOf(),
    val config: ScheduledUsageConfig? = null,
    val isActive: Boolean = false,
    val temporarilyDisabledUntilMs: Long = 0L,
    val warningScreenConfig: AppBlockerWarningScreenConfig = AppBlockerWarningScreenConfig(),
    // Kept only so settings written by older versions can be migrated.
    @Deprecated("Use config")
    val blockingType: AppBlockingType = AppBlockingType.Usage,
    @Deprecated("Use config")
    val setting: String = "",
    @Deprecated("Use config")
    val linkedTimeGroupId: String? = null,
)
