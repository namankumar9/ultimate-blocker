package neth.iecal.curbox.data.models

/**
 * A single user-authored UIHider script, bound to one app package. [source] is the raw script
 * text; it is compiled to an AST at runtime by the UiHider blocker.
 */
data class UiHiderScript(
    val id: String = "",
    val packageName: String = "",
    val label: String = "",
    val source: String = "",
    val isEnabled: Boolean = true,
    /**
     * SHA-256 hash (salted with the script id) of the password the user set on the editor screen.
     * Null or empty means the script is not password protected and can be disabled freely.
     * Only the hash is persisted, never the plaintext password.
     */
    val passwordHash: String? = null,
    /**
     * This script's own settings change delay in minutes. Null uses the main delay. Unlike the
     * main delay, it applies even while the main delay is switched off. Waiting it out is the
     * way past the password when the password is not at hand.
     */
    val changeDelayMinutes: Int? = null,
)

/**
 * Top-level configuration for the UIHider feature, stored in DataStore as part of Settings.
 * Scripts only run while [isActive] is true and the script's [UiHiderScript.isEnabled] is set.
 *
 * [scripts] holds only user-created scripts. The preset scripts ship in code
 * (DEFAULT_UIHIDER_SCRIPTS) and are never persisted; only the ids the user turned on are
 * stored in [enabledPresetIds], so preset source always comes from the current app version.
 */
data class UiHiderConfig(
    val isActive: Boolean = false,
    val scripts: List<UiHiderScript> = emptyList(),
    val enabledPresetIds: List<String> = emptyList()
)
