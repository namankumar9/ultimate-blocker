package neth.iecal.curbox.utils

import com.google.gson.Gson
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppBlockingType
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupAutostartConfig
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.SavedPlace
import neth.iecal.curbox.data.models.AutostartMode
import neth.iecal.curbox.data.models.AppList
import neth.iecal.curbox.data.models.BlockedActivity
import neth.iecal.curbox.data.models.allPackages
import neth.iecal.curbox.data.models.catchesNewApps
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.KeywordBlocker
import neth.iecal.curbox.data.models.KeywordGroup
import neth.iecal.curbox.data.models.MAX_PICKED_UNLOCK_MINUTES
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.data.models.ReelBlocker
import neth.iecal.curbox.data.models.ReelBlockerConfig
import neth.iecal.curbox.data.models.ReelTimeConfig
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.ScheduledNotificationsConfig
import neth.iecal.curbox.data.models.SipStretchConfig
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.groupsBlockingElement
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.normalized
import java.time.LocalDate

/**
 * Decides whether a proposed settings value keeps every restriction at least as strong as
 * the current one. The settings change delay applies "same or stricter" changes right away
 * and holds everything else for the countdown.
 *
 * The comparison is deliberately conservative: whenever a change cannot be proven to be
 * same or stricter (unparseable config, incomparable blocking types, unknown fields), it is
 * treated as a reduction and delayed. A restriction that is currently switched off imposes
 * nothing, so any change to it passes.
 */
object RestrictionComparator {

    private val gson = Gson()

    /**
     * [isLocked] says whether the Commitment Lock app is locked. Leaving it out counts the lock
     * as on, so dropping "After I unlock" always waits.
     */
    fun isSameOrStricter(
        field: GatedSettingsField,
        current: Settings,
        proposed: Settings,
        isLocked: Boolean = true
    ): Boolean {
        return try {
            when (field) {
                GatedSettingsField.APP_GROUPS ->
                    appGroups(current.blockedAppGroups, proposed.blockedAppGroups,
                        current.appLists, proposed.appLists,
                        mainDelayMinutes(current.settingsChangeDelayConfig2))
                // A list edit is judged by what it does to the groups that use it.
                GatedSettingsField.APP_LISTS ->
                    appGroups(current.blockedAppGroups, proposed.blockedAppGroups,
                        current.appLists, proposed.appLists,
                        mainDelayMinutes(current.settingsChangeDelayConfig2))
                GatedSettingsField.AUTO_DND_GROUPS ->
                    autoDndGroups(current.autoDndGroups, proposed.autoDndGroups)
                GatedSettingsField.REEL_BLOCKER ->
                    reelBlocker(current.reelBlockerConfig, proposed.reelBlockerConfig)
                GatedSettingsField.KEYWORD_BLOCKER ->
                    keywordBlocker(current.keywordBlockerConfig, proposed.keywordBlockerConfig)
                GatedSettingsField.REEL_COUNTER ->
                    !current.isReelCounterOn || proposed.isReelCounterOn
                GatedSettingsField.GRAYSCALE_GROUPS ->
                    grayscaleGroups(current.grayscaleGroups, proposed.grayscaleGroups)
                GatedSettingsField.MINDFUL_MESSAGES ->
                    mindfulMessages(current.mindfulMessageConfig, proposed.mindfulMessageConfig)
                GatedSettingsField.SIP_STRETCH ->
                    sipStretch(current.sipStretchConfig, proposed.sipStretchConfig)
                GatedSettingsField.SCHEDULED_NOTIFICATIONS ->
                    scheduledNotifications(
                        current.scheduledNotificationsConfig,
                        proposed.scheduledNotificationsConfig
                    )
                GatedSettingsField.GHOST_APPS ->
                    current.ghostAppsConfig.ghostApps.containsAll(proposed.ghostAppsConfig.ghostApps)
                GatedSettingsField.UI_HIDER ->
                    uiHider(
                        current.uiHiderConfig,
                        proposed.uiHiderConfig,
                        mainDelayMinutes(current.settingsChangeDelayConfig2)
                    )
                GatedSettingsField.BLOCKED_ELEMENTS ->
                    blockedElements(current.blockedElements, proposed.blockedElements, elementIdsInForce(current))
                GatedSettingsField.GOALS -> goals(current.goals, proposed.goals)
                GatedSettingsField.APP_USAGE_TRACKING ->
                    !current.isAppUsageTrackingEnabled || proposed.isAppUsageTrackingEnabled
                GatedSettingsField.WEBSITE_USAGE_TRACKING ->
                    !current.isWebsiteUsageTrackingEnabled || proposed.isWebsiteUsageTrackingEnabled
                GatedSettingsField.CHANGE_DELAY -> {
                    // While unlocked, "After I unlock" holds nothing, so dropping it is not weaker
                    val old = current.settingsChangeDelayConfig2
                    changeDelay(
                        old.copy(requireTamperProtectionOff = old.isHeldByLock(isLocked)),
                        proposed.settingsChangeDelayConfig2
                    ) && groupsShortenedByMainDelay(current, proposed).isEmpty() &&
                        uiHiderScriptsShortenedByMainDelay(current, proposed).isEmpty()
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Groups are separate rules, so one that gets stricter does not have to wait for another that
     * gets weaker. Returns [current] with only the stricter and new groups from [proposed] in it.
     */
    fun applyStricterGroups(field: GatedSettingsField, current: Settings, proposed: Settings): Settings {
        // App Pause groups already wait one group at a time, see AppGroupGate.
        val merged = when (field) {
            GatedSettingsField.AUTO_DND_GROUPS -> current.copy(
                autoDndGroups = mergeStricter(
                    current.autoDndGroups, proposed.autoDndGroups, AutoDndGroup::groupId, ::autoDndGroups
                )
            )
            GatedSettingsField.GRAYSCALE_GROUPS -> current.copy(
                grayscaleGroups = mergeStricter(
                    current.grayscaleGroups, proposed.grayscaleGroups, GrayscaleGroup::groupId, ::grayscaleGroups
                )
            )
            GatedSettingsField.BLOCKED_ELEMENTS -> current.copy(
                blockedElements = mergeStricter(
                    current.blockedElements, proposed.blockedElements, BlockedElement::id
                ) { old, new -> blockedElements(old, new, elementIdsInForce(current)) }
            )
            GatedSettingsField.GOALS -> current.copy(
                goals = mergeStricter(current.goals, proposed.goals, Goal::id) { old, new -> goals(old, new) }
            )
            else -> return current
        }
        return if (isSameOrStricter(field, current, merged)) merged else current
    }

    private fun <T> mergeStricter(
        old: List<T>,
        new: List<T>,
        idOf: (T) -> String,
        sameOrStricter: (List<T>, List<T>) -> Boolean
    ): List<T> {
        val oldIds = old.map(idOf).toSet()
        val kept = old.mapNotNull { o ->
            val replacement = new.filter { idOf(it) == idOf(o) }
            val allowed = runCatching { sameOrStricter(listOf(o), replacement) }.getOrDefault(false)
            if (allowed) replacement.firstOrNull() else o
        }
        return kept + new.filter { idOf(it) !in oldIds }
    }

    /** A goal that ended asks nothing anymore. It is kept one more day, until its last day is judged. */
    fun goals(old: List<Goal>, new: List<Goal>, today: LocalDate = LocalDate.now()): Boolean = old.all { o ->
        GoalRules.hasEnded(o, today.minusDays(1)) ||
            new.find { it.id == o.id }?.let { GoalRules.isSameOrStricter(o, it) } == true
    }

    fun changeDelay(old: SettingsChangeDelayConfig, new: SettingsChangeDelayConfig): Boolean {
        // Off or set to no wait means the timer holds nothing, so any change to it passes
        val timeOk = !old.isEnabled || old.delayMinutes <= 0 ||
            (new.isEnabled && new.delayMinutes >= old.delayMinutes)
        // Dropping "After I unlock" is a reduction of its own, so it has to wait too
        val lockOk = !old.requireTamperProtectionOff || new.requireTamperProtectionOff
        return timeOk && lockOk
    }

    /**
     * Active App Pause groups whose wait gets shorter when the main delay changes from
     * [current] to [proposed]. Groups that use the main delay follow it, so turning the main
     * delay on can shorten the 2 day wait of a group with a password and no delay of its own.
     */
    fun groupsShortenedByMainDelay(current: Settings, proposed: Settings): List<AppGroup> {
        val oldMain = mainDelayMinutes(current.settingsChangeDelayConfig2)
        val newMain = mainDelayMinutes(proposed.settingsChangeDelayConfig2)
        return current.blockedAppGroups
            .filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }
            .filter { groupDelayMinutes(it, newMain) < groupDelayMinutes(it, oldMain) }
    }

    /** Enabled UIHider scripts whose wait gets shorter when the main delay changes, like [groupsShortenedByMainDelay]. */
    fun uiHiderScriptsShortenedByMainDelay(current: Settings, proposed: Settings): List<UiHiderScript> {
        val config = current.uiHiderConfig.normalized()
        if (!config.isActive) return emptyList()
        val oldMain = mainDelayMinutes(current.settingsChangeDelayConfig2)
        val newMain = mainDelayMinutes(proposed.settingsChangeDelayConfig2)
        return config.allScripts()
            .filter { it.isEnabled }
            .filter { uiHiderScriptDelayMinutes(it, newMain) < uiHiderScriptDelayMinutes(it, oldMain) }
    }

    /** The main delay in force, in minutes: 0 while it is switched off. */
    fun mainDelayMinutes(config: SettingsChangeDelayConfig): Int =
        if (config.isEnabled) config.delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES) else 0

    /**
     * How long a change that loosens [group] waits when its edit password is not entered:
     * its own delay, else the main one. A group with a password and no delay waits the
     * longest delay, so a forgotten password never locks the group for good.
     */
    fun groupDelayMinutes(group: AppGroup, mainDelayMinutes: Int): Int {
        val delay = (group.changeDelayMinutes ?: mainDelayMinutes).coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
        return if (delay == 0 && group.editPasswordHash.isNotEmpty()) SettingsChangeDelayConfig.MAX_DELAY_MINUTES else delay
    }

    /**
     * Either hurdle unlocks a weaker change: waiting [groupDelayMinutes], or the edit
     * password. So a shorter wait is weaker, and so is a new or changed password, because
     * it adds a shortcut past the wait. A group with no hurdle at all can gain any.
     */
    private fun hurdlesSameOrStricter(o: AppGroup, n: AppGroup, mainDelayMinutes: Int): Boolean {
        val oldWait = groupDelayMinutes(o, mainDelayMinutes)
        if (oldWait == 0 && o.editPasswordHash.isEmpty()) return true
        val passwordOk = n.editPasswordHash.isEmpty() || n.editPasswordHash == o.editPasswordHash
        return passwordOk && groupDelayMinutes(n, mainDelayMinutes) >= oldWait
    }

    /** [mainDelayMinutes] is what groups without their own delay wait. */
    fun appGroups(
        old: List<AppGroup>,
        new: List<AppGroup>,
        oldLists: List<AppList> = emptyList(),
        newLists: List<AppList> = oldLists,
        mainDelayMinutes: Int = 0,
    ): Boolean {
        return old.filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }.all { o ->
            val n = new.find { it.id == o.id } ?: return@all false
            appGroup(o, n, oldLists, newLists, mainDelayMinutes)
        }
    }

    private fun appGroup(
        o: AppGroup,
        n: AppGroup,
        oldLists: List<AppList>,
        newLists: List<AppList>,
        mainDelayMinutes: Int,
    ): Boolean {
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!hurdlesSameOrStricter(o, n, mainDelayMinutes)) return false
        if (!autostartSameOrStricter(o.autostartConfig, n.autostartConfig)) return false
        if (!locationSameOrStricter(o.locationConfig, n.locationConfig)) return false
        // Apps can come from the group itself or from linked lists. Dropping an app either
        // way, unlinking a list, or deleting one all shrink this set.
        val newPackages = n.allPackages(newLists)
        if (!newPackages.containsAll(o.allPackages(oldLists))) return false
        // Each blocked activity must stay blocked, on its own or because its whole app now is.
        val newActivities = n.selectedActivities.mapNotNull(BlockedActivity::parse).toHashSet()
        if (!o.selectedActivities.mapNotNull(BlockedActivity::parse).all {
                it in newActivities || it.packageName in newPackages
            }) return false
        if (!n.selectedKeywords.toHashSet().containsAll(o.selectedKeywords)) return false
        // A list never changes once saved, so the same ID means the same websites.
        if (!n.websiteLists.map { it.id }.containsAll(o.websiteLists.map { it.id })) return false
        if (!n.blockedElementIds.containsAll(o.blockedElementIds)) return false
        // No longer catching new installs lets future apps slip past the group.
        if (o.catchesNewApps(oldLists) && !n.catchesNewApps(newLists)) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        return appTimeCoverageSameOrWider(oldConfig.schedule, newConfig.schedule) &&
            usageLimitSameOrLower(oldConfig.usage, newConfig.usage) &&
            usageWindowsSameOrWider(oldConfig.schedule, newConfig.schedule, newConfig.usage)
    }

    /**
     * Autostart only ever switches a group on, so it may be gained or widened at once but not
     * dropped or narrowed without the wait. A group with no autostart can gain any; otherwise
     * the only free change is the same config, or a Time of Day one kept at the same time with
     * the same or more days. The next fire time is bookkeeping and ignored here.
     */
    private fun autostartSameOrStricter(o: AppGroupAutostartConfig, n: AppGroupAutostartConfig): Boolean {
        if (o.mode == AutostartMode.None) return true
        if (o.copy(nextFireAtMs = 0L) == n.copy(nextFireAtMs = 0L)) return true
        return o.mode == AutostartMode.TimeOfDay && n.mode == AutostartMode.TimeOfDay &&
            n.timeOfDayMinutes == o.timeOfDayMinutes &&
            n.days.toHashSet().containsAll(o.days)
    }

    /**
     * A place rule only ever narrows where a group blocks. Dropping it is stricter, adding one
     * is weaker, and switching between "only at" and "everywhere except" waits.
     *
     * "Only at" blocks inside the places, so the new places must still cover every old place:
     * adding a place or making one bigger is stricter, and removing or shrinking one waits.
     * "Everywhere except" blocks outside them, so it is the other way round: every new place
     * must fit inside an old one.
     */
    private fun locationSameOrStricter(o: AppGroupLocationConfig, n: AppGroupLocationConfig): Boolean {
        if (!n.isInEffect) return true
        if (!o.isInEffect) return false
        if (o.blockOutside != n.blockOutside) return false
        fun SavedPlace.within(other: SavedPlace) = latitude == other.latitude &&
            longitude == other.longitude && radiusMeters <= other.radiusMeters
        return if (n.blockOutside) {
            n.places.all { new -> o.places.any { new.within(it) } }
        } else {
            o.places.all { old -> n.places.any { old.within(it) } }
        }
    }

    fun keywordBlocker(old: KeywordBlocker, new: KeywordBlocker): Boolean {
        // Website blocks live in app groups now, so this counts even with the old blocker off.
        if (old.supportEdge && !new.supportEdge) return false
        if (!old.isActive) return true
        if (!new.isActive) return false
        if (old.blockAllExceptSupported && !new.blockAllExceptSupported) return false
        return old.keywordGroups.filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }.all { o ->
            val n = new.keywordGroups.find { it.id == o.id } ?: return@all false
            keywordGroup(o, n)
        }
    }

    private fun keywordGroup(o: KeywordGroup, n: KeywordGroup): Boolean {
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!n.selectedKeywords.toHashSet().containsAll(o.selectedKeywords)) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        return appTimeCoverageSameOrWider(oldConfig.schedule, newConfig.schedule) &&
            usageLimitSameOrLower(oldConfig.usage, newConfig.usage) &&
            usageWindowsSameOrWider(oldConfig.schedule, newConfig.schedule, newConfig.usage)
    }

    fun reelBlocker(old: ReelBlocker, new: ReelBlocker): Boolean {
        val o = old.upgradeLegacyConfig(gson)
        val n = new.upgradeLegacyConfig(gson)
        if (!o.isActive && o.temporarilyDisabledUntilMs == 0L) return true
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!o.excludedPackages.containsAll(n.excludedPackages)) return false
        if (!o.allowInstagramReelsFromDmInbox && n.allowInstagramReelsFromDmInbox) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        // Reel intervals are the hours the blocker is on, so a stricter schedule covers every old hour.
        return timeCoverageSameOrWider(
            oldFor = { day -> reelIntervalsFor(oldConfig.schedule, day) },
            newFor = { day -> reelIntervalsFor(newConfig.schedule, day) }
        ) && (0..6).all { day ->
            !hasActiveMinutes(oldConfig.schedule, day) || reelLimitsSameOrLower(oldConfig, newConfig, day)
        }
    }

    private fun reelIntervalsFor(schedule: ReelTimeConfig, day: Int): List<TimeInterval> =
        if (schedule.isEveryday) schedule.everydayIntervals else schedule.dailyIntervals[day].orEmpty()

    // An overnight interval from the day before also runs on this day, under this day's limits.
    private fun hasActiveMinutes(schedule: ReelTimeConfig, day: Int): Boolean =
        reelIntervalsFor(schedule, day).any { it.toMinuteRange().first != it.toMinuteRange().second } ||
            reelIntervalsFor(schedule, (day + 6) % 7).any { it.toMinuteRange().first > it.toMinuteRange().second }

    private fun reelLimitsSameOrLower(old: ReelBlockerConfig, new: ReelBlockerConfig, day: Int): Boolean {
        val oldUsage = old.usage.limitFor(day)
        val newUsage = new.usage.limitFor(day)
        val oldCount = old.reelCount.limitFor(day).toLong()
        val newCount = new.reelCount.limitFor(day).toLong()
        if (oldUsage < 0L || newUsage < 0L || oldCount < 0L || newCount < 0L) return false
        // With no limit set, every reel in the active hours is blocked.
        if (newUsage == 0L && newCount == 0L) return true
        if (oldUsage == 0L && oldCount == 0L) return false
        return optionalLimitSameOrLower(oldUsage, newUsage) && optionalLimitSameOrLower(oldCount, newCount)
    }

    // While the other limit is set, zero turns this one off.
    private fun optionalLimitSameOrLower(old: Long, new: Long): Boolean =
        old == 0L || new in 1..old

    fun grayscaleGroups(old: List<GrayscaleGroup>, new: List<GrayscaleGroup>): Boolean {
        return old.filter { it.isActive }.all { o ->
            val n = new.find { it.groupId == o.groupId } ?: return@all false
            n.isActive &&
                grayscaleAppCoverageSameOrWider(o, n) &&
                grayscaleTimeCoverageSameOrWider(o.timeConfig, n.timeConfig)
        }
    }

    // In "everywhere except" mode the packages are the apps that stay in color.
    private fun grayscaleAppCoverageSameOrWider(old: GrayscaleGroup, new: GrayscaleGroup): Boolean =
        when {
            !old.excludeSelectedApps && !new.excludeSelectedApps -> new.packages.containsAll(old.packages)
            old.excludeSelectedApps && new.excludeSelectedApps -> old.packages.containsAll(new.packages)
            !old.excludeSelectedApps -> old.packages.none { it in new.packages }
            // A list of apps can never cover every app on the phone.
            else -> false
        }

    private fun grayscaleTimeCoverageSameOrWider(old: AppTimeConfig, new: AppTimeConfig): Boolean {
        fun intervalsFor(config: AppTimeConfig, day: Int): List<TimeInterval> {
            val intervals = if (config.isEveryday) config.everydayIntervals
                else config.dailyIntervals[day].orEmpty()
            if (intervals.isEmpty()) return listOf(TimeInterval(0, 0, 24, 0))
            // Grayscale evaluates both halves of overnight intervals on the selected day.
            return intervals.flatMap { interval ->
                val (start, end) = interval.toMinuteRange()
                if (start > end) listOf(
                    interval.copy(endHour = 24, endMinute = 0),
                    interval.copy(startHour = 0, startMinute = 0)
                ) else listOf(interval)
            }
        }
        return timeCoverageSameOrWider(
            oldFor = { intervalsFor(old, it) },
            newFor = { intervalsFor(new, it) }
        )
    }

    fun autoDndGroups(old: List<AutoDndGroup>, new: List<AutoDndGroup>): Boolean {
        return old.filter { it.autoTurnOnDnd }.all { o ->
            val n = new.find { it.groupId == o.groupId } ?: return@all false
            (!o.autoTurnOnDnd || n.autoTurnOnDnd) &&
                appTimeCoverageSameOrWider(o.timeConfig, n.timeConfig)
        }
    }

    fun mindfulMessages(old: MindfulMessageConfig, new: MindfulMessageConfig): Boolean {
        if (!old.isActive) return true
        fun isVisible(config: MindfulMessageConfig) =
            (config.messages.isNotBlank() && config.textOpacity > 0) ||
                (config.pictures.isNotEmpty() && config.pictureOpacity > 0)
        return new.isActive && new.selectedApps.containsAll(old.selectedApps) &&
            (isVisible(new) || !isVisible(old))
    }

    fun sipStretch(old: SipStretchConfig, new: SipStretchConfig): Boolean {
        if (!old.isActive) return true
        return new.isActive &&
            new.selectedApps.containsAll(old.selectedApps) &&
            new.usageLimitMinutes <= old.usageLimitMinutes &&
            new.breakMinutes >= old.breakMinutes
    }

    /** Fewer delivery times and fewer allowed apps hold notifications for longer. */
    fun scheduledNotifications(
        old: ScheduledNotificationsConfig,
        new: ScheduledNotificationsConfig
    ): Boolean {
        if (!old.isActive || old.deliveryMinutes.isEmpty()) return true
        return new.isActive &&
            new.deliveryMinutes.isNotEmpty() &&
            old.deliveryMinutes.containsAll(new.deliveryMinutes) &&
            old.allowedApps.containsAll(new.allowedApps)
    }

    private fun elementIdsInForce(settings: Settings): Set<String> = settings.blockedAppGroups
        .filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }
        .flatMap { it.blockedElementIds }
        .toSet()

    /** A part that no group blocks, so is not in [idsInForce], can change freely. */
    fun blockedElements(old: List<BlockedElement>, new: List<BlockedElement>, idsInForce: Set<String>): Boolean =
        old.filter { it.id in idsInForce }.all { o ->
            val n = new.find { it.id == o.id } ?: return@all false
            // Greyed out, the part can be seen again.
            n.hasSameTarget(o) && (n.leavesTab || !o.leavesTab) && (o.isGreyedOut || !n.isGreyedOut)
        }

    /** The groups whose hurdles hold the change from [current] to [proposed] parts. */
    fun groupsLoosenedByElements(current: Settings, proposed: List<BlockedElement>): List<AppGroup> =
        current.blockedElements
            .filterNot { blockedElements(listOf(it), proposed, setOf(it.id)) }
            .flatMap { current.groupsBlockingElement(it.id) }
            .distinctBy { it.id }

    /** [mainDelayMinutes] is what scripts without their own delay wait. */
    fun uiHider(old: UiHiderConfig, new: UiHiderConfig, mainDelayMinutes: Int = 0): Boolean {
        if (!old.isActive) return true
        if (!new.isActive) return false
        val newScripts = new.allScripts()
        return old.allScripts().filter { it.isEnabled }.all { o ->
            val n = newScripts.find { it.id == o.id } ?: return@all false
            uiHiderScript(o, n, mainDelayMinutes)
        }
    }

    /** Whether [n] keeps everything [o] enforced, including its hurdles. Call only for an enabled [o]. */
    private fun uiHiderScript(o: UiHiderScript, n: UiHiderScript, mainDelayMinutes: Int): Boolean {
        if (!n.isEnabled || n.packageName != o.packageName || n.source != o.source) return false
        val oldWait = uiHiderScriptDelayMinutes(o, mainDelayMinutes)
        if (oldWait == 0 && o.passwordHash.isNullOrEmpty()) return true
        // A new or changed password adds a shortcut past the wait, and so does a shorter wait.
        val passwordOk = n.passwordHash.isNullOrEmpty() || n.passwordHash == o.passwordHash
        return passwordOk && uiHiderScriptDelayMinutes(n, mainDelayMinutes) >= oldWait
    }

    /**
     * How long a change that loosens [script] waits when its password is not entered: its own
     * delay, else the main one. A script with a password and no delay waits the longest delay,
     * like an app group, so a forgotten password never locks it for good.
     */
    fun uiHiderScriptDelayMinutes(script: UiHiderScript, mainDelayMinutes: Int): Int {
        val delay = (script.changeDelayMinutes ?: mainDelayMinutes).coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
        return if (delay == 0 && !script.passwordHash.isNullOrEmpty()) SettingsChangeDelayConfig.MAX_DELAY_MINUTES else delay
    }

    /**
     * How long a weaker UIHider change waits: the longest wait among the enabled scripts it
     * loosens. Turning the whole feature off loosens every enabled script.
     */
    fun uiHiderDelayMinutes(old: UiHiderConfig, new: UiHiderConfig, mainDelayMinutes: Int): Int {
        if (!old.isActive) return mainDelayMinutes
        val enabled = old.allScripts().filter { it.isEnabled }
        val newScripts = new.allScripts().associateBy { it.id }
        val loosened = if (!new.isActive) enabled else enabled.filter { o ->
            val n = newScripts[o.id]
            n == null || !uiHiderScript(o, n, mainDelayMinutes)
        }
        return loosened.maxOfOrNull { uiHiderScriptDelayMinutes(it, mainDelayMinutes) } ?: mainDelayMinutes
    }

    private fun blockingSetting(type: AppBlockingType, oldJson: String, newJson: String): Boolean {
        if (oldJson == newJson) return true
        return when (type) {
            AppBlockingType.Usage -> {
                val o = parse<AppUsageConfig>(oldJson) ?: return false
                val n = parse<AppUsageConfig>(newJson) ?: return false
                usageLimitSameOrLower(o, n)
            }
            AppBlockingType.Timed -> {
                val o = parse<AppTimeConfig>(oldJson) ?: return false
                val n = parse<AppTimeConfig>(newJson) ?: return false
                appTimeCoverageSameOrWider(o, n)
            }
            // OnOpen has no comparable knobs; a changed config is treated as a reduction
            AppBlockingType.OnOpen -> false
        }
    }

    /**
     * The intervals are the times when the restriction is in force, so stricter means the new
     * intervals cover at least every minute the old ones did, on every day of the week.
     */
    private fun appTimeCoverageSameOrWider(old: AppTimeConfig, new: AppTimeConfig): Boolean {
        return timeCoverageSameOrWider(
            oldFor = { day -> if (old.isEveryday) old.everydayIntervals else old.dailyIntervals[day] ?: mutableListOf() },
            newFor = { day -> if (new.isEveryday) new.everydayIntervals else new.dailyIntervals[day] ?: mutableListOf() }
        )
    }

    private fun usageLimitSameOrLower(old: AppUsageConfig, new: AppUsageConfig): Boolean {
        val oldLimits =
            if (old.isDailyUniform) List(7) { old.uniformLimit } else old.dailyLimits.toList()
        val newLimits =
            if (new.isDailyUniform) List(7) { new.uniformLimit } else new.dailyLimits.toList()
        return oldLimits.size == 7 && newLimits.size == 7 &&
            newLimits.indices.all { newLimits[it] >= 0 && newLimits[it] <= oldLimits[it] }
    }

    private fun temporaryDisableSameOrShorter(
        oldActive: Boolean, oldUntil: Long, newActive: Boolean, newUntil: Long
    ): Boolean = if (newActive) newUntil == 0L
        else !oldActive && oldUntil > 0L && newUntil in 1..oldUntil

    private fun usageWindowsSameOrWider(old: AppTimeConfig, new: AppTimeConfig, usage: AppUsageConfig): Boolean {
        if (old == new) return true
        fun windowsFor(config: AppTimeConfig, day: Int): List<Pair<Int, Int>> {
            fun intervalsFor(index: Int) = if (config.isEveryday) config.everydayIntervals
                else config.dailyIntervals[index].orEmpty()
            return intervalsFor(day).map { it.toWindowRange() } +
                intervalsFor((day + 6) % 7)
                    .filter { it.toMinuteRange().first > it.toMinuteRange().second }
                    .map { it.toWindowRange().let { range -> range.first - 1440 to range.second - 1440 } }
        }
        // Usage resets at each interval start. Adjacent intervals cannot replace one window.
        return (0..6).all { day ->
            val limit = if (usage.isDailyUniform) usage.uniformLimit else usage.dailyLimits[day]
            if (limit <= 0L) return@all true
            val ranges = windowsFor(new, day).sortedBy { it.first }
            if (ranges.zipWithNext().any { (a, b) -> a.second > b.first }) return@all false
            windowsFor(old, day).all { range ->
                ranges.any { it.first <= range.first && it.second >= range.second }
            }
        }
    }

    private fun TimeInterval.toWindowRange(): Pair<Int, Int> {
        val range = toMinuteRange()
        return if (range.second < range.first) range.first to range.second + 1440 else range
    }

    private fun timeCoverageSameOrWider(
        oldFor: (Int) -> List<TimeInterval>,
        newFor: (Int) -> List<TimeInterval>
    ): Boolean {
        fun rangesFor(day: Int, intervalsFor: (Int) -> List<TimeInterval>): List<TimeInterval> {
            val today = intervalsFor(day)
            val previous = intervalsFor((day + 6) % 7)
            return today.flatMap { interval ->
                val range = interval.toMinuteRange()
                require(range.first in 0..1439 && range.second in 0..1440)
                if (range.first > range.second) listOf(interval.copy(endHour = 24, endMinute = 0))
                else listOf(interval)
            } + previous.filter { it.toMinuteRange().first > it.toMinuteRange().second }
                .map { it.copy(startHour = 0, startMinute = 0) }
        }
        return (0..6).all { day -> covers(rangesFor(day, newFor), rangesFor(day, oldFor)) }
    }

    /** True when the union of [covering] contains every minute of every interval in [covered]. */
    private fun covers(covering: List<TimeInterval>, covered: List<TimeInterval>): Boolean {
        val merged = mergeRanges(covering.map { it.toMinuteRange() })
        return covered.map { it.toMinuteRange() }
            .filter { it.first < it.second }
            .all { (start, end) -> merged.any { it.first <= start && end <= it.second } }
    }

    private fun TimeInterval.toMinuteRange(): Pair<Int, Int> =
        Pair(startHour * 60 + startMinute, endHour * 60 + endMinute)

    private fun mergeRanges(ranges: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val sorted = ranges.filter { it.first < it.second }.sortedBy { it.first }
        val merged = mutableListOf<Pair<Int, Int>>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.second) {
                merged[merged.size - 1] = Pair(last.first, maxOf(last.second, range.second))
            } else {
                merged.add(range)
            }
        }
        return merged
    }

    fun warningConfig(o: AppBlockerWarningScreenConfig, n: AppBlockerWarningScreenConfig): Boolean {
        // Message wording never changes how strong the block is
        if (o.copy(message = listOf()) == n.copy(message = listOf())) return true

        // With no way to unlock, nothing else on the warning screen matters. Without "on each open"
        // the usage limit still gives free time before the block starts.
        if (n.isProceedDisabled || n.isWarningDialogHidden) return !o.isOnOpenConfig || n.isOnOpenConfig

        // Different providers or conditions cannot be compared for restriction strength.
        if (o.externalUnlockCondition != null &&
            o.externalUnlockCondition != n.externalUnlockCondition) return false

        // "On each open" warns sooner, but one unlock then lasts until the user leaves the app.
        val onEachOpenOk = o.isOnOpenConfig == n.isOnOpenConfig
        // Websites use the unlock time even in an "on each open" group.
        val unlockTimeOk = n.timeInterval <= o.timeInterval && longestUnlockMs(n) <= longestUnlockMs(o)
        val neverUnlockedBefore = o.isProceedDisabled || o.isWarningDialogHidden
        val proceedDelayOk = n.proceedDelayInSecs >= o.proceedDelayInSecs
        val vibrateOk = !o.vibrateAndIncBrightness || n.vibrateAndIncBrightness
        val proceedLimitOk = when {
            o.proceedLimitEnabled && !n.proceedLimitEnabled -> false
            o.proceedLimitEnabled && n.proceedLimitEnabled ->
                n.allowedProceeds <= o.allowedProceeds && n.proceedsTimeWindowMn >= o.proceedsTimeWindowMn
            else -> true
        }
        // The warning screen asks for one task, so a second one could take the place of the first.
        val taskOk = unlockTasks(o).isEmpty() || unlockTasks(o) == unlockTasks(n)
        val qrOk = !n.isQrUnlockRequirementEnabled ||
            unlockKeysOk(o, o.isQrUnlockRequirementEnabled, o.qrKeys, n.qrKeys)
        val nfcOk = !n.isNfcUnlockRequirementEnabled ||
            unlockKeysOk(o, o.isNfcUnlockRequirementEnabled, o.nfcKeys, n.nfcKeys)
        // Another key may belong to someone who says yes more easily, or to the user.
        val friendOk = when {
            !n.isFriendUnlockRequirementEnabled -> true
            o.isFriendUnlockRequirementEnabled -> n.friendUnlockKey == o.friendUnlockKey
            else -> FriendUnlock.MAX_UNLOCK_MS <= longestUnlockMs(o)
        }
        // A new password could be one the user knows, so only keeping the same hash counts.
        val passwordOk = !o.isPasswordRequirementEnabled || !n.isPasswordRequirementEnabled ||
            n.passwordHash == o.passwordHash
        // Only a sentence that still has all of the old one in it is sure to take as much typing.
        val typingSentenceOk = !o.isTypingRequirementEnabled || o.typingSentence in n.typingSentence
        val adaptiveMathQuestionCountOk = when {
            !o.isAdaptiveMathRequirementEnabled || !n.isAdaptiveMathRequirementEnabled -> true
            else -> n.adaptiveMathQuestionCount.coerceAtLeast(1) >=
                o.adaptiveMathQuestionCount.coerceAtLeast(1)
        }
        val adaptiveMathStartingLevelOk = when {
            !o.isAdaptiveMathRequirementEnabled || !n.isAdaptiveMathRequirementEnabled -> true
            else -> n.adaptiveMathStartingLevel.coerceIn(1, 10) >=
                o.adaptiveMathStartingLevel.coerceIn(1, 10)
        }
        val focusGoalOk = when {
            o.isFocusGoalRequirementEnabled && !n.isFocusGoalRequirementEnabled -> false
            o.isFocusGoalRequirementEnabled && n.isFocusGoalRequirementEnabled ->
                n.focusGoalGroupId == o.focusGoalGroupId &&
                    n.focusGoalRequiredMinutes.coerceAtLeast(1) >=
                    o.focusGoalRequiredMinutes.coerceAtLeast(1)
            else -> true
        }
        val intentMinLengthOk = when {
            !o.isIntentRequirementEnabled || !n.isIntentRequirementEnabled -> true
            else -> n.minIntentLength.coerceAtLeast(1) >= o.minIntentLength.coerceAtLeast(1)
        }

        val backgroundWaitOk = !o.isBackgroundWaitRequirementEnabled ||
            !n.isBackgroundWaitRequirementEnabled || n.backgroundWaitMinutes >= o.backgroundWaitMinutes

        return !neverUnlockedBefore && onEachOpenOk && unlockTimeOk &&
            proceedDelayOk && vibrateOk && proceedLimitOk && taskOk && qrOk && nfcOk &&
            friendOk && passwordOk && typingSentenceOk && adaptiveMathQuestionCountOk && adaptiveMathStartingLevelOk &&
            focusGoalOk && intentMinLengthOk && backgroundWaitOk
    }

    private fun unlockTasks(config: AppBlockerWarningScreenConfig): List<String> = listOfNotNull(
        "qr".takeIf { config.isQrUnlockRequirementEnabled },
        "nfc".takeIf { config.isNfcUnlockRequirementEnabled },
        "typing".takeIf { config.isTypingRequirementEnabled },
        "intent".takeIf { config.isIntentRequirementEnabled },
        "math".takeIf { config.isAdaptiveMathRequirementEnabled },
        "external".takeIf { config.externalUnlockCondition != null },
        "friend".takeIf { config.isFriendUnlockRequirementEnabled },
        "password".takeIf { config.isPasswordRequirementEnabled },
        "background_wait".takeIf { config.isBackgroundWaitRequirementEnabled }
    )

    private fun longestUnlockMs(config: AppBlockerWarningScreenConfig): Long =
        if (config.isDynamicIntervalSettingAllowed) MAX_PICKED_UNLOCK_MINUTES * 60_000L else config.timeInterval

    /**
     * Shared "unlock keys may only get stricter" rule for QR and NFC. Adding a new key/tag weakens
     * the block; a kept key may not unlock for longer than before, and dynamic timing (-1) is only
     * same-or-stricter when it is unchanged. Keys set their own unlock time, so when they are first
     * turned on they may not unlock for longer than the warning screen did without them.
     */
    private fun unlockKeysOk(
        old: AppBlockerWarningScreenConfig,
        oldEnabled: Boolean,
        oldKeys: Map<String, Long>,
        newKeys: Map<String, Long>
    ): Boolean = newKeys.all { (key, duration) ->
        if (!oldEnabled) {
            val unlockMs = if (duration == -1L) MAX_PICKED_UNLOCK_MINUTES * 60_000L else duration
            return@all unlockMs <= longestUnlockMs(old)
        }
        val oldDuration = oldKeys[key] ?: return@all false
        if (oldDuration == -1L || duration == -1L) duration == oldDuration
        else duration <= oldDuration
    }

    private inline fun <reified T> parse(json: String): T? =
        runCatching { gson.fromJson(json, T::class.java) }.getOrNull()
}
