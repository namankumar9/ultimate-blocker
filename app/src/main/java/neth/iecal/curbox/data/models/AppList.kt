package neth.iecal.curbox.data.models

/**
 * A named, reusable set of apps. App groups link to lists by id, so editing a list changes
 * every group that uses it. Called "app list" in the UI because "app group" already names
 * the blocking rule.
 */
data class AppList(
    val id: String = "",
    val name: String = "",
    val packages: List<String> = listOf(),
    /** Apps installed after this list opted in are added to [packages] automatically. */
    val autoAddNewApps: Boolean = false,
    /** Like [AppGroup.autoAddCheckedUntilMs]: an auto-added app the user removes stays removed. */
    val autoAddCheckedUntilMs: Long = 0L,
)

/** The lists with [list] added, or in place of the one with the same id. */
fun List<AppList>.withList(list: AppList): List<AppList> =
    if (any { it.id == list.id }) map { if (it.id == list.id) list else it } else this + list

/** True when new installs join this group, on its own or through a linked list. */
fun AppGroup.catchesNewApps(lists: List<AppList>): Boolean {
    if (autoAddNewApps) return true
    val linked = appListIds.toHashSet()
    return lists.any { it.id in linked && it.autoAddNewApps }
}

/** Every app this group blocks: its own picks plus the apps in each linked list. */
fun AppGroup.allPackages(lists: List<AppList>): Set<String> {
    val linked = appListIds.toHashSet()
    return (selectedPackages + lists.filter { it.id in linked }.flatMap { it.packages })
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toSet()
}

/**
 * The groups with [AppGroup.selectedPackages] expanded to include their linked lists.
 * Only for reading: never save these back, or the link to the lists is lost.
 */
fun Settings.resolvedAppGroups(): List<AppGroup> = blockedAppGroups.map { group ->
    if (group.appListIds.isEmpty()) group
    else group.copy(selectedPackages = group.allPackages(appLists).toList())
}
