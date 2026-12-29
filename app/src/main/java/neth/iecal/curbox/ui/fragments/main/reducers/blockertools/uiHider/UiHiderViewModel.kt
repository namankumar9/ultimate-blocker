package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItem
import neth.iecal.curbox.utils.DataStoreManager

class UiHiderViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)

    /** The scripts to show, and the folder of each one that is in a folder. */
    val scripts: StateFlow<Pair<List<UiHiderItem>, Map<String, String>>> = dataStoreManager.settings
        .map { settings ->
            settings.uiHiderConfig.allScripts().map { script ->
                UiHiderItem(
                    script.id,
                    script.packageName,
                    script.label.ifBlank { script.packageName.substringAfterLast('.') },
                    script.packageName,
                    settings.blockedAppGroups.filter { script.id in it.uiHiderScriptIds }.map { it.name } +
                        settings.manualFocusGroups.filter { script.id in it.uiHiderScriptIds }.map { it.groupName }
                )
            } to settings.uiHiderFolders
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList<UiHiderItem>() to emptyMap())

    suspend fun liveSettings(): Settings = dataStoreManager.settings.first()

    /**
     * Every change is a transform applied inside DataStore's atomic read-modify-write, never a
     * whole-config snapshot from this ViewModel. The editor runs in its own activity with its own
     * ViewModel instance, so snapshot writes raced each other and dropped previously saved scripts.
     * [passwords] are the edit passwords typed for the groups that run the script.
     */
    suspend fun update(passwords: Map<String, String>, transform: (UiHiderConfig) -> UiHiderConfig) =
        dataStoreManager.updateUiHiderConfig(passwords, transform)

    fun newScriptId(): String = "uihider_${System.currentTimeMillis()}"

    /** Compile the source to surface syntax errors; returns the error message, or null if valid. */
    fun validate(source: String): String? = try {
        Parser.parse(source)
        null
    } catch (e: Exception) {
        e.message ?: "Invalid script"
    }
}
