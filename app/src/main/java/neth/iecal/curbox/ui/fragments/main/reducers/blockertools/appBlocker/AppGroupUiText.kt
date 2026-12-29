package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Context
import android.text.format.DateFormat
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppList
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.allPackages
import neth.iecal.curbox.data.models.partialActivities
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.data.models.hasWebsites
import neth.iecal.curbox.data.models.websiteCount
import neth.iecal.curbox.utils.AppGroupScheduleConflict
import neth.iecal.curbox.utils.isAllDaySchedule
import java.util.Calendar

/**
 * "3 Apps + 2 activities, 4 Websites • All day • Near home". App counts include the apps of
 * linked [appLists].
 */
fun Context.appGroupDetails(
    group: AppGroup,
    appLists: List<AppList> = emptyList(),
    elements: List<BlockedElement> = emptyList(),
    scripts: List<UiHiderScript> = emptyList()
): String {
    val appCount = group.allPackages(appLists).size
    val activityCount = group.partialActivities(appLists).size
    val apps = getString(R.string.group_details_apps_only, appCount).let { apps ->
        if (activityCount == 0) apps
        else getString(
            R.string.select_apps_activities_part,
            apps,
            resources.getQuantityString(R.plurals.activity_count, activityCount, activityCount)
        )
    }
    val withWebsites = if (!group.hasWebsites) apps
        else getString(R.string.group_details_apps_and_websites_custom, apps, group.websiteCount)
    val partCount = elements.count { it.id in group.blockedElementIds }
    val withParts = if (partCount == 0) withWebsites
        else getString(
            R.string.group_details_with_parts,
            withWebsites,
            resources.getQuantityString(R.plurals.app_part_count, partCount, partCount)
        )
    val scriptCount = scripts.count { it.id in group.uiHiderScriptIds }
    val contents = if (scriptCount == 0) withParts
        else getString(
            R.string.group_details_with_parts,
            withParts,
            resources.getQuantityString(R.plurals.focus_group_ui_hider_scripts, scriptCount, scriptCount)
        )
    val withSchedule = group.config?.schedule
        ?.let { getString(R.string.group_details_with_schedule, contents, appGroupScheduleSummary(it)) }
        ?: contents
    return if (!group.locationConfig.isInEffect) withSchedule
        else getString(R.string.group_details_with_schedule, withSchedule, appGroupLocationSummary(group.locationConfig))
}

fun Context.appGroupScheduleSummary(config: AppTimeConfig): String {
    if (config.isAllDaySchedule()) {
        return getString(R.string.schedule_summary_all_day)
    }

    val dailyInterval = config.everydayIntervals.singleOrNull()
    if (config.isEveryday && dailyInterval != null) {
        return getString(
            R.string.schedule_summary_daily,
            formatScheduleTime(dailyInterval.startHour, dailyInterval.startMinute),
            formatScheduleTime(dailyInterval.endHour, dailyInterval.endMinute)
        )
    }

    val weekdayInterval = config.singleWeekdayInterval()
    if (weekdayInterval != null) {
        return getString(
            R.string.schedule_summary_weekdays,
            formatScheduleTime(weekdayInterval.startHour, weekdayInterval.startMinute),
            formatScheduleTime(weekdayInterval.endHour, weekdayInterval.endMinute)
        )
    }

    return getString(R.string.schedule_summary_custom)
}

/** "Only at Office", "Everywhere except 3 places" and so on. Call only for a config that is in effect. */
fun Context.appGroupLocationSummary(config: AppGroupLocationConfig): String {
    val places = config.places.singleOrNull()?.name
        ?: resources.getQuantityString(R.plurals.location_place_count, config.places.size, config.places.size)
    val summary = if (config.blockOutside) R.string.location_summary_outside else R.string.location_summary_inside
    return getString(summary, places)
}

fun Context.appGroupConflictMessage(conflicts: List<AppGroupScheduleConflict>): String {
    return conflicts.joinToString("\n\n") { conflict ->
        val appNames = conflict.sharedPackages
            .map(::applicationLabel)
            .sorted()
            .joinToString(", ")
        getString(
            R.string.schedule_conflict_item,
            appNames,
            conflict.group.name
        )
    }
}

private fun Context.formatScheduleTime(hour: Int, minute: Int): String {
    val calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour % 24)
        set(Calendar.MINUTE, minute)
    }
    return DateFormat.getTimeFormat(this).format(calendar.time)
}

private fun AppTimeConfig.singleWeekdayInterval(): TimeInterval? {
    if (isEveryday) return null
    val activeDays = dailyIntervals
        .filterValues(List<TimeInterval>::isNotEmpty)
        .keys
    if (activeDays != setOf(1, 2, 3, 4, 5)) return null

    val mondayInterval = dailyIntervals[1]?.singleOrNull() ?: return null
    return if ((2..5).all { dailyIntervals[it]?.singleOrNull() == mondayInterval }) {
        mondayInterval
    } else {
        null
    }
}

private fun Context.applicationLabel(packageName: String): String {
    return try {
        val appInfo = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(appInfo).toString()
    } catch (_: Exception) {
        packageName
    }
}
