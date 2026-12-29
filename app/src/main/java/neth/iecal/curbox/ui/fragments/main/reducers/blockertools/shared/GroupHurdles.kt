package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import androidx.fragment.app.Fragment
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.GroupPasswordPrompt
import neth.iecal.curbox.utils.RestrictionComparator

/**
 * Makes the user pass the hurdles of App Pause groups before something they use is loosened, such
 * as a part of an app or a UIHider script. Create it as a fragment property, like [DisableWarningGate].
 */
class GroupHurdles(private val fragment: Fragment) {

    private val warningGate = DisableWarningGate(fragment)

    /**
     * Asks for what each of [groups] asks for before it can be loosened: its edit password, or
     * its warning screen when no wait holds the change. [onPassed] gets the typed passwords.
     */
    fun pass(
        live: Settings,
        groups: List<AppGroup>,
        passwords: Map<String, String> = emptyMap(),
        onPassed: (Map<String, String>) -> Unit
    ) {
        val group = groups.firstOrNull() ?: return onPassed(passwords)
        val rest = groups.drop(1)
        when {
            group.editPasswordHash.isNotEmpty() -> GroupPasswordPrompt.show(
                fragment.requireContext(),
                fragment.layoutInflater,
                group.editPasswordHash,
                fragment.getString(R.string.group_password_edit_message, group.name),
                onPassword = { pass(live, rest, passwords + (group.id to it), onPassed) },
                onWait = { pass(live, rest, passwords, onPassed) }
            )
            isHeldByWait(live, group) -> pass(live, rest, passwords, onPassed)
            else -> warningGate.launch(
                Constants.WARNING_SCREEN_MODE_APP_BLOCKER, group.id, group.warningScreenConfig
            ) { pass(live, rest, passwords, onPassed) }
        }
    }

    private fun isHeldByWait(live: Settings, group: AppGroup): Boolean {
        val config = live.settingsChangeDelayConfig2
        return config.isHeldByLock(AntiUninstallBridge.isLocked(fragment.requireContext())) ||
            RestrictionComparator.groupDelayMinutes(group, RestrictionComparator.mainDelayMinutes(config)) > 0
    }
}
