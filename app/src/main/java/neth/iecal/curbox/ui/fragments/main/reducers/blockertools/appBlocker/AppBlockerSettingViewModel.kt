package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.KeywordBlocker
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppList
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.allPackages
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.utils.AppGroupGate
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.RestrictionComparator
import neth.iecal.curbox.data.models.WebsiteListRef
import neth.iecal.curbox.data.models.holdsWeakerChanges
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.GroupUsage
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WebsiteLists
import neth.iecal.curbox.utils.activeWindow
import java.io.IOException
import java.util.Calendar
import java.util.UUID

class AppBlockerSettingViewModel(application: Application) : AndroidViewModel(application) {
    var currentUsageConfig: AppUsageConfig = AppUsageConfig(uniformLimit = 0)
    var currentTimeConfig: AppTimeConfig = AppTimeConfig.allDay()
    var warningScrnConfig: AppBlockerWarningScreenConfig = AppBlockerWarningScreenConfig()
    var currentLocationConfig: AppGroupLocationConfig = AppGroupLocationConfig()
    // Kept here instead of in fragment arguments because website lists can be very large.
    var selectedKeywords: LinkedHashSet<String> = linkedSetOf()
    var websiteLists: MutableList<WebsiteListRef> = mutableListOf()

    private val dataStoreManager = DataStoreManager(application)
    private val usageStats = UsageStatsHelper(application)

    /**
     * Time left in the current schedule before this group hits its usage limit, in millis.
     * Returns null while the group's schedule is not active. Usage is the combined
     * total of every app and website in the group, matching how the blockers compare it.
     */
    suspend fun getRemainingUsageMillis(group: AppGroup): Long? {
        if (group.warningScreenConfig.isOnOpenConfig) return null
        val config = group.config ?: return null
        val window = config.schedule.activeWindow() ?: return null

        val limitMillis = limitForToday(config.usage) * 60_000L
        val packages = group.allPackages(_appLists.value)
        val used = withContext(Dispatchers.IO) {
            GroupUsage.between(
                application,
                usageStats,
                packages,
                WebsiteLists.compile(application, group),
                window.startMs,
                minOf(System.currentTimeMillis(), window.endMs)
            )
        }
        return (limitMillis - used).coerceAtLeast(0L)
    }

    private fun limitForToday(config: AppUsageConfig): Long {
        return if (config.isDailyUniform) config.uniformLimit
        else config.dailyLimits[Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1]
    }

    /** The groups the user asked for, including changes that are still waiting. For editing. */
    private val _groups = MutableStateFlow<List<AppGroup>>(emptyList())
    val groups: StateFlow<List<AppGroup>> = _groups
    private val _appLists = MutableStateFlow<List<AppList>>(emptyList())
    val appLists: StateFlow<List<AppList>> = _appLists
    /** The parts of apps picked in UI Hider's Easy mode. */
    private val _blockedElements = MutableStateFlow<List<BlockedElement>>(emptyList())
    val blockedElements: StateFlow<List<BlockedElement>> = _blockedElements
    /** The UI Hider scripts a group can run. Empty in builds without UI Hider. */
    private val _uiHiderScripts = MutableStateFlow<List<UiHiderScript>>(emptyList())
    val uiHiderScripts: StateFlow<List<UiHiderScript>> = _uiHiderScripts
    /** See [Settings.uiHiderFolders]. */
    var uiHiderFolders: Map<String, String> = emptyMap()
        private set
    /** The groups as they work right now. For showing. */
    private val _listedGroups = MutableStateFlow<List<ListedGroup<AppGroup>>>(emptyList())
    val listedGroups: StateFlow<List<ListedGroup<AppGroup>>> = _listedGroups
    private val _temporaryDisableAvailable = MutableStateFlow(true)
    val temporaryDisableAvailable: StateFlow<Boolean> = _temporaryDisableAvailable
    init {
        viewModelScope.launch {
            dataStoreManager.liveAndRequested.collectLatest { settings ->
                _appLists.value = settings.requested.appLists
                _blockedElements.value = settings.live.blockedElements
                uiHiderFolders = settings.live.uiHiderFolders
                if (BuildConfig.SUPPORTS_UI_HIDER) {
                    _uiHiderScripts.value = settings.live.uiHiderConfig.allScripts()
                }
                _groups.value = settings.requested.blockedAppGroups
                _listedGroups.value = settings.appGroups()
            }
        }
        viewModelScope.launch {
            // This escape hatch must not become usable while enabling it is still pending.
            dataStoreManager.settings.collectLatest { settings ->
                _temporaryDisableAvailable.value =
                    !settings.holdsWeakerChanges(AntiUninstallBridge.isLocked(getApplication()))
            }
        }
    }

    private fun requestAppBlockerRefresh() {
        val intent = Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER)
        application.sendBroadcast(intent)
    }

    val blockUnsupportedBrowsers: StateFlow<Boolean> = dataStoreManager.settings
        .map { it.keywordBlockerConfig.isActive && it.keywordBlockerConfig.blockAllExceptSupported }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setBlockUnsupportedBrowsers(enabled: Boolean) = viewModelScope.launch {
        dataStoreManager.updateKeywordBlockerConfig {
            it.copy(isActive = it.isActive || enabled, blockAllExceptSupported = enabled)
        }
        application.sendBroadcast(Intent(KeywordBlocker.INTENT_ACTION_REFRESH_CONFIG))
    }
    /** [passwords] maps group ids to an edit password the user entered for this save. */
    private suspend fun persistGroups(newGroups: List<AppGroup>, passwords: Map<String, String> = emptyMap()) {
        dataStoreManager.updateAppGroups(newGroups, passwords)
        requestAppBlockerRefresh()
        // The save is done, so a cleanup that fails only leaves a file behind until the next one.
        try {
            dataStoreManager.deleteUnusedWebsiteLists()
        } catch (e: IOException) {
            Log.w("AppBlockerSettings", "Unable to delete unused website lists", e)
        }
    }

    /** Saves an imported list, ready to add to the group being edited. */
    suspend fun importWebsiteList(name: String, websites: Collection<String>): WebsiteListRef =
        withContext(Dispatchers.IO) { WebsiteLists.save(application, name, websites) }

    /** The websites typed into the group being edited, then those in its imported lists. */
    suspend fun allEditedWebsites(): List<String> = withContext(Dispatchers.IO) {
        selectedKeywords.toList() + websiteLists.flatMap { WebsiteLists.read(application, it.id) }
    }

    /** The group as it is enforced now, not as edited. Edit passwords are checked against this. */
    suspend fun liveGroup(groupId: String): AppGroup? =
        dataStoreManager.settings.first().blockedAppGroups.find { it.id == groupId }

    /**
     * True when saving [newGroup] (or deleting the group when null) would loosen the live
     * group, so it has to wait or needs the group's edit password.
     */
    suspend fun loosensGroup(groupId: String, newGroup: AppGroup?): Boolean {
        val live = dataStoreManager.settings.first()
        val proposed = live.copy(blockedAppGroups = AppGroupGate.withGroup(live.blockedAppGroups, groupId, newGroup))
        return !RestrictionComparator.isSameOrStricter(GatedSettingsField.APP_GROUPS, live, proposed)
    }

    fun updateGroups(newGroups: List<AppGroup>) = viewModelScope.launch {
        persistGroups(newGroups)
    }

    fun addGroup(group: AppGroup) = viewModelScope.launch {
        addGroupAndWait(group)
    }

    suspend fun addGroupAndWait(group: AppGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val updatedGroups = currentSettings.blockedAppGroups.toMutableList().apply { add(group) }
        persistGroups(updatedGroups)
    }

    suspend fun updateGroupById(updatedGroup: AppGroup, password: String? = null) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val updatedGroups = currentSettings.blockedAppGroups.toMutableList()
        val index = updatedGroups.indexOfFirst { it.id == updatedGroup.id }
        if (index != -1) {
            updatedGroups[index] = updatedGroup
            persistGroups(updatedGroups, password?.let { mapOf(updatedGroup.id to it) }.orEmpty())
        }
    }

    /**
     * Adds a copy of the group right below it. The copy starts turned off, so it blocks
     * nothing until the user turns it on.
     */
    suspend fun copyGroup(groupId: String, copyName: String) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val updatedGroups = currentSettings.blockedAppGroups.toMutableList()
        val index = updatedGroups.indexOfFirst { it.id == groupId }
        if (index == -1) return
        updatedGroups.add(index + 1, updatedGroups[index].copy(
            id = UUID.randomUUID().toString(),
            name = copyName,
            isActive = false,
            temporarilyDisabledUntilMs = 0L,
        ))
        persistGroups(updatedGroups)
    }

    suspend fun deleteGroup(groupId: String, password: String? = null) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val updatedGroups = currentSettings.blockedAppGroups.filterNot { it.id == groupId }
        persistGroups(updatedGroups, password?.let { mapOf(groupId to it) }.orEmpty())
    }

    /** The groups to ask an edit password for before saving [list]. Empty to save it as is. */
    suspend fun passwordGroupsForAppList(list: AppList): List<AppGroup> {
        val settings = dataStoreManager.liveAndRequested.first()
        val live = settings.live
        if (!live.askPasswordsForAppLists || live.settingsChangeDelayConfig2.isHeldByLock(settings.isLocked)) {
            return emptyList()
        }
        return AppGroupGate.passwordGroupsForAppList(live, settings.requested.appLists, list)
    }

    /**
     * Adds the list, or replaces the one with the same id. Removing apps may be delayed, unless
     * [passwords] holds the edit password of every group that makes it wait.
     */
    suspend fun saveAppList(list: AppList, passwords: Map<String, String> = emptyMap()) {
        dataStoreManager.saveAppList(list, passwords)
        requestAppBlockerRefresh()
    }

    /**
     * Deletes the list unless a group still links to it. Returns the names of those groups,
     * empty when the list was deleted. Unlinking happens in each group, where the change
     * delay already judges it.
     */
    suspend fun deleteAppList(listId: String): List<String> {
        val settings = dataStoreManager.settingsForEditing.first()
        val users = settings.blockedAppGroups.filter { listId in it.appListIds }.map { it.name }
        if (users.isNotEmpty()) return users
        dataStoreManager.updateAppLists(settings.appLists.filterNot { it.id == listId })
        requestAppBlockerRefresh()
        return emptyList()
    }

    /**
     * Whether turning [group] off is already guarded, by its edit password or by a delay it
     * must wait out, so its warning screen would only be a second hurdle.
     */
    fun turnOffIsGuarded(group: AppGroup): Boolean =
        group.editPasswordHash.isNotEmpty() ||
            (group.changeDelayMinutes ?: 0) > 0 ||
            (group.changeDelayMinutes == null && !temporaryDisableAvailable.value)

    /** [password] is the group's edit password, which lets a weaker change apply without waiting. */
    fun setGroupActive(groupId: String, isActive: Boolean, password: String? = null) {
        viewModelScope.launch {
            dataStoreManager.setAppGroupActive(groupId, isActive, password)
            requestAppBlockerRefresh()
        }
    }

    fun undoWaitingChange(groupId: String) {
        viewModelScope.launch { dataStoreManager.undoWaitingAppGroup(groupId) }
    }

    suspend fun hasWaitingChange(groupId: String): Boolean =
        dataStoreManager.liveAndRequested.first().appGroups()
            .any { it.group.id == groupId && it.waiting != null }

    fun temporarilyDisableGroup(groupId: String, durationMinutes: Long, password: String? = null) {
        viewModelScope.launch {
            if (dataStoreManager.temporarilyDisableAppGroup(groupId, durationMinutes, password)) {
                requestAppBlockerRefresh()
            }
        }
    }
}
