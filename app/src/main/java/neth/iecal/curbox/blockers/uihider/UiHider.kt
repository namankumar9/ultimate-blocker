package neth.iecal.curbox.blockers.uihider

import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.BaseBlocker
import neth.iecal.curbox.blockers.uihider.script.Budget
import neth.iecal.curbox.blockers.uihider.script.Interpreter
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptError
import neth.iecal.curbox.blockers.uihider.script.Stmt
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.data.models.runningFocusGroup
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.nextChangeAfter

/**
 * Advanced, scriptable view hider. Each user script is bound to a package and runs in the
 * background only while that app is foreground and a group that lists it blocks, or a focus
 * session asks for it. Scripts read the accessibility tree, compute geometry, and draw overlays /
 * press back / press home. [appBlocker] knows which groups block, since it keeps their unlocks
 * and place rules. Tapping an overlay opens the group's warning screen.
 *
 * Robustness: every run is sandboxed with a [Budget] and wrapped in try/catch so a faulty or
 * runaway script can never crash or hang the accessibility service.
 */
class UiHider(private val appBlocker: AppBlocker) : BaseBlocker() {

    companion object {
        private const val MIN_RUN_INTERVAL_MS = 80L
        private val SETTLE_RETRY_DELAYS_MS = longArrayOf(200L, 500L, 1_000L, 2_000L)
    }

    private lateinit var service: BaseBlockingService
    private lateinit var overlay: UiHiderOverlayManager
    private var store: ScriptStore? = null

    private var blockerScope: CoroutineScope? = null
    private var settingsJob: Job? = null
    private var settleRetryJob: Job? = null
    private var scheduleJob: Job? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenMap: Map<String, Any?> = emptyMap()

    @Volatile private var scriptsByPackage: Map<String, List<CompiledScript>> = emptyMap()

    @Volatile private var lastPackage = ""
    private var lastRunAt = 0L

    // Last overlay set handed to the manager; lets us skip re-posting an identical frame.
    @Volatile private var lastCommands: List<DrawCommand> = emptyList()

    private class CompiledScript(
        val id: String,
        val name: String,
        val program: List<Stmt>,
        val groups: List<AppGroup>,
        val isForFocus: Boolean
    )

    /** What decides which scripts run, apart from the time, places, and unlocks. */
    private data class Rules(val scripts: List<UiHiderScript>, val groups: List<AppGroup>, val focusScriptIds: Set<String>)

    private data class EventContext(
        val type: String,
        val packageName: String,
        val text: String?,
        val className: String?
    )

    fun setupBlocker(service: BaseBlockingService) {
        this.service = service
        overlay = UiHiderOverlayManager(service, ::onOverlayTapped)
        if (store == null) store = ScriptStore(java.io.File(service.filesDir, "uihider_store.json"))
        val metrics = service.resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenMap = mapOf("width" to screenWidth.toDouble(), "height" to screenHeight.toDouble())

        blockerScope?.cancel()
        blockerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        settingsJob = blockerScope?.launch(Dispatchers.IO) {
            service.dataStoreManager.settings
                .map { settings ->
                    Rules(
                        settings.uiHiderConfig.allScripts(),
                        settings.blockedAppGroups.filter { it.isActive && it.uiHiderScriptIds.isNotEmpty() },
                        settings.runningFocusGroup()?.uiHiderScriptIds.orEmpty()
                    )
                }
                .distinctUntilChanged()
                .collectLatest(::recompile)
        }
    }

    fun onDestroy() {
        settingsJob?.cancel()
        settleRetryJob?.cancel()
        scheduleJob?.cancel()
        blockerScope?.cancel()
        blockerScope = null
        clearOverlays()
        store?.close()
        store = null
    }

    private fun recompile(rules: Rules) {
        val newMap = HashMap<String, MutableList<CompiledScript>>()
        for (script in rules.scripts) {
            val groups = rules.groups.filter { script.id in it.uiHiderScriptIds }
            val isForFocus = script.id in rules.focusScriptIds
            if (groups.isEmpty() && !isForFocus) continue
            if (script.packageName.isBlank() || script.source.isBlank()) continue
            try {
                val program = Parser.parse(script.source)
                newMap.getOrPut(script.packageName) { ArrayList() }.add(
                    CompiledScript(script.id, script.label.ifBlank { script.packageName }, program, groups, isForFocus)
                )
            } catch (e: ScriptError) {
                Log.w("UiHider", "Compile error in '${script.label}': ${e.message}")
            }
        }
        scriptsByPackage = newMap
        if (newMap[lastPackage].isNullOrEmpty()) {
            settleRetryJob?.cancel()
            clearOverlays()
        }
        scheduleCurrentWindowRetries()
        recheckWhenSchedulesChange()
    }

    fun doUiHiderCheck(event: AccessibilityEvent?) {
        if (event == null || (scriptsByPackage.isEmpty() && lastCommands.isEmpty())) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == service.packageName) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) clearUnderOwnScreen()
            return
        }

        val scripts = scriptsByPackage[pkg]
        if (scripts.isNullOrEmpty()) {
            onOtherAppEvent(event, pkg)
            return
        }
        val packageChanged = lastPackage != pkg
        lastPackage = pkg

        val now = SystemClock.uptimeMillis()
        val isWindowChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!isWindowChange && now - lastRunAt < MIN_RUN_INTERVAL_MS) return
        lastRunAt = now

        val eventContext = EventContext(
            type = eventTypeName(event.eventType),
            packageName = pkg,
            text = event.text.joinToString(" ").takeIf { it.isNotEmpty() },
            className = event.className?.toString()
        )
        runScripts(pkg, scripts, eventContext)
        if (packageChanged || isWindowChange) {
            scheduleSettleRetries(pkg, eventContext)
        }
    }

    /**
     * The status bar, keyboard, and other background apps send events while an app with scripts stays
     * in front. That app keeps its overlays, or gets them back once a panel over it closes.
     */
    private fun onOtherAppEvent(event: AccessibilityEvent, pkg: String) {
        val isWindowChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (lastPackage == pkg && !isWindowChange) return

        val front = frontPackage()
        if (front != null && !scriptsByPackage[front].isNullOrEmpty()) {
            if (lastPackage != front || isWindowChange) {
                lastPackage = front
                scheduleSettleRetries(front, EventContext("content", front, text = null, className = null))
            }
            return
        }
        settleRetryJob?.cancel()
        clearOverlays()
        lastPackage = pkg
    }

    private fun frontPackage(): String? {
        val root = service.rootInActiveWindow ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    @Synchronized
    private fun runScripts(pkg: String, scripts: List<CompiledScript>, event: EventContext) {
        val root = service.rootInActiveWindow ?: return
        try {
            val front = root.packageName?.toString()
            if (front != pkg) {
                // The app was left after its last event, so nothing else would remove its overlays.
                if (scriptsByPackage[front].isNullOrEmpty()) clearOverlays()
                return
            }

            val commands = ArrayList<DrawCommand>()
            val globals = buildGlobals(event)
            for (compiled in scripts.filter(::isRunning)) {
                val budget = Budget()
                val runtime = UiHiderRuntime(service, root, budget, globals, compiled.id, store!!)
                try {
                    Interpreter(runtime, budget).run(compiled.program)
                    for (cmd in runtime.drawCommands) {
                        commands.add(cmd.copy(key = "${compiled.id}::${cmd.key}", scriptId = compiled.id))
                    }
                } catch (e: ScriptError) {
                    Log.w("UiHider", "Runtime error in script '${compiled.id}': ${e.message}")
                } finally {
                    if (runtime.output.isNotEmpty()) {
                        Log.i("UiHider", "[${compiled.id}] ${runtime.output.toString().trimEnd()}")
                    }
                    runtime.finish()
                }
            }
            if (commands != lastCommands) {
                overlay.apply(commands)
                lastCommands = commands
            }
        } catch (t: Throwable) {
            Log.e("UiHider", "Error running scripts for $pkg", t)
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun scheduleCurrentWindowRetries() {
        val pkg = try {
            val root = service.rootInActiveWindow ?: return
            try {
                root.packageName?.toString()
            } finally {
                @Suppress("DEPRECATION") root.recycle()
            }
        } catch (t: Throwable) {
            Log.e("UiHider", "Error reading the active window", t)
            return
        } ?: return

        if (!scriptsByPackage[pkg].isNullOrEmpty()) {
            scheduleSettleRetries(
                pkg,
                EventContext("content", pkg, text = null, className = null)
            )
        }
    }

    private fun scheduleSettleRetries(pkg: String, event: EventContext) {
        settleRetryJob?.cancel()
        settleRetryJob = blockerScope?.launch {
            for (delayMs in SETTLE_RETRY_DELAYS_MS) {
                delay(delayMs)
                val scripts = scriptsByPackage[pkg] ?: return@launch
                runScripts(pkg, scripts, event)
            }
        }
    }

    /** Checks the open app again, after a group was unlocked, locked again, or its place rule changed. */
    fun recheck() {
        blockerScope?.launch { scheduleCurrentWindowRetries() }
    }

    private fun isRunning(script: CompiledScript): Boolean =
        script.isForFocus || script.groups.any { appBlocker.isBlockingElements(it) }

    /** A schedule can start or end while the app stays open and sends no events. */
    private fun recheckWhenSchedulesChange() {
        scheduleJob?.cancel()
        scheduleJob = blockerScope?.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val next = scriptsByPackage.values.flatten().flatMap { it.groups }.distinctBy { it.id }
                    .mapNotNull { it.config?.schedule?.nextChangeAfter(now) }
                    .minOrNull() ?: break
                delay((next - now).coerceAtLeast(0L) + 500L)
                recheck()
            }
        }
    }

    private fun onOverlayTapped(scriptId: String) {
        try {
            val (packageName, scripts) = scriptsByPackage.entries
                .find { (_, scripts) -> scripts.any { it.id == scriptId } } ?: return
            val script = scripts.first { it.id == scriptId }
            // Unlocking a group would not stop a script that the focus session runs.
            if (script.isForFocus) return
            val group = script.groups.firstOrNull { appBlocker.isBlockingElements(it) } ?: return
            appBlocker.showElementWarning(packageName, script.name, group)
        } catch (e: Exception) {
            Log.e("UiHider", "Failed to show the warning", e)
            CrashLogger(service).logNonFatalError(e)
        }
    }

    /** Overlays sit above every app, so they would also cover our own warning screen. */
    private fun clearUnderOwnScreen() {
        val root = service.rootInActiveWindow ?: return
        try {
            if (root.packageName?.toString() != service.packageName) return
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
        settleRetryJob?.cancel()
        clearOverlays()
        lastPackage = service.packageName
    }

    /** Remove all overlays and invalidate the dedupe cache so the next run re-applies cleanly. */
    private fun clearOverlays() {
        overlay.clearAll()
        lastCommands = emptyList()
    }

    private fun buildGlobals(event: EventContext): Map<String, Any?> = mapOf(
        "app" to event.packageName,
        "screen" to screenMap,
        "event" to mapOf(
            "type" to event.type,
            "package" to event.packageName,
            "text" to event.text,
            "class" to event.className
        )
    )

    private fun eventTypeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "window_state"
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "content"
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scrolled"
        AccessibilityEvent.TYPE_VIEW_CLICKED -> "clicked"
        AccessibilityEvent.TYPE_VIEW_SELECTED -> "selected"
        else -> "other"
    }
}
