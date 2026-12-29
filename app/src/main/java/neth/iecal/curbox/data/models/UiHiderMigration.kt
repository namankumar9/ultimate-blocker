package neth.iecal.curbox.data.models

import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.normalized
import neth.iecal.curbox.utils.RestrictionComparator

private const val MOVED_GROUP_ID_PREFIX = "ui_hider_scripts_"

/**
 * UIHider scripts used to have their own switches, passwords, and change delays. Now the groups in
 * [Settings.blockedAppGroups] decide when they run, so this moves the scripts that were on into
 * groups that always block, one for each different wait. Safe to run more than once.
 *
 * Script passwords cannot be carried over, since groups hash theirs in another way. Such a script
 * keeps the wait it had without its password. The groups cannot be unlocked, like the scripts before.
 */
fun Settings.moveUiHiderScriptsIntoAppGroups(): Settings {
    if (!uiHiderConfig.isActive) return this
    val mainDelay = RestrictionComparator.mainDelayMinutes(settingsChangeDelayConfig2)
    val existingIds = blockedAppGroups.map(AppGroup::id).toSet()
    val moved = uiHiderConfig.allScripts()
        .filter { it.isEnabled }
        .groupBy { it.groupChangeDelay(mainDelay) }
        .map { (delay, scripts) ->
            AppGroup(
                id = MOVED_GROUP_ID_PREFIX + (delay ?: "main"),
                name = scripts.singleOrNull()?.label?.ifBlank { null } ?: "UI Hider",
                uiHiderScriptIds = scripts.map { it.id },
                config = AppGroupConfig(usage = AppUsageConfig(uniformLimit = 0)),
                isActive = true,
                warningScreenConfig = AppBlockerWarningScreenConfig(
                    message = emptyList(), isProceedDisabled = true, proceedDelayInSecs = 0
                ),
                changeDelayMinutes = delay
            )
        }
    return copy(
        blockedAppGroups = blockedAppGroups + moved.filter { it.id !in existingIds },
        uiHiderConfig = uiHiderConfig.withoutOldSwitches()
    )
}

/** Clears what older versions stored about when each script runs. */
fun UiHiderConfig.withoutOldSwitches(): UiHiderConfig = UiHiderConfig(
    scripts = normalized().scripts.map { it.copy(isEnabled = true, passwordHash = null, changeDelayMinutes = null) }
)

/** Null follows the main delay. A script with a password and no wait at all waited the longest one. */
private fun UiHiderScript.groupChangeDelay(mainDelay: Int): Int? {
    if (passwordHash.isNullOrEmpty()) return changeDelayMinutes
    return (changeDelayMinutes ?: mainDelay).takeIf { it > 0 } ?: SettingsChangeDelayConfig.MAX_DELAY_MINUTES
}
