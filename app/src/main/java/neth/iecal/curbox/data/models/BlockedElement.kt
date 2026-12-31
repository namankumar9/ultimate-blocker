package neth.iecal.curbox.data.models

/**
 * One part of an app the user picked to block, such as a button, a tab, or an area. It blocks
 * nothing by itself: the App Pause groups that list it in [AppGroup.blockedElementIds] decide when.
 *
 * [viewId], [className], [label], and [path] say how to find it again. An empty one is not
 * checked, so a rule holds only as much as it needs to tell the part from everything around it.
 */
data class BlockedElement(
    val id: String = "",
    val packageName: String = "",
    /** What the user sees in the list. */
    val name: String = "",
    val viewId: String = "",
    val className: String = "",
    /** Text on the part, without counts, as made by ElementFinder.labelKey. */
    val label: String = "",
    /** Where the part sits in the screen's tree. Only used when nothing else tells it apart. */
    val path: String = "",
    /** Android's quick search cannot see this part, so the whole screen has to be read. */
    val needsFullSearch: Boolean = false,
    /** The part is a tab. If its page opens anyway, the user is sent back to another tab. */
    val leavesTab: Boolean = false,
    /** Greyed out instead of hidden. It cannot be tapped either way. */
    val isGreyedOut: Boolean = false,
    /** The user's or an AI's own words about the item. Changes nothing it does. */
    val notes: String = ""
) {
    fun hasSameTarget(other: BlockedElement): Boolean =
        packageName == other.packageName && viewId == other.viewId && className == other.className &&
            label == other.label && path == other.path
}

/** The groups that enforce now, or come back by themselves, and block part [elementId]. */
fun Settings.groupsBlockingElement(elementId: String): List<AppGroup> = blockedAppGroups.filter {
    (it.isActive || it.temporarilyDisabledUntilMs > 0L) && elementId in it.blockedElementIds
}
