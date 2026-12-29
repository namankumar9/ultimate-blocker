package neth.iecal.curbox.data.models

/** A heading in the UI Hider lists: a folder the user made, or an app for everything not in one. */
data class UiHiderFolder<T>(
    /** Tells a user's folder and an app of the same name apart. */
    val key: String,
    val name: String,
    val isUserMade: Boolean,
    val items: List<T>
)

/** Sorts [items] under the user's folders first, then under their apps, both by name. */
fun <T> groupIntoFolders(
    items: List<T>,
    folders: Map<String, String>,
    id: (T) -> String,
    packageName: (T) -> String,
    appLabel: (String) -> String
): List<UiHiderFolder<T>> {
    val (inFolders, loose) = items.partition { id(it) in folders }
    val userMade = inFolders.groupBy { folders.getValue(id(it)) }
        .map { (name, found) -> UiHiderFolder("folder:$name", name, true, found) }
    val apps = loose.groupBy(packageName)
        .map { (app, found) -> UiHiderFolder("app:$app", appLabel(app), false, found) }
    return userMade.sortedBy { it.name.lowercase() } + apps.sortedBy { it.name.lowercase() }
}

/** The folder names in use. A folder lasts as long as something is in it. */
val Settings.uiHiderFolderNames: List<String>
    get() = uiHiderFolders.values.distinct().sortedBy { it.lowercase() }

/** Puts [itemId] in [folder], or back under its app when [folder] is blank. */
fun Settings.withItemInFolder(itemId: String, folder: String): Settings {
    val name = existingFolderName(folder)
    return copy(uiHiderFolders = if (name.isEmpty()) uiHiderFolders - itemId else uiHiderFolders + (itemId to name))
}

/** Renames [folder]. A name another folder has joins the two, and a blank one removes the folder. */
fun Settings.withFolderRenamed(folder: String, newName: String): Settings {
    val name = if (newName.trim().equals(folder, ignoreCase = true)) newName.trim() else existingFolderName(newName)
    return copy(
        uiHiderFolders = if (name.isEmpty()) uiHiderFolders.filterValues { it != folder }
        else uiHiderFolders.mapValues { if (it.value == folder) name else it.value }
    )
}

/** Typing "shorts" means the folder "Shorts" that is already there. */
private fun Settings.existingFolderName(typed: String): String {
    val name = typed.trim()
    return uiHiderFolders.values.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
}
