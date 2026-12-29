package neth.iecal.curbox.data.models

data class AppGroup(
    val id: String = "",
    val name: String = "name",
    val selectedPackages: List<String> = listOf(),
    /** Ids of [AppList]s whose apps this group also blocks. See [allPackages]. */
    val appListIds: List<String> = listOf(),
    /**
     * Single activities (screens) blocked without blocking their whole app, each as
     * "package/ActivityClass". They follow the group's schedule and warning screen only;
     * the usage limit does not apply to them. See [BlockedActivity].
     */
    val selectedActivities: List<String> = listOf(),
    /** Websites and keywords blocked by this group. They share its schedule and usage limit. */
    val selectedKeywords: List<String> = listOf(),
    /** Website lists imported from files. Their websites are in WebsiteLists, not in settings. */
    val websiteLists: List<WebsiteListRef> = listOf(),
    /**
     * Ids of the [BlockedElement]s this group blocks. Like activities, they follow its schedule,
     * places, and warning screen, but not its usage limit. An id stays after its part is deleted.
     */
    val blockedElementIds: List<String> = listOf(),
    /** Ids of the [UiHiderScript]s that run while this group blocks. They follow the same rules as [blockedElementIds]. */
    val uiHiderScriptIds: List<String> = listOf(),
    val config: AppGroupConfig? = null,
    val isActive: Boolean = false,
    /** Non-zero only while the group is using the opt-in temporary-disable escape hatch. */
    val temporarilyDisabledUntilMs: Long = 0L,
    val warningScreenConfig : AppBlockerWarningScreenConfig = AppBlockerWarningScreenConfig(),
    /** Apps installed after this group opted in are added to [selectedPackages] automatically. */
    val autoAddNewApps: Boolean = false,
    /**
     * Apps first installed after this moment are still to be added. Advanced after every check,
     * so an auto-added app the user later removes from the group stays removed.
     */
    val autoAddCheckedUntilMs: Long = 0L,
    /**
     * This group's own settings change delay in minutes. Null uses the main delay. Unlike the
     * main delay, it applies even while the main delay is switched off.
     */
    val changeDelayMinutes: Int? = null,
    /**
     * "salt:hash" of this group's edit password, empty when it has none. Entering it lets a
     * weaker change apply at once instead of waiting out the delay. See
     * [neth.iecal.curbox.utils.WarningPassword] for the format.
     */
    val editPasswordHash: String = "",
    /**
     * When this group turns itself back on automatically. See [AppGroupAutostartConfig].
     * Autostart only ever switches the group on, so gaining or widening it counts as a
     * stricter change and removing it waits out the group's delay like any other loosening.
     */
    val autostartConfig: AppGroupAutostartConfig = AppGroupAutostartConfig(),
    /**
     * Limits the group to places. While it is on, the group blocks only when the phone is at
     * one of its places, or only when it is at none of them, on top of its schedule and usage limit.
     */
    val locationConfig: AppGroupLocationConfig = AppGroupLocationConfig(),
    // Kept only so settings written by older versions can be migrated.
    @Deprecated("Use config")
    val blockingType: AppBlockingType = AppBlockingType.Usage, // "USAGE" or "TIME"
    @Deprecated("Use config")
    val setting:String = "",
    @Deprecated("Use config")
    val linkedTimeGroupId: String? = null,
)

/** A website list imported from a file. */
data class WebsiteListRef(
    /** A hash of the list's websites, which also names the file they are saved in. */
    val id: String = "",
    /** The name of the file it was imported from. */
    val name: String = "",
    val count: Int = 0
)

/** Websites and keywords typed into the group plus those in its imported lists. */
val AppGroup.websiteCount: Int get() = selectedKeywords.size + websiteLists.sumOf { it.count }

val AppGroup.hasWebsites: Boolean get() = selectedKeywords.isNotEmpty() || websiteLists.isNotEmpty()

enum class AppBlockingType{
    Usage, Timed, OnOpen
}

/** How a group switches itself back on. See [AppGroupAutostartConfig]. */
enum class AutostartMode {
    /** No autostart. */
    None,
    /** Switch on once at [AppGroupAutostartConfig.oneTimeAtMs], then clear itself. */
    OneTime,
    /** Switch on every chosen day at [AppGroupAutostartConfig.timeOfDayMinutes]. */
    TimeOfDay,
}

/**
 * Turns a group on automatically. It never turns a group off, so it only makes the block
 * stronger. The user sets [mode] and its times; [nextFireAtMs] is bookkeeping the app fills
 * in, the wall clock moment of the next switch on, and must not be edited by hand.
 */
data class AppGroupAutostartConfig(
    val mode: AutostartMode = AutostartMode.None,
    /** OneTime: wall clock millis to switch on. */
    val oneTimeAtMs: Long = 0L,
    /** TimeOfDay: minutes past midnight to switch on, 0..1439. */
    val timeOfDayMinutes: Int = 0,
    /** TimeOfDay: days it fires on, 0 = Sunday through 6 = Saturday. */
    val days: List<Int> = emptyList(),
    /** The next switch on, in wall clock millis. 0 when nothing is scheduled. */
    val nextFireAtMs: Long = 0L,
)

/** A circle on the map: [radiusMeters] around [latitude], [longitude]. */
data class SavedPlace(
    val id: String = "",
    val name: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val radiusMeters: Int = 200,
)

data class AppGroupLocationConfig(
    /** Limits where the group blocks to [places], or to everywhere else with [blockOutside]. */
    val isEnabled: Boolean = false,
    val places: List<SavedPlace> = emptyList(),
    /** "Everywhere except these places". The group blocks only while the phone is at none of [places]. */
    val blockOutside: Boolean = false,
) {
    /** True when this config actually limits where the group blocks. */
    val isInEffect: Boolean get() = isEnabled && places.isNotEmpty()
}

data class ScheduledUsageConfig(
    val schedule: AppTimeConfig = AppTimeConfig.allDay(),
    val usage: AppUsageConfig = AppUsageConfig()
)

typealias AppGroupConfig = ScheduledUsageConfig

data class AppTimeConfig(
    var isEveryday: Boolean = true,
    var everydayIntervals: MutableList<TimeInterval> = mutableListOf(TimeInterval()),
    var dailyIntervals: MutableMap<Int, MutableList<TimeInterval>> = mutableMapOf()
) {
    companion object {
        fun allDay() = AppTimeConfig(
            isEveryday = true,
            everydayIntervals = mutableListOf(TimeInterval(0, 0, 24, 0))
        )
    }
}


data class AppUsageConfig(
    var isDailyUniform: Boolean = true,
    var uniformLimit: Long = 60,
    val dailyLimits: LongArray = LongArray(7) { 0 } // 0=Sunday
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as AppUsageConfig

        if (isDailyUniform != other.isDailyUniform) return false
        if (uniformLimit != other.uniformLimit) return false
        if (!dailyLimits.contentEquals(other.dailyLimits)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = isDailyUniform.hashCode()
        result = 31 * result + uniformLimit.hashCode()
        result = 31 * result + dailyLimits.contentHashCode()
        return result
    }
}
