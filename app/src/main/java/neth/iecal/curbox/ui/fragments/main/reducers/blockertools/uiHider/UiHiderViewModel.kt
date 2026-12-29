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
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.utils.DataStoreManager

class UiHiderViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)

    val scripts: StateFlow<List<UiHiderScriptAdapter.Item>> = dataStoreManager.settings
        .map { settings ->
            settings.uiHiderConfig.allScripts().map { script ->
                UiHiderScriptAdapter.Item(
                    script,
                    settings.blockedAppGroups.filter { script.id in it.uiHiderScriptIds }.map { it.name } +
                        settings.manualFocusGroups.filter { script.id in it.uiHiderScriptIds }.map { it.groupName }
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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
