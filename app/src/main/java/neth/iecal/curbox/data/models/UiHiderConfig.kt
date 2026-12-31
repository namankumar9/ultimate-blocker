package neth.iecal.curbox.data.models

/**
 * A single user-authored UIHider script, bound to one app package. [source] is the raw script
 * text; it is compiled to an AST at runtime by the UiHider blocker. It runs only while an App
 * Pause group that lists it in [AppGroup.uiHiderScriptIds] blocks, or during a focus session of
 * a group that picked it.
 */
data class UiHiderScript(
    val id: String = "",
    val packageName: String = "",
    val label: String = "",
    val source: String = "",
    // Kept only so settings written by older versions can be migrated, see moveUiHiderScriptsIntoAppGroups.
    val isEnabled: Boolean = true,
    val passwordHash: String? = null,
    val changeDelayMinutes: Int? = null,
    /** The user's or an AI's own words about the item, such as the request it was made from. Changes nothing it does. */
    val notes: String = "",
) {
    fun hasSameEffect(other: UiHiderScript): Boolean =
        packageName == other.packageName && source == other.source
}

/**
 * The user's UIHider scripts, stored in DataStore as part of Settings. The preset scripts ship in
 * code (DEFAULT_UIHIDER_SCRIPTS) and are never persisted, so their source always comes from the
 * current app version.
 */
data class UiHiderConfig(
    val scripts: List<UiHiderScript> = emptyList(),
    // Kept only so settings written by older versions can be migrated, see moveUiHiderScriptsIntoAppGroups.
    val isActive: Boolean = false,
    val enabledPresetIds: List<String> = emptyList()
)

/** The groups that enforce now, or come back by themselves, and run script [scriptId]. */
fun Settings.groupsRunningScript(scriptId: String): List<AppGroup> = blockedAppGroups.filter {
    (it.isActive || it.temporarilyDisabledUntilMs > 0L) && scriptId in it.uiHiderScriptIds
}
