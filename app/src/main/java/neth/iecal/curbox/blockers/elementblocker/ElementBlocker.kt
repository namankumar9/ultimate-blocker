package neth.iecal.curbox.blockers.elementblocker

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.nextChangeAfter

/**
 * Blocks the parts of apps the user picked with [ElementPicker], while a group that lists them
 * blocks. [appBlocker] knows that, since it keeps the groups' unlocks and place rules.
 *
 * Every blocked part gets a cover. Tapping it opens the group's warning screen. A blocked tab can
 * still open in other ways, such as a swipe. Then its page is covered and the user is sent back to
 * the tab they came from. That taps the other tab instead of pressing back, since back could close the app, which
 * would then open on the blocked tab again.
 */
class ElementBlocker(private val appBlocker: AppBlocker) {

    companion object {
        private const val CHECK_GAP_MS = 80L
        /** Reading a whole screen costs more, so it happens less often. */
        private const val FULL_SEARCH_GAP_MS = 250L
        private const val TAB_TAP_GAP_MS = 600L
        /** Screens keep moving for a while after they open. */
        private val SETTLE_DELAYS_MS = longArrayOf(200L, 600L, 1_500L)
    }

    private lateinit var service: BaseBlockingService
    private lateinit var covers: ElementCovers
    private var scope: CoroutineScope? = null
    private var settleJob: Job? = null
    private val checks = Channel<Unit>(Channel.CONFLATED)

    private class Rule(val element: BlockedElement, val groups: List<AppGroup>)

    @Volatile private var rulesByPackage: Map<String, List<Rule>> = emptyMap()
    private var scheduleJob: Job? = null
    @Volatile private var shownCovers: List<ElementCover> = emptyList()

    /** The place in its row of the last allowed tab, for each blocked tab. */
    private val lastOpenTabs = HashMap<String, Int>()
    private var lastTabTapAt = 0L

    fun setup(service: BaseBlockingService) {
        this.service = service
        covers = ElementCovers(service, ::onCoverTapped)
        scope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { this.scope = it }
        scope.launch {
            service.dataStoreManager.settings
                .map { it.blockedElements to it.blockedAppGroups }
                .distinctUntilChanged()
                .collect { (elements, allGroups) ->
                    val groups = allGroups.upgradeLegacyAppGroupConfigs().filter { it.isActive }
                    rulesByPackage = elements
                        .map { element -> Rule(element, groups.filter { element.id in it.blockedElementIds }) }
                        .filter { it.groups.isNotEmpty() }
                        .groupBy { it.element.packageName }
                    checks.trySend(Unit)
                    recheckWhenSchedulesChange()
                }
        }
        scope.launch {
            for (check in checks) {
                val gap = try {
                    checkScreen()
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.e("ElementBlocker", "Check failed", t)
                    CrashLogger(service).logNonFatalError(Exception(t))
                    FULL_SEARCH_GAP_MS
                }
                delay(gap)
            }
        }
    }

    fun onEvent(event: AccessibilityEvent) {
        val hasElements = rulesByPackage.containsKey(event.packageName?.toString())
        // Other apps only matter while a cover is up, since it may have to go.
        if (!hasElements && shownCovers.isEmpty()) return
        checks.trySend(Unit)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) checkUntilSettled()
    }

    /** Checks the open app again, after a group was unlocked, locked again, or its place rule changed. */
    fun recheck() {
        checks.trySend(Unit)
    }

    /** A schedule can start or end while the app stays open and sends no events. */
    private fun recheckWhenSchedulesChange() {
        scheduleJob?.cancel()
        scheduleJob = scope?.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val next = rulesByPackage.values.flatten().flatMap { it.groups }.distinctBy { it.id }
                    .mapNotNull { it.config?.schedule?.nextChangeAfter(now) }
                    .minOrNull() ?: break
                delay((next - now).coerceAtLeast(0L) + 500L)
                checks.trySend(Unit)
            }
        }
    }

    private fun onCoverTapped(elementId: String) {
        try {
            val rule = rulesByPackage.values.flatten().find { it.element.id == elementId } ?: return
            val group = rule.groups.firstOrNull { appBlocker.isBlockingElements(it) } ?: return
            val name = rule.element.name.ifEmpty { service.getString(R.string.element_picker_unnamed) }
            appBlocker.showElementWarning(rule.element.packageName, name, group)
        } catch (e: Exception) {
            Log.e("ElementBlocker", "Failed to show the warning", e)
            CrashLogger(service).logNonFatalError(e)
        }
    }

    fun onDestroy() {
        scope?.cancel()
        scope = null
        if (::covers.isInitialized) covers.show(emptyList())
        shownCovers = emptyList()
    }

    private fun checkUntilSettled() {
        settleJob?.cancel()
        settleJob = scope?.launch {
            for (delayMs in SETTLE_DELAYS_MS) {
                delay(delayMs)
                checks.trySend(Unit)
            }
        }
    }

    /** Returns how long to wait before the next check. */
    private fun checkScreen(): Long {
        if (rulesByPackage.isEmpty() && shownCovers.isEmpty()) return CHECK_GAP_MS
        val root = service.rootInActiveWindow ?: return CHECK_GAP_MS
        val elements = rulesByPackage[root.packageName?.toString()].orEmpty()
            .filter { rule -> rule.groups.any { appBlocker.isBlockingElements(it) } }
            .map { it.element }
        val screen = ElementFinder.Screen(root)
        val found = elements.map { it to ElementFinder.find(screen, it) }

        val wanted = ArrayList<ElementCover>()
        found.forEach { (element, nodes) ->
            nodes.forEachIndexed { index, node ->
                wanted += ElementCover("${element.id}#$index", ElementFinder.boundsOf(node), element.isGreyedOut, element.id)
            }
        }
        val blockedTabs = found.filter { it.first.leavesTab }
            .flatMap { (element, nodes) -> nodes.map { element.id to it } }
        for ((id, tab) in blockedTabs) {
            val row = ElementFinder.tabRowOf(tab) ?: continue
            if (!ElementFinder.isSelected(tab)) {
                val open = row.indexOfFirst(ElementFinder::isSelected)
                if (blockedTabs.none { it.second == row[open] }) lastOpenTabs[id] = open
                continue
            }
            wanted += ElementCover("$id#page", pageBeside(tab, row, screen.bounds), isGreyedOut = false)
            leaveTab(row, lastOpenTabs[id], blockedTabs.map { it.second })
        }

        if (wanted != shownCovers) {
            shownCovers = wanted
            covers.show(wanted)
        }
        return if (elements.any { it.needsFullSearch }) FULL_SEARCH_GAP_MS else CHECK_GAP_MS
    }

    private fun leaveTab(row: List<AccessibilityNodeInfo>, lastOpen: Int?, blocked: List<AccessibilityNodeInfo>) {
        val now = SystemClock.uptimeMillis()
        if (now - lastTabTapAt < TAB_TAP_GAP_MS) return
        lastTabTapAt = now
        // If the tap does not land, the next check tries again.
        checkUntilSettled()
        val others = listOfNotNull(lastOpen?.let(row::getOrNull)) + row
        others.distinct().filter { it !in blocked }.any(::tap)
    }

    private fun tap(tab: AccessibilityNodeInfo): Boolean {
        val target = if (tab.isClickable) tab else ElementFinder.childrenOf(tab).firstOrNull { it.isClickable }
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    /** The biggest area next to the row of tabs, which is where the tab's page shows. */
    private fun pageBeside(tab: AccessibilityNodeInfo, row: List<AccessibilityNodeInfo>, screen: Rect): Rect {
        val tabs = ElementFinder.boundsOf(tab)
        row.forEach { tabs.union(ElementFinder.boundsOf(it)) }
        return listOf(
            Rect(screen.left, screen.top, screen.right, tabs.top),
            Rect(screen.left, tabs.bottom, screen.right, screen.bottom),
            Rect(screen.left, screen.top, tabs.left, screen.bottom),
            Rect(tabs.right, screen.top, screen.right, screen.bottom)
        ).maxByOrNull { if (it.isEmpty) 0L else it.width().toLong() * it.height() } ?: Rect(screen)
    }
}
