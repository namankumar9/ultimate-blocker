package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import neth.iecal.curbox.blockers.uihider.ScriptPassword
import neth.iecal.curbox.blockers.uihider.UiHider
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.hardcoded.normalized
import neth.iecal.curbox.utils.DataStoreManager

class UiHiderViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)

    val config: StateFlow<UiHiderConfig> = dataStoreManager.settings
        .map { it.uiHiderConfig.normalized() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, UiHiderConfig())

    /**
     * Every change is a transform applied inside DataStore's atomic read-modify-write, never a
     * whole-config snapshot from this ViewModel. The editor runs in its own activity with its own
     * ViewModel instance, so snapshot writes raced each other and dropped previously saved scripts.
     */
    private suspend fun update(transform: (UiHiderConfig) -> UiHiderConfig) {
        dataStoreManager.updateUiHiderConfig(transform)
        requestRefresh()
    }

    /**
     * Like [update], but a correct script [password] applies the change right away instead of
     * waiting out the settings change delay. See [DataStoreManager.updateUiHiderConfigWithPassword].
     */
    private suspend fun update(scriptId: String?, password: String?, transform: (UiHiderConfig) -> UiHiderConfig) {
        if (password == null) {
            update(transform)
            return
        }
        dataStoreManager.updateUiHiderConfigWithPassword(scriptId, password, transform)
        requestRefresh()
    }

    private fun requestRefresh() {
        getApplication<Application>().sendBroadcast(
            Intent(UiHider.INTENT_ACTION_REFRESH_UI_HIDER).setPackage(getApplication<Application>().packageName)
        )
    }

    /** [password] unlocks any enabled protected script; see [isAnyProtectedPasswordCorrect]. */
    fun setIsActive(isActive: Boolean, password: String? = null) {
        viewModelScope.launch { update(null, password) { it.copy(isActive = isActive) } }
    }

    fun setScriptEnabled(id: String, enabled: Boolean, password: String? = null) {
        viewModelScope.launch {
            update(id, password) { config ->
                if (isPresetUiHiderScript(id)) {
                    val ids = if (enabled) (config.enabledPresetIds + id).distinct() else config.enabledPresetIds - id
                    config.copy(enabledPresetIds = ids)
                } else {
                    config.copy(scripts = config.scripts.map { if (it.id == id) it.copy(isEnabled = enabled) else it })
                }
            }
        }
    }

    /** Insert a new user script or replace an existing one with the same id. Presets are read only. */
    suspend fun upsertScript(script: UiHiderScript, password: String? = null) {
        if (isPresetUiHiderScript(script.id)) return
        update(script.id, password) { config ->
            val scripts = if (config.scripts.any { it.id == script.id }) {
                config.scripts.map { if (it.id == script.id) script else it }
            } else {
                config.scripts + script
            }
            config.copy(scripts = scripts)
        }
    }

    suspend fun deleteScript(id: String, password: String? = null) {
        update(id, password) { config -> config.copy(scripts = config.scripts.filterNot { it.id == id }) }
    }

    fun newScriptId(): String = "uihider_${System.currentTimeMillis()}"

    fun scriptById(id: String): UiHiderScript? = config.value.allScripts().find { it.id == id }

    /** True when [password] unlocks the given script (always true for unprotected scripts). */
    fun isScriptPasswordCorrect(id: String, password: String): Boolean {
        val script = scriptById(id) ?: return false
        return ScriptPassword.verify(id, password, script.passwordHash)
    }

    /** Enabled scripts that carry a password; disabling any of them (or the whole feature) needs it. */
    fun protectedEnabledScriptIds(): List<String> = config.value.allScripts()
        .filter { it.isEnabled && !it.passwordHash.isNullOrEmpty() }
        .map { it.id }

    /** True when [password] matches any enabled, password-protected script. */
    fun isAnyProtectedPasswordCorrect(password: String): Boolean =
        config.value.allScripts()
            .filter { it.isEnabled && !it.passwordHash.isNullOrEmpty() }
            .any { ScriptPassword.verify(it.id, password, it.passwordHash) }

    /** Compile the source to surface syntax errors; returns the error message, or null if valid. */
    fun validate(source: String): String? = try {
        Parser.parse(source)
        null
    } catch (e: Exception) {
        e.message ?: "Invalid script"
    }
}
