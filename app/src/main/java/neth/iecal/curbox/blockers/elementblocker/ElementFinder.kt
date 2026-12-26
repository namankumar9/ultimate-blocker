package neth.iecal.curbox.blockers.elementblocker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import neth.iecal.curbox.data.models.BlockedElement
import java.util.Locale

/**
 * Turns a part of a screen the user tapped into a [BlockedElement], and finds it again later.
 *
 * Nodes are left to the garbage collector. Recycling them has done nothing since Android 13, and
 * before that it only saved a little memory.
 */
object ElementFinder {

    private const val MAX_NODES = 4000
    private const val MAX_LABEL_DEPTH = 3
    private const val MAX_LABEL_LENGTH = 60
    private const val MAX_CLIMB = 4
    private val TAB_ROW_SIZE = 2..8

    /** One look at a screen. The full list of nodes is only read when a rule needs it. */
    class Screen(val root: AccessibilityNodeInfo) {
        val bounds: Rect = boundsOf(root)
        val visibleNodes: List<AccessibilityNodeInfo> by lazy {
            val out = ArrayList<AccessibilityNodeInfo>()
            var visited = 0
            fun visit(node: AccessibilityNodeInfo) {
                if (visited++ >= MAX_NODES) return
                if (node.isVisibleToUser) out.add(node)
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            visit(root)
            out
        }
    }

    fun boundsOf(node: AccessibilityNodeInfo): Rect = Rect().also(node::getBoundsInScreen)

    /** Every part of [screen] that [element] describes and the user can see. */
    fun find(screen: Screen, element: BlockedElement): List<AccessibilityNodeInfo> {
        val candidates = when {
            element.path.isNotEmpty() -> listOfNotNull(nodeAt(screen.root, element.path))
            element.needsFullSearch -> screen.visibleNodes
            element.viewId.isNotEmpty() -> screen.root.findAccessibilityNodeInfosByViewId(element.viewId).orEmpty()
            element.label.isNotEmpty() ->
                screen.root.findAccessibilityNodeInfosByText(element.label).orEmpty()
                    .mapNotNull { hit -> ancestorMatching(hit, element) }
            else -> emptyList()
        }
        return candidates.filter { matches(it, element) && isOnScreen(it, screen) }.distinct()
    }

    /**
     * The smallest description that finds [node] again on [screen]. With [everyOneLikeIt] it also
     * finds the others of its kind, such as every ad in a list.
     */
    fun describe(screen: Screen, node: AccessibilityNodeInfo, everyOneLikeIt: Boolean): BlockedElement {
        val viewId = node.viewIdResourceName.orEmpty()
        val base = BlockedElement(
            packageName = screen.root.packageName?.toString().orEmpty(),
            name = nameOf(node),
            viewId = viewId,
            className = node.className?.toString().orEmpty()
        )
        val labeled = base.copy(label = labelKey(labelOf(node, screen)))
        fun finds(element: BlockedElement, onlyThis: Boolean): BlockedElement? =
            listOf(element, element.copy(needsFullSearch = true)).firstOrNull {
                val found = find(screen, it)
                node in found && (!onlyThis || found.size == 1)
            }

        // Android's own ids, like button1, mean different buttons on different screens.
        val idIsSpecific = viewId.isNotEmpty() && !viewId.startsWith("android:")
        if (everyOneLikeIt) {
            if (viewId.isNotEmpty()) finds(base, onlyThis = false)?.let { return it }
            if (labeled.label.isNotEmpty()) finds(labeled, onlyThis = false)?.let { return it }
        }
        if (idIsSpecific) finds(base, onlyThis = true)?.let { return it }
        if (labeled.label.isNotEmpty()) finds(labeled, onlyThis = true)?.let { return it }
        val path = pathOf(node)
        // Text on something that is found by its place is likely to change, like a post in a feed.
        return base.copy(path = path)
    }

    /**
     * What the user most likely meant by tapping at a point: the button or tab around it, not the
     * icon inside. [chain] runs from the whole screen to the smallest part under the finger.
     */
    fun bestMatch(chain: List<AccessibilityNodeInfo>, screen: Rect): Int {
        val button = chain.indexOfLast { it.isClickable || it.isSelected }
        return if (button > 0 && areaOf(boundsOf(chain[button])) * 2 < areaOf(screen)) button else chain.lastIndex
    }

    /** Whether [node] covers so much of [screen] that blocking it would block the whole app. */
    fun fillsScreen(node: AccessibilityNodeInfo, screen: Screen): Boolean =
        areaOf(boundsOf(node)) * 10 >= areaOf(screen.bounds) * 9

    /**
     * Parts under a point, from the whole screen to the smallest one. Later siblings are on top,
     * but one that fills the screen, like an empty layer kept for popups, never hides the others.
     */
    fun chainAt(screen: Screen, x: Int, y: Int): List<AccessibilityNodeInfo> {
        var visited = 0
        fun visit(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
            if (visited++ >= MAX_NODES) return null
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i) ?: continue
                visit(child)?.let { return listOf(node) + it }
            }
            val isHit = node.isVisibleToUser && boundsOf(node).contains(x, y) && !fillsScreen(node, screen)
            return if (isHit) listOf(node) else null
        }
        return visit(screen.root).orEmpty()
    }

    /** The row [node] belongs to when it is a tab: a few siblings with exactly one selected. */
    fun tabRowOf(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
        val row = childrenOf(node.parent ?: return null)
        if (row.size !in TAB_ROW_SIZE || node !in row) return null
        return row.takeIf { it.count(::isSelected) == 1 }
    }

    /** Some apps mark the tab as selected, others only the icon inside it. */
    fun isSelected(tab: AccessibilityNodeInfo): Boolean = tab.isSelected ||
        childrenOf(tab).any { child -> child.isSelected || childrenOf(child).any { it.isSelected } }

    fun childrenOf(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        (0 until node.childCount).mapNotNull(node::getChild)

    /**
     * The part of a label that stays the same. "Chats, 3 unread" becomes "chats", and
     * "1,234 likes" becomes "likes". The result is always a piece of the original text, so
     * Android's text search can look for it.
     */
    fun labelKey(raw: String?): String = raw.orEmpty()
        .dropWhile { !it.isLetter() }
        .takeWhile { it != ',' && it != '\n' }
        .take(MAX_LABEL_LENGTH)
        .dropLastWhile { !it.isLetter() }
        .lowercase(Locale.ROOT)

    private fun matches(node: AccessibilityNodeInfo, element: BlockedElement): Boolean =
        (element.viewId.isEmpty() || node.viewIdResourceName == element.viewId) &&
            (element.className.isEmpty() || node.className?.toString() == element.className) &&
            (element.label.isEmpty() || labelKey(labelOf(node, null)) == element.label)

    private fun isOnScreen(node: AccessibilityNodeInfo, screen: Screen): Boolean {
        if (!node.isVisibleToUser) return false
        val bounds = boundsOf(node)
        return !bounds.isEmpty && Rect.intersects(bounds, screen.bounds)
    }

    /** Text search finds the words, which often sit inside the button that was picked. */
    private fun ancestorMatching(hit: AccessibilityNodeInfo, element: BlockedElement): AccessibilityNodeInfo? {
        var node: AccessibilityNodeInfo? = hit
        repeat(MAX_CLIMB + 1) {
            val current = node ?: return null
            if (matches(current, element)) return current
            node = current.parent
        }
        return null
    }

    /**
     * The words on [node], or the first words inside it. Given a [screen], a big area without words
     * of its own gets none, since the first words inside it are just whatever is there now.
     */
    private fun labelOf(node: AccessibilityNodeInfo, screen: Screen?): String? {
        ownLabel(node)?.let { return it }
        if (screen != null && areaOf(boundsOf(node)) * 5 > areaOf(screen.bounds)) return null
        fun inside(parent: AccessibilityNodeInfo, depth: Int): String? {
            if (depth > MAX_LABEL_DEPTH) return null
            for (child in childrenOf(parent)) (ownLabel(child) ?: inside(child, depth + 1))?.let { return it }
            return null
        }
        return inside(node, 1)
    }

    private fun ownLabel(node: AccessibilityNodeInfo): String? =
        listOf(node.contentDescription, node.text).firstNotNullOfOrNull { words ->
            words?.toString()?.takeIf { labelKey(it).isNotEmpty() }
        }

    /** A name a person would recognize, or an empty one when the app gives nothing to go by. */
    private fun nameOf(node: AccessibilityNodeInfo): String {
        val words = labelKey(labelOf(node, null)).ifEmpty {
            node.viewIdResourceName.orEmpty().substringAfterLast('/').replace('_', ' ').trim()
        }
        return words.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    private fun areaOf(bounds: Rect): Long = bounds.width().toLong() * bounds.height()

    /** Each step is a class name and its place among siblings of that class, from the top down. */
    private fun pathOf(node: AccessibilityNodeInfo): String {
        val steps = ArrayList<String>()
        var current = node
        while (steps.size < 100) {
            val parent = current.parent ?: break
            val sameClass = childrenOf(parent).filter { it.className == current.className }
            steps.add("${current.className}[${sameClass.indexOf(current).coerceAtLeast(0)}]")
            current = parent
        }
        return steps.asReversed().joinToString(">")
    }

    private fun nodeAt(root: AccessibilityNodeInfo, path: String): AccessibilityNodeInfo? =
        path.split('>').fold(root as AccessibilityNodeInfo?) { node, step ->
            val index = step.substringAfterLast('[').removeSuffix("]").toIntOrNull() ?: return null
            val className = step.substringBeforeLast('[')
            childrenOf(node ?: return null).filter { it.className?.toString() == className }.getOrNull(index)
        }
}
