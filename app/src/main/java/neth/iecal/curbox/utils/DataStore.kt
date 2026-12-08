package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.ExternalUnlockCondition
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.datastore.core.DataMigration
import androidx.datastore.core.MultiProcessDataStoreFactory
import androidx.datastore.core.Serializer
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.ScriptPassword
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.KeywordBlocker
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.PendingSettingsChange
import neth.iecal.curbox.data.models.PomodoroState
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.SettingsChangeDelayPrefs
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.data.models.upgradeLegacyKeywordGroupConfigs
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.hardcoded.normalized
import neth.iecal.curbox.services.AppGroupAutostartJob
import neth.iecal.curbox.services.TemporaryGroupDisableJob
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Type
import kotlin.jvm.java

class GsonSerializer<T>(
    private val gson: Gson,
    private val type: Type,
    override val defaultValue: T
) : Serializer<T> {

    override suspend fun readFrom(input: InputStream): T {
        return try {
            gson.fromJson<T>(input.readBytes().decodeToString(), type)
                ?: throw IOException("Settings file is empty or null")
        } catch (e: JsonParseException) {
            // A failed read must block updates, not replace the saved settings with defaults.
            throw IOException("Unable to read settings", e)
        }
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(gson.toJson(t).toByteArray())
    }
}

private class ScheduledUsageConfigMigration(
    private val gson: Gson
) : DataMigration<Settings> {
    override suspend fun shouldMigrate(currentData: Settings): Boolean {
        if (currentData.blockedAppGroups.any { it.config == null }) return true
        if (currentData.keywordBlockerConfig.keywordGroups.any { it.config == null }) return true
        return currentData.settingsChangeDelayConfig2.pendingChanges.any {
            pendingChangeNeedsMigration(it) || isWholeListAppGroupsChange(it)
        }
    }

    override suspend fun migrate(currentData: Settings): Settings {
        val upgradedPending = currentData.settingsChangeDelayConfig2.pendingChanges.map { change ->
            when (change.field) {
                GatedSettingsField.APP_GROUPS.name -> {
                    if (change.itemId.isNotEmpty()) return@map change
                    val groups = parseAppGroups(change.newValueJson) ?: return@map change
                    change.copy(
                        newValueJson = gson.toJson(groups.upgradeLegacyAppGroupConfigs(gson))
                    )
                }
                GatedSettingsField.KEYWORD_BLOCKER.name -> {
                    val config = parseKeywordBlocker(change.newValueJson) ?: return@map change
                    change.copy(
                        newValueJson =
                            gson.toJson(config.upgradeLegacyKeywordGroupConfigs(gson))
                    )
                }
                else -> change
            }
        }
        val liveGroups = currentData.blockedAppGroups.upgradeLegacyAppGroupConfigs(gson)
        // App groups now wait one group at a time. Split an older whole-list waiting change.
        val perGroupPending = upgradedPending.flatMap { change ->
            if (isWholeListAppGroupsChange(change)) AppGroupGate.splitLegacyPending(change, liveGroups, gson)
            else listOf(change)
        }
        return currentData.copy(
            blockedAppGroups = liveGroups,
            keywordBlockerConfig =
                currentData.keywordBlockerConfig.upgradeLegacyKeywordGroupConfigs(gson),
            settingsChangeDelayConfig2 = currentData.settingsChangeDelayConfig2.copy(
                pendingChanges = perGroupPending
            )
        )
    }

    private fun isWholeListAppGroupsChange(change: PendingSettingsChange) =
        change.field == GatedSettingsField.APP_GROUPS.name && change.itemId.isEmpty()

    override suspend fun cleanUp() = Unit

    private fun pendingChangeNeedsMigration(change: PendingSettingsChange): Boolean =
        when (change.field) {
            GatedSettingsField.APP_GROUPS.name -> change.itemId.isEmpty() &&
                parseAppGroups(change.newValueJson)?.any { it.config == null } == true
            GatedSettingsField.KEYWORD_BLOCKER.name ->
                parseKeywordBlocker(change.newValueJson)
                    ?.keywordGroups
                    ?.any { it.config == null } == true
            else -> false
        }

    private fun parseAppGroups(json: String): List<AppGroup>? = runCatching {
        gson.fromJson<List<AppGroup>>(json, object : TypeToken<List<AppGroup>>() {}.type)
    }.getOrNull()

    private fun parseKeywordBlocker(json: String): KeywordBlocker? = runCatching {
        gson.fromJson(json, KeywordBlocker::class.java)
    }.getOrNull()
}

class DataStoreManager(private val context: Context) {
    private val gson = Gson()

    companion object {
        @Volatile
        private var INSTANCE: androidx.datastore.core.DataStore<Settings>? = null

        fun getSettingsDataStore(context: Context, gson: Gson): androidx.datastore.core.DataStore<Settings> {
            // Double checked locking: the inner re-check is essential. Without it,
            // two threads racing the first access each build a DataStore for the
            // same file, which crashes with "There are multiple DataStores active
            // for the same file". This is easy to hit on a cold start (e.g. right
            // after a reinstall) when several coroutines touch settings at once.
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MultiProcessDataStoreFactory.create(
                    serializer = GsonSerializer(
                        gson = gson,
                        type = Settings::class.java,
                        defaultValue = Settings()
                    ),
                    migrations = listOf(ScheduledUsageConfigMigration(gson)),
                    produceFile = { File(context.applicationContext.filesDir, "datastore/settings.json") }
                ).also { INSTANCE = it }
            }
        }
    }

    private val settingsDataStore = getSettingsDataStore(context, gson)

    val settings = settingsDataStore.data

    /**
     * The values the user has requested, including changes still waiting for their deadline.
     * Settings editors should use this flow; blockers must keep using [settings].
     */
    val settingsForEditing = settings.map(::overlayPendingChanges).flowOn(Dispatchers.Default)

    suspend fun restoreSettingsDuringOnboarding(backup: Settings) {
        OnboardingState.restore(context) {
            val restored = SettingsBackupCodec.forDevice(
                backup,
                supportsUiHider = neth.iecal.curbox.BuildConfig.SUPPORTS_UI_HIDER,
                supportsGrayscale = neth.iecal.curbox.BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS
            )
            settingsDataStore.updateData { restored }
        }
        schedulePendingChanges()
        restoreDueTemporaryAppGroups()
    }

    suspend fun registerExternalUnlockCondition(condition: ExternalUnlockCondition) {
        settingsDataStore.updateData { current ->
            val existing = current.externalUnlockConditions.find {
                it.packageName == condition.packageName && it.id == condition.id
            }
            require(existing == null || existing == condition) { "Condition ids are immutable" }
            require(existing != null || current.externalUnlockConditions.count {
                it.packageName == condition.packageName
            } < 50) { "Too many conditions" }
            if (existing != null) current else current.copy(
                externalUnlockConditions = current.externalUnlockConditions + condition
            )
        }
    }

    suspend fun removeExternalUnlockCondition(packageName: String, id: String) {
        settingsDataStore.updateData { current ->
            current.copy(externalUnlockConditions = current.externalUnlockConditions.filterNot {
                it.packageName == packageName && it.id == id
            })
        }
    }

    /**
     * Saves the app groups as an editor shows them. Each group goes through the settings change
     * delay on its own, with its own wait. See [AppGroupGate].
     *
     * [passwords] maps group ids to the edit password the user typed for them. A correct one
     * lets that group's weaker change apply without waiting.
     */
    suspend fun updateAppGroups(
        newGroups: List<AppGroup>,
        passwords: Map<String, String> = emptyMap(),
    ): Unit = withContext(Dispatchers.Default) {
        var outcome = AppGroupGate.Outcome()
        settingsDataStore.updateData { current ->
            val result = AppGroupGate.apply(
                current, overlayPendingChanges(current), newGroups, System.currentTimeMillis(), gson, passwords
            )
            outcome = result.outcome
            result.settings
        }
        schedulePendingChanges()
        scheduleAutostarts()
        val field = GatedSettingsField.APP_GROUPS
        val deferred = outcome.deferred
        if (outcome.appliedOverWaiting) {
            notifyAppliedOverWaiting(field)
        } else if (deferred != null) {
            notifyChangeDeferred(
                field, deferred.appliesAtMs, outcome.replacedExisting, outcome.tamperGated,
                outcome.keptTimer, deferred.itemId
            )
        } else if (outcome.droppedPending) {
            notifyPendingChangeDropped(field)
        }
    }

    enum class PasswordApplyResult { APPLIED, HELD_BY_TAMPER, WRONG_PASSWORD, NOT_WAITING }

    /**
     * Lands the waiting change of App Pause group [groupId] now, if [password] is the group's
     * edit password. "Require tamper protection off" still holds it until tamper protection
     * is off.
     */
    suspend fun applyWaitingGroupChangeWithPassword(groupId: String, password: String): PasswordApplyResult =
        withContext(Dispatchers.Default) {
            var result = PasswordApplyResult.NOT_WAITING
            settingsDataStore.updateData { current ->
                val config = current.settingsChangeDelayConfig2
                val pending = config.pendingChanges.find { AppGroupGate.isForGroup(it, groupId) }
                if (pending == null) {
                    result = PasswordApplyResult.NOT_WAITING
                    return@updateData current
                }
                if (groupId !in AppGroupGate.unlockedGroups(current, mapOf(groupId to password))) {
                    result = PasswordApplyResult.WRONG_PASSWORD
                    return@updateData current
                }
                val now = System.currentTimeMillis()
                if (config.requireTamperProtectionOff && current.antiUninstallConfig2.isEnabled) {
                    result = PasswordApplyResult.HELD_BY_TAMPER
                    return@updateData current.copy(settingsChangeDelayConfig2 = config.copy(
                        pendingChanges = config.pendingChanges.map {
                            if (it === pending) it.copy(appliesAtMs = minOf(it.appliesAtMs, now)) else it
                        }
                    ))
                }
                val groups = AppGroupGate.applyPending(current.blockedAppGroups, pending, gson)
                    ?: return@updateData current
                result = PasswordApplyResult.APPLIED
                current.copy(
                    blockedAppGroups = groups,
                    settingsChangeDelayConfig2 = config.copy(pendingChanges = config.pendingChanges - pending)
                )
            }
            schedulePendingChanges()
            scheduleAutostarts()
            result
        }

    suspend fun updateAppLists(newLists: List<neth.iecal.curbox.data.models.AppList>) {
        updateGated(GatedSettingsField.APP_LISTS) { newLists }
    }

    /**
     * Adds newly installed apps to every app group that opted into [AppGroup.autoAddNewApps].
     *
     * [installedApps] maps package name to its first install time. A group takes the apps
     * installed after its [AppGroup.autoAddCheckedUntilMs], then its watermark moves to
     * [checkedAtMs]. This skips the settings change delay on purpose: it only ever adds
     * apps to groups, which is stricter. A pending app group edit is patched the same way,
     * so its timer keeps running and the new app survives when the edit lands.
     *
     * Returns true when any group gained an app.
     */
    suspend fun addNewlyInstalledApps(installedApps: Map<String, Long>, checkedAtMs: Long): Boolean =
        withContext(Dispatchers.Default) {
            var addedAny = false
            fun patch(groups: List<AppGroup>): List<AppGroup> = groups.map { group ->
                if (!group.autoAddNewApps) return@map group
                val existing = group.selectedPackages.toHashSet()
                val additions = installedApps
                    .filter { (pkg, installedAt) -> installedAt > group.autoAddCheckedUntilMs && pkg !in existing }
                    .keys.sorted()
                if (additions.isNotEmpty()) addedAny = true
                group.copy(
                    selectedPackages = group.selectedPackages + additions,
                    autoAddCheckedUntilMs = maxOf(group.autoAddCheckedUntilMs, checkedAtMs)
                )
            }
            settingsDataStore.updateData { current ->
                addedAny = false
                val delayConfig = current.settingsChangeDelayConfig2
                val pendingChanges = delayConfig.pendingChanges.map { change ->
                    if (change.field != GatedSettingsField.APP_GROUPS.name) return@map change
                    if (change.itemId.isNotEmpty()) {
                        val group = AppGroupGate.parseGroup(change.newValueJson, gson) ?: return@map change
                        return@map change.copy(newValueJson = gson.toJson(patch(listOf(group)).first()))
                    }
                    val pendingGroups = runCatching {
                        gson.fromJson<List<AppGroup>>(change.newValueJson, object : TypeToken<List<AppGroup>>() {}.type)
                    }.getOrNull() ?: return@map change
                    change.copy(newValueJson = gson.toJson(patch(pendingGroups)))
                }
                current.copy(
                    blockedAppGroups = patch(current.blockedAppGroups),
                    settingsChangeDelayConfig2 = delayConfig.copy(pendingChanges = pendingChanges)
                )
            }
            addedAny
        }

    suspend fun updateManualFocusGroups(newGroup: List<ManualFocusGroup>){
        settingsDataStore.updateData { it.copy(manualFocusGroups = newGroup) }
    }

    /** Edits the focus groups in one atomic step, so a racing session change is never lost. */
    suspend fun editManualFocusGroups(transform: (Settings) -> List<ManualFocusGroup>) {
        settingsDataStore.updateData { it.copy(manualFocusGroups = transform(it)) }
    }

    /**
     * Applies a configuration received from sync without letting another device bypass this
     * device's settings change delay. Runtime focus state stays on its dedicated sync channel,
     * and pending changes remain local because their deadlines are based on this device's clock.
     */
    suspend fun updateFromSync(remote: Settings) {
        settingsDataStore.updateData { current ->
            val delayConfig = current.settingsChangeDelayConfig2
            val tamperGated = delayConfig.requireTamperProtectionOff &&
                current.antiUninstallConfig2.isEnabled

            val remoteWithLocalRuntime = remote.copy(
                blockedAppGroups = remote.blockedAppGroups.map { group ->
                    group.copy(
                        temporarilyDisabledUntilMs = current.blockedAppGroups
                            .find { it.id == group.id }
                            ?.temporarilyDisabledUntilMs
                            ?: 0L
                    )
                },
                reelBlockerConfig = remote.reelBlockerConfig.copy(
                    temporarilyDisabledUntilMs = current.reelBlockerConfig.temporarilyDisabledUntilMs
                ),
                keywordBlockerConfig = remote.keywordBlockerConfig.copy(
                    keywordGroups = remote.keywordBlockerConfig.keywordGroups.map { group ->
                        group.copy(
                            temporarilyDisabledUntilMs = current.keywordBlockerConfig.keywordGroups
                                .find { it.id == group.id }
                                ?.temporarilyDisabledUntilMs
                                ?: 0L
                        )
                    }
                ),
                // Active protection must be unlocked on this device. Sync must not turn it
                // off or replace its password and release tamper-gated pending changes.
                antiUninstallConfig2 = if (current.antiUninstallConfig2.isEnabled) current.antiUninstallConfig2
                else remote.antiUninstallConfig2.copy(
                    unlockRequestedAtMs = current.antiUninstallConfig2.unlockRequestedAtMs
                ),
                sipStretchBreakEndsAtMs = current.sipStretchBreakEndsAtMs,
                serviceProtectionConfig = remote.serviceProtectionConfig.copy(
                    appBlockerLastAliveMs = current.serviceProtectionConfig.appBlockerLastAliveMs
                ),
            )

            // Start with non-gated configuration from the remote device. Each gated field is
            // restored to its local value and considered independently below.
            var updated = remoteWithLocalRuntime.copy(
                blockedAppGroups = current.blockedAppGroups,
                appLists = current.appLists,
                manualFocusGroups = current.manualFocusGroups,
                autoDndGroups = current.autoDndGroups,
                activeManualFocusGroupId = current.activeManualFocusGroupId,
                activePomodoroState = current.activePomodoroState,
                reelBlockerConfig = current.reelBlockerConfig,
                keywordBlockerConfig = current.keywordBlockerConfig,
                isReelCounterOn = current.isReelCounterOn,
                grayscaleGroups = current.grayscaleGroups,
                isAppUsageTrackingEnabled = current.isAppUsageTrackingEnabled,
                isWebsiteUsageTrackingEnabled = current.isWebsiteUsageTrackingEnabled,
                mindfulMessageConfig = current.mindfulMessageConfig,
                sipStretchConfig = current.sipStretchConfig,
                scheduledNotificationsConfig = current.scheduledNotificationsConfig,
                uiHiderConfig = current.uiHiderConfig,
                nextWebsiteRecheckTime = current.nextWebsiteRecheckTime,
                externalUnlockConditions = current.externalUnlockConditions,
                settingsChangeDelayConfig2 = delayConfig,
            )

            for (field in GatedSettingsField.values()) {
                if (field == GatedSettingsField.APP_GROUPS) {
                    updated = AppGroupGate.apply(
                        updated,
                        overlayPendingChanges(updated),
                        remoteWithLocalRuntime.blockedAppGroups,
                        System.currentTimeMillis(),
                        gson
                    ).settings
                    continue
                }
                val newValueJson = syncedFieldValueJson(remoteWithLocalRuntime, field) ?: continue
                val existingPending = updated.settingsChangeDelayConfig2.pendingChanges
                    .find { it.field == field.name }
                if (existingPending?.newValueJson == newValueJson) continue

                val proposed = withFieldValue(updated, field, newValueJson) ?: continue
                val delayMinutes = gateDelayMinutes(field, current, proposed)
                val timeGateActive = delayMinutes > 0
                if ((!timeGateActive && !tamperGated) ||
                    RestrictionComparator.isSameOrStricter(field, current, proposed)
                ) {
                    updated = proposed.copy(
                        settingsChangeDelayConfig2 = proposed.settingsChangeDelayConfig2.copy(
                            pendingChanges = proposed.settingsChangeDelayConfig2.pendingChanges
                                .filterNot { it.field == field.name }
                        )
                    )
                } else {
                    val now = System.currentTimeMillis()
                    val kept = keepablePendingTimer(field, current, existingPending, proposed)
                    val appliesAt = kept?.appliesAtMs
                        ?: if (timeGateActive) now + delayMinutes * 60_000L else now
                    val pending = PendingSettingsChange(
                        field = field.name,
                        newValueJson = newValueJson,
                        requestedAtMs = kept?.requestedAtMs ?: now,
                        appliesAtMs = appliesAt,
                    )
                    updated = updated.copy(
                        settingsChangeDelayConfig2 = updated.settingsChangeDelayConfig2.copy(
                            pendingChanges = updated.settingsChangeDelayConfig2.pendingChanges
                                .filterNot { it.field == field.name } + pending
                        )
                    )
                }
            }
            updated
        }
        schedulePendingChanges()
    }

    suspend fun updateAutoDndGroups(newGroups: List<neth.iecal.curbox.data.models.AutoDndGroup>) {
        updateGated(GatedSettingsField.AUTO_DND_GROUPS) { newGroups }
    }
    
    suspend fun setManualFocusStateToActive(
        focusGroupId: String,
        durationInMs: Long,
        pomodoroState: PomodoroState = PomodoroState(),
        endTimeInMillis: Long = System.currentTimeMillis() + durationInMs,
        requireExitableSession: Boolean = false
    ) {
        settingsDataStore.updateData {
            require(!requireExitableSession || neth.iecal.curbox.api.ApiRestrictionPolicy.canReplaceFocus(
                it, System.currentTimeMillis()
            )) { "The active focus session cannot be ended early" }
            it.copy(
                activeManualFocusGroupId = Pair(focusGroupId, endTimeInMillis),
                activePomodoroState = pomodoroState.normalized()
            )
        }
    }

    suspend fun advancePomodoroState(expectedEndTimeInMillis: Long): Settings? {
        var advanced = false
        val updated = settingsDataStore.updateData { current ->
            val groupId = current.activeManualFocusGroupId.first
            val pomodoro = current.activePomodoroState
            if (!pomodoro.isActive ||
                groupId == null ||
                current.activeManualFocusGroupId.second != expectedEndTimeInMillis
            ) {
                return@updateData current
            }

            advanced = true
            val next = pomodoro.nextPhase()
            if (!next.isActive) {
                current.copy(
                    activeManualFocusGroupId = Pair(null, 0L),
                    activePomodoroState = PomodoroState()
                )
            } else {
                current.copy(
                    activeManualFocusGroupId = Pair(
                        groupId,
                        System.currentTimeMillis() + next.currentPhaseDurationMs()
                    ),
                    activePomodoroState = next
                )
            }
        }
        return updated.takeIf { advanced }
    }

    suspend fun setManualFocusStateToInactive(requireExitableSession: Boolean = false) {
        settingsDataStore.updateData {
            require(!requireExitableSession || neth.iecal.curbox.api.ApiRestrictionPolicy.canReplaceFocus(
                it, System.currentTimeMillis()
            )) { "The active focus session cannot be ended early" }
            it.copy(
                activeManualFocusGroupId = Pair(null, 0L),
                activePomodoroState = PomodoroState()
            )
        }
    }

    suspend fun updateReelBlockerConfig(config: neth.iecal.curbox.data.models.ReelBlocker) {
        updateGated(GatedSettingsField.REEL_BLOCKER) { config.upgradeLegacyConfig(gson) }
    }

    suspend fun updateAllowInstagramReelsFromDmInbox(allow: Boolean) {
        updateGated(GatedSettingsField.REEL_BLOCKER) {
            it.reelBlockerConfig.upgradeLegacyConfig(gson).copy(
                allowInstagramReelsFromDmInbox = allow
            )
        }
    }

    suspend fun updateKeywordBlockerConfig(transform: (neth.iecal.curbox.data.models.KeywordBlocker) -> neth.iecal.curbox.data.models.KeywordBlocker) {
        updateGated(GatedSettingsField.KEYWORD_BLOCKER) { transform(it.keywordBlockerConfig) }
    }

    suspend fun updateReelCounterState(isActive: Boolean) {
        updateGated(GatedSettingsField.REEL_COUNTER) { isActive }
    }

    suspend fun updateGrayscaleGroups(newGroups: List<neth.iecal.curbox.data.models.GrayscaleGroup>) {
        updateGated(GatedSettingsField.GRAYSCALE_GROUPS) { newGroups }
    }

    suspend fun updateAppGroupsSortByName(sortByName: Boolean) {
        settingsDataStore.updateData { it.copy(appGroupsSortByName = sortByName) }
    }

    suspend fun updateUsageBackgroundArt(artName: String) {
        settingsDataStore.updateData { it.copy(usageBackgroundArt = artName) }
    }

    suspend fun updateUsageTrackerIgnoredApps(newApps: List<String>) {
        settingsDataStore.updateData { it.copy(usageTrackerIgnoredApps = newApps) }
    }

    suspend fun updateAppUsageTrackingEnabled(isEnabled: Boolean) {
        updateGated(GatedSettingsField.APP_USAGE_TRACKING) { isEnabled }
    }

    suspend fun updateWebsiteUsageTrackingEnabled(isEnabled: Boolean) {
        updateGated(GatedSettingsField.WEBSITE_USAGE_TRACKING) { isEnabled }
    }

    suspend fun updateMindfulMessageConfig(config: neth.iecal.curbox.data.models.MindfulMessageConfig) {
        updateGated(GatedSettingsField.MINDFUL_MESSAGES) { config }
    }

    suspend fun updateSipStretchConfig(config: neth.iecal.curbox.data.models.SipStretchConfig) {
        updateGated(GatedSettingsField.SIP_STRETCH) { config }
    }

    suspend fun updateScheduledNotificationsConfig(config: neth.iecal.curbox.data.models.ScheduledNotificationsConfig) {
        updateGated(GatedSettingsField.SCHEDULED_NOTIFICATIONS) { config }
    }

    suspend fun updateSipStretchBreakEndsAt(endsAtMs: Long) {
        settingsDataStore.updateData { it.copy(sipStretchBreakEndsAtMs = endsAtMs) }
    }

    suspend fun updateUrgeSurfConfig(config: neth.iecal.curbox.data.models.UrgeSurfConfig) {
        settingsDataStore.updateData { it.copy(urgeSurfConfig = config) }
    }

    suspend fun updateUiHiderConfig(transform: (neth.iecal.curbox.data.models.UiHiderConfig) -> neth.iecal.curbox.data.models.UiHiderConfig) {
        updateGated(GatedSettingsField.UI_HIDER) { transform(it.uiHiderConfig.normalized()) }
    }

    /**
     * Applies a UIHider change the user unlocked with a script password, skipping the settings
     * change delay. [scriptId] names the script whose password was typed; null accepts the
     * password of any enabled protected script (turning the whole feature off).
     *
     * [transform] runs on the live config, so other changes still waiting are not released
     * early. A waiting UIHider change takes the same edit, so it is not lost when it lands.
     * The password is checked against the live script. When it does not match, or "require
     * tamper protection off" holds changes, this falls back to the normal delay.
     */
    suspend fun updateUiHiderConfigWithPassword(
        scriptId: String?,
        password: String,
        transform: (neth.iecal.curbox.data.models.UiHiderConfig) -> neth.iecal.curbox.data.models.UiHiderConfig
    ): Unit = withContext(Dispatchers.Default) {
        var applied = false
        settingsDataStore.updateData { current ->
            applied = false
            val delayConfig = current.settingsChangeDelayConfig2
            if (delayConfig.requireTamperProtectionOff && current.antiUninstallConfig2.isEnabled) {
                return@updateData current
            }
            val live = current.uiHiderConfig.normalized()
            val unlocked = live.scripts.any { script ->
                !script.passwordHash.isNullOrEmpty() &&
                    (if (scriptId == null) script.isEnabled else script.id == scriptId) &&
                    ScriptPassword.verify(script.id, password, script.passwordHash)
            }
            if (!unlocked) return@updateData current
            applied = true
            val newLive = transform(live)
            val newLiveJson = gson.toJson(newLive)
            val field = GatedSettingsField.UI_HIDER.name
            val pendingChanges = delayConfig.pendingChanges.mapNotNull { change ->
                if (change.field != field) return@mapNotNull change
                val waiting = runCatching {
                    gson.fromJson(change.newValueJson, neth.iecal.curbox.data.models.UiHiderConfig::class.java)
                }.getOrNull() ?: return@mapNotNull change
                val newWaitingJson = gson.toJson(transform(waiting.normalized()))
                if (newWaitingJson == newLiveJson) null else change.copy(newValueJson = newWaitingJson)
            }
            current.copy(
                uiHiderConfig = newLive,
                settingsChangeDelayConfig2 = delayConfig.copy(pendingChanges = pendingChanges)
            )
        }
        if (applied) {
            schedulePendingChanges()
        } else {
            updateUiHiderConfig(transform)
        }
    }

    suspend fun updateReelCounterOverlayConfig(config: neth.iecal.curbox.data.models.ReelCounterOverlayConfig) {
        settingsDataStore.updateData { it.copy(reelCounterOverlayConfig = config) }
    }

    suspend fun updateNextWebsiteRecheckTime(time: Long) {
        settingsDataStore.updateData { it.copy(nextWebsiteRecheckTime = time) }
    }

    suspend fun updateAntiUninstallConfig(transform: (neth.iecal.curbox.data.models.AntiUninstallConfig) -> neth.iecal.curbox.data.models.AntiUninstallConfig) {
        settingsDataStore.updateData { it.copy(antiUninstallConfig2 = transform(it.antiUninstallConfig2)) }
        // Turning tamper protection off may release changes whose time delay already elapsed.
        applyDuePendingChanges()
    }

    suspend fun updateServiceProtectionConfig(transform: (neth.iecal.curbox.data.models.ServiceProtectionConfig) -> neth.iecal.curbox.data.models.ServiceProtectionConfig) {
        settingsDataStore.updateData { it.copy(serviceProtectionConfig = transform(it.serviceProtectionConfig)) }
    }

    suspend fun updateSettingsChangeDelay(
        isEnabled: Boolean,
        delayMinutes: Int,
        requireTamperProtectionOff: Boolean
    ) {
        val clamped = delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
        updateGated(GatedSettingsField.CHANGE_DELAY) {
            SettingsChangeDelayPrefs(
                isEnabled,
                clamped,
                requireTamperProtectionOff
            )
        }
    }

    /** [password] is the group's edit password, which allows this even while changes wait. */
    suspend fun temporarilyDisableAppGroup(groupId: String, durationMinutes: Long, password: String? = null): Boolean {
        val untilMs = temporaryDisableDeadline(durationMinutes)
        var changed = false
        var nextDeadline: Long? = null
        settingsDataStore.updateData { current ->
            val groups = current.blockedAppGroups.map { group ->
                if (group.id == groupId && group.isActive &&
                    AppGroupGate.temporaryDisableAllowed(current.settingsChangeDelayConfig2, group, password)
                ) {
                    changed = true
                    group.copy(isActive = false, temporarilyDisabledUntilMs = untilMs)
                } else {
                    group
                }
            }
            val updated = current.copy(blockedAppGroups = groups)
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed) {
            neth.iecal.curbox.services.TemporaryGroupDisableJob.schedule(context, nextDeadline)
        }
        return changed
    }

    suspend fun temporarilyDisableKeywordGroup(groupId: String, durationMinutes: Long): Boolean {
        val untilMs = temporaryDisableDeadline(durationMinutes)
        var changed = false
        var nextDeadline: Long? = null
        settingsDataStore.updateData { current ->
            if (current.settingsChangeDelayConfig2.isEnabled ||
                current.settingsChangeDelayConfig2.requireTamperProtectionOff) return@updateData current
            val config = current.keywordBlockerConfig
            val groups = config.keywordGroups.map { group ->
                if (group.id == groupId && group.isActive) {
                    changed = true
                    group.copy(isActive = false, temporarilyDisabledUntilMs = untilMs)
                } else group
            }
            val updated = current.copy(keywordBlockerConfig = config.copy(keywordGroups = groups))
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed) TemporaryGroupDisableJob.schedule(context, nextDeadline)
        return changed
    }

    suspend fun temporarilyDisableReelBlocker(durationMinutes: Long): Boolean {
        val untilMs = temporaryDisableDeadline(durationMinutes)
        var changed = false
        var nextDeadline: Long? = null
        settingsDataStore.updateData { current ->
            if (current.settingsChangeDelayConfig2.isEnabled ||
                current.settingsChangeDelayConfig2.requireTamperProtectionOff ||
                !current.reelBlockerConfig.isActive
            ) return@updateData current
            changed = true
            val updated = current.copy(
                reelBlockerConfig = current.reelBlockerConfig.copy(
                    isActive = false,
                    temporarilyDisabledUntilMs = untilMs
                )
            )
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed) TemporaryGroupDisableJob.schedule(context, nextDeadline)
        return changed
    }

    /**
     * @param rescheduleAlways false skips rescheduling the job when nothing expired, so the
     * frequent service heartbeat does not keep cancelling and recreating it.
     */
    suspend fun restoreDueTemporaryAppGroups(rescheduleAlways: Boolean = true) {
        var nextDeadline: Long? = null
        var changed = false
        settingsDataStore.updateData { current ->
            val updated = current.restoreExpiredTemporaryDisables(System.currentTimeMillis())
            changed = updated != current
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed || rescheduleAlways) {
            neth.iecal.curbox.services.TemporaryGroupDisableJob.schedule(context, nextDeadline)
        }
    }

    /**
     * Switches on every group whose autostart time has arrived and re-arms the alarm for the
     * next one. Called from the service heartbeat, the autostart job, and app start, so a due
     * autostart lands no matter which process is alive.
     *
     * @param rescheduleAlways false skips rescheduling the job when nothing fired, so the
     * frequent service heartbeat does not keep cancelling and recreating it.
     */
    suspend fun restoreDueAutostarts(rescheduleAlways: Boolean = true) {
        var nextDeadline: Long? = null
        var changed = false
        settingsDataStore.updateData { current ->
            val now = System.currentTimeMillis()
            val updated = current.applyDueAutostarts(now)
            changed = updated != current
            nextDeadline = updated.earliestAutostart(now)
            updated
        }
        if (changed || rescheduleAlways) {
            AppGroupAutostartJob.schedule(context, nextDeadline)
        }
    }

    /** Re-arms the autostart alarm from the current settings, after a group edit lands. */
    private suspend fun scheduleAutostarts() {
        val settings = settingsDataStore.data.first()
        AppGroupAutostartJob.schedule(context, settings.earliestAutostart(System.currentTimeMillis()))
    }

    private fun temporaryDisableDeadline(durationMinutes: Long): Long =
        if (durationMinutes == TemporaryDisableDialog.UNTIL_MANUALLY_ENABLED) {
            TemporaryDisableDialog.UNTIL_MANUALLY_ENABLED
        } else {
            System.currentTimeMillis() + durationMinutes.coerceIn(1L, 43_200L) * 60_000L
        }

    private fun earliestTemporaryDisable(settings: Settings): Long? {
        val deadlines = buildList {
            addAll(settings.blockedAppGroups.map { it.temporarilyDisabledUntilMs })
            addAll(
                settings.keywordBlockerConfig.keywordGroups.map {
                    it.temporarilyDisabledUntilMs
                }
            )
            add(settings.reelBlockerConfig.temporarilyDisabledUntilMs)
        }
        val now = System.currentTimeMillis()
        return deadlines.filter { it > now }.minOrNull()
    }

    /** [itemId] picks one group's change when App Pause groups have several waiting. */
    suspend fun cancelPendingSettingsChange(fieldName: String, expectedAppliesAtMs: Long? = null, itemId: String = "") {
        settingsDataStore.updateData {
            val config = it.settingsChangeDelayConfig2
            it.copy(settingsChangeDelayConfig2 = config.copy(
                pendingChanges = config.pendingChanges.filterNot { p ->
                    p.field == fieldName && p.itemId == itemId &&
                        (expectedAppliesAtMs == null || p.appliesAtMs == expectedAppliesAtMs)
                }
            ))
        }
        schedulePendingChanges()
    }

    /**
     * Writes any pending settings change whose countdown has run out into the live settings.
     * Called from the blocking service heartbeat, app start and the change delay screen, so
     * a due change lands no matter which process is alive. Returns true if anything applied.
     */
    suspend fun applyDuePendingChanges(): Boolean {
        var appliedAny = false
        settingsDataStore.updateData { current ->
            val now = System.currentTimeMillis()
            val delayConfig = current.settingsChangeDelayConfig2
            // Tamper protection being on holds every pending change back, no matter how long
            // its own timer has already run out, until the user turns tamper protection off
            val tamperBlocked = delayConfig.requireTamperProtectionOff && current.antiUninstallConfig2.isEnabled
            val (due, waiting) = delayConfig.pendingChanges
                .partition { it.appliesAtMs <= now && !tamperBlocked }
            appliedAny = due.isNotEmpty()
            if (due.isEmpty()) {
                current
            } else {
                var settings = current
                due.forEach { change ->
                    applyPendingValue(settings, change)?.let { settings = it }
                }
                settings.restoreExpiredTemporaryDisables(now).copy(settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(
                    pendingChanges = waiting
                ))
            }
        }
        schedulePendingChanges()
        scheduleAutostarts()
        return appliedAny
    }

    /**
     * The settings change delay gate. Changes that keep every restriction at least as strong
     * apply right away; anything else is parked as a [PendingSettingsChange] until the
     * countdown ends. A stricter instant write also drops the field's pending change, because
     * that pending snapshot no longer matches what the user sees.
     */
    private suspend fun updateGated(field: GatedSettingsField, computeNewValue: (Settings) -> Any): Unit = withContext(Dispatchers.Default) {
        var deferredUntilMs = 0L
        var hadPendingForField = false
        var tamperGated = false
        var unchangedPending = false
        var keptTimer = false
        var appliedOverWaiting = false
        settingsDataStore.updateData { current ->
            deferredUntilMs = 0L
            hadPendingForField = false
            tamperGated = false
            unchangedPending = false
            keptTimer = false
            appliedOverWaiting = false
            val overlay = overlayPendingChanges(current)
            val newValueJson = gson.toJson(computeNewValue(overlay))
            val proposed = withFieldValue(current, field, newValueJson) ?: return@updateData current
            val delayConfig = current.settingsChangeDelayConfig2
            val existingPending = delayConfig.pendingChanges.find { it.field == field.name }
            hadPendingForField = existingPending != null
            if (existingPending?.newValueJson == newValueJson) {
                unchangedPending = true
                return@updateData current
            }
            val delayMinutes = gateDelayMinutes(field, current, proposed)
            val timeGateActive = delayMinutes > 0
            tamperGated = delayConfig.requireTamperProtectionOff && current.antiUninstallConfig2.isEnabled
            if ((!timeGateActive && !tamperGated) ||
                RestrictionComparator.isSameOrStricter(field, current, proposed)
            ) {
                tamperGated = false
                val proposedDelayConfig = proposed.settingsChangeDelayConfig2
                proposed.copy(settingsChangeDelayConfig2 = proposedDelayConfig.copy(
                    pendingChanges = proposedDelayConfig.pendingChanges.filterNot { it.field == field.name }
                ))
            } else {
                // The edit was made on top of a waiting change. If what the edit itself changed
                // is same or stricter, it goes live now; the waiting value still takes the edit
                // in so nothing is lost when it lands.
                val live = existingPending?.let { editAppliedToLive(field, current, overlay, newValueJson) }
                appliedOverWaiting = live != null
                val base = live ?: current
                val now = System.currentTimeMillis()
                // With no active timer, the pending value is due the instant tamper protection
                // turns off; applyDuePendingChanges re-checks that condition on every sweep.
                val kept = keepablePendingTimer(field, current, existingPending, proposed)
                keptTimer = kept != null
                deferredUntilMs = kept?.appliesAtMs ?: if (timeGateActive) now + delayMinutes * 60_000L else now
                val pending = PendingSettingsChange(
                    field = field.name,
                    newValueJson = newValueJson,
                    requestedAtMs = kept?.requestedAtMs ?: now,
                    appliesAtMs = deferredUntilMs
                )
                base.copy(settingsChangeDelayConfig2 = base.settingsChangeDelayConfig2.copy(
                    pendingChanges = delayConfig.pendingChanges.filterNot { it.field == field.name } + pending
                ))
            }
        }
        schedulePendingChanges()
        if (unchangedPending) {
            return@withContext
        } else if (appliedOverWaiting) {
            notifyAppliedOverWaiting(field)
        } else if (deferredUntilMs > 0L) {
            notifyChangeDeferred(field, deferredUntilMs, hadPendingForField, tamperGated, keptTimer)
        } else if (hadPendingForField) {
            notifyPendingChangeDropped(field)
        }
    }

    /**
     * Returns [existing] when [proposed] is same or stricter than the value already waiting
     * for [field]. Such an edit only adds restrictions on top of that waiting change, so it
     * rides on the same timer instead of restarting it: when the timer ends the user gets
     * nothing weaker than the waiting change would already have given them.
     */
    private fun keepablePendingTimer(
        field: GatedSettingsField,
        current: Settings,
        existing: PendingSettingsChange?,
        proposed: Settings
    ): PendingSettingsChange? {
        existing ?: return null
        val waiting = withFieldValue(current, field, existing.newValueJson) ?: return null
        return existing.takeIf { RestrictionComparator.isSameOrStricter(field, waiting, proposed) }
    }

    /**
     * Applies only what an edit changed (from [overlay]'s value to [newValueJson]) to the value
     * in force in [current]. Returns the result when it differs from [current] and is same or
     * stricter, else null. See [GatedEditMerge].
     */
    private fun editAppliedToLive(
        field: GatedSettingsField,
        current: Settings,
        overlay: Settings,
        newValueJson: String
    ): Settings? = runCatching {
        val before = JsonParser.parseString(syncedFieldValueJson(overlay, field) ?: return null)
        val live = JsonParser.parseString(syncedFieldValueJson(current, field) ?: return null)
        val merged = GatedEditMerge.merge(before, JsonParser.parseString(newValueJson), live)
        if (merged == null || merged == live) return null
        val candidate = withFieldValue(current, field, gson.toJson(merged)) ?: return null
        candidate.takeIf { RestrictionComparator.isSameOrStricter(field, current, it) }
    }.getOrNull()

    private fun applyPendingValue(settings: Settings, change: PendingSettingsChange): Settings? {
        if (change.field == GatedSettingsField.APP_GROUPS.name && change.itemId.isNotEmpty()) {
            val groups = AppGroupGate.applyPending(settings.blockedAppGroups, change, gson) ?: return null
            return settings.copy(blockedAppGroups = groups)
        }
        val field = runCatching { GatedSettingsField.valueOf(change.field) }.getOrNull() ?: return null
        return withFieldValue(settings, field, change.newValueJson)
    }

    private fun overlayPendingChanges(settings: Settings): Settings {
        var displayed = settings
        settings.settingsChangeDelayConfig2.pendingChanges.forEach { change ->
            applyPendingValue(displayed, change)?.let { displayed = it }
        }
        return displayed
    }

    /**
     * How long a weaker change to [field] waits. The app lists wait for the longest delay among
     * the groups the change loosens. A main delay change that shortens some groups' waits
     * waits for the longest of those. Everything else uses the main delay.
     */
    private fun gateDelayMinutes(field: GatedSettingsField, current: Settings, proposed: Settings): Int {
        val mainDelay = RestrictionComparator.mainDelayMinutes(current.settingsChangeDelayConfig2)
        return when (field) {
            GatedSettingsField.APP_LISTS -> AppGroupGate.appListsDelayMinutes(current, proposed)
            GatedSettingsField.CHANGE_DELAY -> maxOf(
                mainDelay,
                RestrictionComparator.groupsShortenedByMainDelay(current, proposed)
                    .maxOfOrNull { RestrictionComparator.groupDelayMinutes(it, mainDelay) } ?: 0
            )
            else -> mainDelay
        }
    }

    private suspend fun schedulePendingChanges() {
        val current = settingsDataStore.data.first()
        neth.iecal.curbox.services.PendingSettingsChangeJob.schedule(
            context.applicationContext,
            current.settingsChangeDelayConfig2,
            current.antiUninstallConfig2.isEnabled
        )
    }

    private fun withFieldValue(settings: Settings, field: GatedSettingsField, valueJson: String): Settings? {
        return runCatching {
            when (field) {
                GatedSettingsField.APP_GROUPS -> settings.copy(
                    blockedAppGroups = gson.fromJson<List<AppGroup>>(
                        valueJson,
                        object : TypeToken<List<AppGroup>>() {}.type
                    ).upgradeLegacyAppGroupConfigs(gson)
                )
                GatedSettingsField.APP_LISTS -> settings.copy(
                    appLists = gson.fromJson(valueJson, object : TypeToken<List<neth.iecal.curbox.data.models.AppList>>() {}.type)
                )
                GatedSettingsField.AUTO_DND_GROUPS -> settings.copy(
                    autoDndGroups = gson.fromJson(valueJson, object : TypeToken<List<neth.iecal.curbox.data.models.AutoDndGroup>>() {}.type)
                )
                GatedSettingsField.REEL_BLOCKER -> settings.copy(
                    reelBlockerConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.ReelBlocker::class.java)
                        .upgradeLegacyConfig(gson)
                )
                GatedSettingsField.KEYWORD_BLOCKER -> settings.copy(
                    keywordBlockerConfig = gson.fromJson(
                        valueJson,
                        neth.iecal.curbox.data.models.KeywordBlocker::class.java
                    ).upgradeLegacyKeywordGroupConfigs(gson)
                )
                GatedSettingsField.REEL_COUNTER -> settings.copy(
                    isReelCounterOn = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.GRAYSCALE_GROUPS -> settings.copy(
                    grayscaleGroups = gson.fromJson(valueJson, object : TypeToken<List<neth.iecal.curbox.data.models.GrayscaleGroup>>() {}.type)
                )
                GatedSettingsField.MINDFUL_MESSAGES -> settings.copy(
                    mindfulMessageConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.MindfulMessageConfig::class.java)
                )
                GatedSettingsField.SIP_STRETCH -> settings.copy(
                    sipStretchConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.SipStretchConfig::class.java)
                )
                GatedSettingsField.SCHEDULED_NOTIFICATIONS -> settings.copy(
                    scheduledNotificationsConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.ScheduledNotificationsConfig::class.java)
                )
                GatedSettingsField.UI_HIDER -> settings.copy(
                    uiHiderConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.UiHiderConfig::class.java)
                )
                GatedSettingsField.APP_USAGE_TRACKING -> settings.copy(
                    isAppUsageTrackingEnabled = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.WEBSITE_USAGE_TRACKING -> settings.copy(
                    isWebsiteUsageTrackingEnabled = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.CHANGE_DELAY -> {
                    val prefs = gson.fromJson(valueJson, SettingsChangeDelayPrefs::class.java)
                    settings.copy(settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(
                        isEnabled = prefs.isEnabled,
                        delayMinutes = prefs.delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES),
                        requireTamperProtectionOff = prefs.requireTamperProtectionOff
                    ))
                }
            }
        }.getOrNull()
    }

    private fun syncedFieldValueJson(settings: Settings, field: GatedSettingsField): String? =
        runCatching {
            val value: Any = when (field) {
                GatedSettingsField.APP_GROUPS -> settings.blockedAppGroups
                GatedSettingsField.APP_LISTS -> settings.appLists
                GatedSettingsField.AUTO_DND_GROUPS -> settings.autoDndGroups
                GatedSettingsField.REEL_BLOCKER -> settings.reelBlockerConfig
                GatedSettingsField.KEYWORD_BLOCKER -> settings.keywordBlockerConfig
                GatedSettingsField.REEL_COUNTER -> settings.isReelCounterOn
                GatedSettingsField.GRAYSCALE_GROUPS -> settings.grayscaleGroups
                GatedSettingsField.MINDFUL_MESSAGES -> settings.mindfulMessageConfig
                GatedSettingsField.SIP_STRETCH -> settings.sipStretchConfig
                GatedSettingsField.SCHEDULED_NOTIFICATIONS -> settings.scheduledNotificationsConfig
                GatedSettingsField.UI_HIDER -> settings.uiHiderConfig
                GatedSettingsField.APP_USAGE_TRACKING -> settings.isAppUsageTrackingEnabled
                GatedSettingsField.WEBSITE_USAGE_TRACKING -> settings.isWebsiteUsageTrackingEnabled
                GatedSettingsField.CHANGE_DELAY -> SettingsChangeDelayPrefs(
                    isEnabled = settings.settingsChangeDelayConfig2.isEnabled,
                    delayMinutes = settings.settingsChangeDelayConfig2.delayMinutes.coerceIn(
                        0,
                        SettingsChangeDelayConfig.MAX_DELAY_MINUTES,
                    ),
                    requireTamperProtectionOff =
                        settings.settingsChangeDelayConfig2.requireTamperProtectionOff,
                )
            }
            gson.toJson(value)
        }.getOrNull()

    /**
     * Pops the review warning screen so an accidental weakening can be undone on the spot.
     * Falls back to a toast when the screen cannot be shown, for example when the change came
     * from the Curbox API while the app is in the background.
     */
    private fun notifyChangeDeferred(
        field: GatedSettingsField,
        appliesAtMs: Long,
        replacedExisting: Boolean,
        tamperGated: Boolean,
        keptTimer: Boolean = false,
        itemId: String = ""
    ) {
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                val intent = Intent(appContext, neth.iecal.curbox.ui.activity.PendingChangeReviewActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_FIELD, field.name)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_APPLIES_AT_MS, appliesAtMs)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_REPLACED_EXISTING, replacedExisting)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_TAMPER_GATED, tamperGated)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_KEPT_TIMER, keptTimer)
                    putExtra(neth.iecal.curbox.ui.activity.PendingChangeReviewActivity.EXTRA_ITEM_ID, itemId)
                }
                appContext.startActivity(intent)
            } catch (e: Exception) {
                try {
                    val message = if (tamperGated) {
                        appContext.getString(R.string.change_delay_tamper_gated_toast)
                    } else {
                        val remaining = SettingsChangeDelayUtils.formatRemaining(appContext, appliesAtMs - System.currentTimeMillis())
                        appContext.getString(R.string.change_delay_deferred_toast, remaining)
                    }
                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun notifyAppliedOverWaiting(field: GatedSettingsField) {
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                Toast.makeText(
                    appContext,
                    appContext.getString(
                        R.string.change_delay_applied_over_waiting_toast,
                        SettingsChangeDelayUtils.fieldLabel(appContext, field.name)
                    ),
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
            }
        }
    }

    private fun notifyPendingChangeDropped(field: GatedSettingsField) {
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                Toast.makeText(
                    appContext,
                    appContext.getString(
                        R.string.change_delay_dropped_toast,
                        SettingsChangeDelayUtils.fieldLabel(appContext, field.name)
                    ),
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
            }
        }
    }
}
