package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItem
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.appLabel
import neth.iecal.curbox.utils.DataStoreManager

class UiHiderViewModel(private val app: Application) : AndroidViewModel(app) {

    private val dataStoreManager = DataStoreManager(app)

    /** The parts and scripts to show, and the folder of each one that is in a folder. */
    val items: StateFlow<Pair<List<UiHiderItem>, Map<String, String>>> = dataStoreManager.settings
        .map { settings -> (parts(settings) + scripts(settings)) to settings.uiHiderFolders }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList<UiHiderItem>() to emptyMap())

    private fun parts(settings: Settings) = settings.blockedElements.map { element ->
        UiHiderItem(
            element.id,
            element.packageName,
            element.name.ifEmpty { app.getString(R.string.element_picker_unnamed) },
            app.appLabel(element.packageName),
            isScript = false,
            usedIn = settings.blockedAppGroups.filter { element.id in it.blockedElementIds }.map { it.name }
        )
    }

    private fun scripts(settings: Settings) = settings.uiHiderConfig.allScripts().map { script ->
        UiHiderItem(
            script.id,
            script.packageName,
            script.label.ifBlank { script.packageName.substringAfterLast('.') },
            app.getString(R.string.ui_hider_script_of_app, app.appLabel(script.packageName)),
            isScript = true,
            usedIn = settings.blockedAppGroups.filter { script.id in it.uiHiderScriptIds }.map { it.name } +
                settings.manualFocusGroups.filter { script.id in it.uiHiderScriptIds }.map { it.groupName }
        )
    }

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
