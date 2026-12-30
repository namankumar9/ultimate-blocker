package neth.iecal.curbox.data.models

data class Settings(
    val externalUnlockConditions: List<ExternalUnlockCondition> = emptyList(),
    val blockedAppGroups: List<AppGroup> = listOf(),
    val appLists: List<AppList> = listOf(),
    /**
     * Removing apps from a list asks for the edit passwords of the groups that use it. Those
     * passwords can already loosen each group alone, so this needs no change delay.
     */
    val askPasswordsForAppLists: Boolean = false,
    /**
     * Places saved for picking again in a group's location section. A group keeps its own copy,
     * so changing this list never changes a group and needs no change delay.
     */
    val savedPlaces: List<SavedPlace> = listOf(),
    /** The App Pause group list shows groups by name when true, in the default order otherwise. */
    val appGroupsSortByName: Boolean = false,
    val manualFocusGroups: List<ManualFocusGroup> = listOf(),
    val autoDndGroups: List<AutoDndGroup> = listOf(),
    /**
     * Stores info about active manual focus mode.
     * Format Pair<GroupId?, system ms when it ends>.
     * Set group id as null when no active focus mode is running
     */
    val activeManualFocusGroupId: Pair<String?, Long> = Pair(null, 0),
    val activePomodoroState: PomodoroState = PomodoroState(),

    val reelBlockerConfig: ReelBlocker = ReelBlocker(),
    val keywordBlockerConfig: KeywordBlocker = KeywordBlocker(),
    val isReelCounterOn: Boolean = true,
    val grayscaleGroups: List<GrayscaleGroup> = listOf(),
    val ghostAppsConfig: GhostAppsConfig = GhostAppsConfig(),
    val isGhostAppsTipHidden: Boolean = false,
    val usageBackgroundArt: String = "",
    /** If the dot art may move. Null until the user picks, which leaves it to how fast the phone is. */
    val artAnimationsChoice: Boolean? = null,
    /** Id of the picked AppTheme. Empty until the user picks one, which means the default. */
    val appTheme: String = "",
    val usageTrackerIgnoredApps: List<String> = listOf(),
    val usageRecapConfig: UsageRecapConfig = UsageRecapConfig(),
    val nudgeConfig: NudgeConfig = NudgeConfig(),
    val isAppUsageTrackingEnabled: Boolean = true,
    val wellbeingUsageImported: Boolean = false,
    /** Times the service was off. The user is asked before usage for them is imported. */
    val missedUsageGaps: List<MissedUsageGap> = emptyList(),
    val isWebsiteUsageTrackingEnabled: Boolean = true,
    /** Blocked apps are also paused through Shizuku so the launcher greys them out. */
    val isLauncherSuspensionEnabled: Boolean = false,
    val mindfulMessageConfig: MindfulMessageConfig = MindfulMessageConfig(),
    val sipStretchConfig: SipStretchConfig = SipStretchConfig(),
    /** System ms when the running Sip & Stretch break ends. 0 when no break is running. */
    val sipStretchBreakEndsAtMs: Long = 0L,
    val scheduledNotificationsConfig: ScheduledNotificationsConfig = ScheduledNotificationsConfig(),
    val urgeSurfConfig: UrgeSurfConfig = UrgeSurfConfig(),
    val uiHiderConfig: UiHiderConfig = UiHiderConfig(),
    /** Parts of apps picked in UI Hider's Easy mode. */
    val blockedElements: List<BlockedElement> = emptyList(),
    /**
     * The folder each UI Hider script or picked part is shown in, by item id. It only sorts the
     * lists and never changes what a group blocks, so it needs no change delay.
     */
    val uiHiderFolders: Map<String, String> = emptyMap(),
    val goals: List<Goal> = emptyList(),
    val goalRecords: List<GoalRecord> = emptyList(),
    val goalStakeProviders: List<GoalStakeProvider> = emptyList(),
    val goalMisses: List<GoalMiss> = emptyList(),
    val reelCounterOverlayConfig: ReelCounterOverlayConfig = ReelCounterOverlayConfig(),
    val nextWebsiteRecheckTime: Long = 0L,
    val serviceProtectionConfig: ServiceProtectionConfig = ServiceProtectionConfig(),
    val settingsChangeDelayConfig2: SettingsChangeDelayConfig = SettingsChangeDelayConfig(),
    /** The old built in uninstall lock, kept under its old name so it loads. Null once undone. */
    val antiUninstallConfig2: OldUninstallLock? = null,
    /** The old lock was undone on update, so the user is asked once to set it up again. */
    val askToSetUpLockAgain: Boolean = false,
    /** Measures the settings change delay. */
    val waitClock: WaitClock = WaitClock()
)
