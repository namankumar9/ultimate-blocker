package neth.iecal.curbox.blockers.elementblocker

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.databinding.OverlayElementPickerPanelBinding
import neth.iecal.curbox.databinding.OverlayElementPickerPillBinding
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.AppThemes
import java.util.UUID

/**
 * Lets the user point at a part of any app and block it. It lives in the accessibility service,
 * since only that can read other apps' screens and draw over them.
 *
 * A small button floats over every app first, so the user can go to the right screen. Tapping it
 * freezes the screen: the next tap picks a part instead of using the app.
 */
class ElementPicker {

    companion object {
        const val ACTION_OPEN = "neth.iecal.curbox.elementpicker.OPEN"
        const val ACTION_CLOSE = "neth.iecal.curbox.elementpicker.CLOSE"
        private const val SYSTEM_UI = "com.android.systemui"
    }

    /** A part under the user's finger, with what blocking it would do. */
    private class Pick(
        val onlyThis: BlockedElement,
        val everyOne: BlockedElement,
        val onlyThisBounds: List<Rect>,
        val everyOneBounds: List<Rect>,
        val isTab: Boolean
    )

    private lateinit var service: BaseBlockingService
    private lateinit var windowManager: WindowManager
    private var scope: CoroutineScope? = null

    private var pill: View? = null
    private var surface: PickSurface? = null
    private var panel: OverlayElementPickerPanelBinding? = null

    /** From the biggest part under the finger to the smallest. */
    private var chain: List<AccessibilityNodeInfo> = emptyList()
    private var chainIndex = 0
    private var pick: Pick? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_OPEN -> guarded { showPill() }
                ACTION_CLOSE -> closeAll()
            }
        }
    }

    fun setup(service: BaseBlockingService) {
        this.service = service
        windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }

    fun setupReceivers() {
        ContextCompat.registerReceiver(
            service,
            receiver,
            IntentFilter().apply {
                addAction(ACTION_OPEN)
                addAction(ACTION_CLOSE)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun onDestroy() {
        try { service.unregisterReceiver(receiver) } catch (_: Exception) {}
        scope?.cancel()
        scope = null
        closeAll()
    }

    private fun showPill() {
        closeAll()
        val binding = OverlayElementPickerPillBinding.inflate(themedInflater())
        binding.btnPickHere.setOnClickListener { guarded { startPicking() } }
        binding.btnClosePicker.setOnClickListener { closeAll() }
        windowManager.addView(binding.root, wrapParams(Gravity.END or Gravity.CENTER_VERTICAL, isWide = false))
        pill = binding.root
    }

    private fun startPicking() {
        closeAll()
        val context = AppThemes.wrap(service)
        val surface = PickSurface(context) { x, y -> selectAt(x, y) }
        val params = ElementCovers.windowParams(Rect()).apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
        }
        windowManager.addView(surface, params)
        this.surface = surface

        val binding = OverlayElementPickerPanelBinding.inflate(LayoutInflater.from(context))
        binding.btnSmaller.setOnClickListener { resize(1) }
        binding.btnBigger.setOnClickListener { resize(-1) }
        binding.btnCancelPick.setOnClickListener { guarded { showPill() } }
        binding.btnBlock.setOnClickListener { block() }
        binding.switchAllLikeThis.setOnCheckedChangeListener { _, _ -> showBounds() }
        windowManager.addView(binding.root, wrapParams(Gravity.CENTER, isWide = true))
        panel = binding
    }

    private fun selectAt(x: Int, y: Int) = readScreen { screen ->
        val packageName = screen.root.packageName?.toString()
        if (packageName == null || packageName == SYSTEM_UI || packageName == service.packageName) {
            withContext(Dispatchers.Main) { toast(service.getString(R.string.element_picker_not_here)) }
            return@readScreen
        }
        // Blocking the whole screen would leave no way to use the app at all.
        val parts = ElementFinder.chainAt(screen.root, x, y).filter { part ->
            val bounds = ElementFinder.boundsOf(part)
            bounds.width().toLong() * bounds.height() * 10 < screen.bounds.width().toLong() * screen.bounds.height() * 9
        }
        val best = if (parts.isEmpty()) 0 else ElementFinder.bestMatch(parts, screen.bounds)
        val newPick = parts.getOrNull(best)?.let { describe(screen, it) }
        withContext(Dispatchers.Main) {
            chain = parts
            chainIndex = best
            showPick(newPick)
        }
    }

    /** Moves to the next part around ([step] -1) or inside (1) the picked one that looks different. */
    private fun resize(step: Int) {
        val next = nextIndex(step) ?: return
        val node = chain[next]
        readScreen { screen ->
            val newPick = if (node.refresh()) describe(screen, node) else null
            withContext(Dispatchers.Main) {
                chainIndex = next
                showPick(newPick)
            }
        }
    }

    private fun nextIndex(step: Int): Int? {
        val bounds = ElementFinder.boundsOf(chain.getOrNull(chainIndex) ?: return null)
        var index = chainIndex + step
        while (index in chain.indices) {
            if (ElementFinder.boundsOf(chain[index]) != bounds) return index
            index += step
        }
        return null
    }

    private fun describe(screen: ElementFinder.Screen, node: AccessibilityNodeInfo): Pick {
        val onlyThis = ElementFinder.describe(screen, node, everyOneLikeIt = false)
        val everyOne = ElementFinder.describe(screen, node, everyOneLikeIt = true)
        return Pick(
            onlyThis = onlyThis,
            everyOne = everyOne,
            onlyThisBounds = listOf(ElementFinder.boundsOf(node)),
            everyOneBounds = ElementFinder.find(screen, everyOne).map(ElementFinder::boundsOf),
            isTab = ElementFinder.tabRowOf(node) != null
        )
    }

    private fun showPick(newPick: Pick?) {
        val panel = panel ?: return
        pick = newPick
        panel.groupPicked.isVisible = newPick != null
        panel.btnBlock.isEnabled = newPick != null
        panel.switchAllLikeThis.isChecked = false
        if (newPick == null) {
            panel.textPicked.setText(R.string.element_picker_hint)
            surface?.show(emptyList())
            return
        }
        panel.textPicked.text = newPick.onlyThis.name.ifEmpty { service.getString(R.string.element_picker_unnamed) }
        panel.btnSmaller.isEnabled = nextIndex(1) != null
        panel.btnBigger.isEnabled = nextIndex(-1) != null
        val count = newPick.everyOneBounds.size
        panel.switchAllLikeThis.isVisible = count > 1
        panel.switchAllLikeThis.text =
            service.resources.getQuantityString(R.plurals.element_picker_all_like_this, count, count)
        panel.switchLeaveTab.isVisible = newPick.isTab
        panel.switchLeaveTab.isChecked = newPick.isTab
        showBounds()
        movePanelAwayFrom(newPick.onlyThisBounds.first())
    }

    private fun showBounds() {
        val pick = pick ?: return
        val all = panel?.switchAllLikeThis?.isChecked == true
        surface?.show(if (all) pick.everyOneBounds else pick.onlyThisBounds)
    }

    private fun movePanelAwayFrom(bounds: Rect) {
        val view = panel?.root ?: return
        val isLow = bounds.centerY() > (surface?.height ?: return) / 2
        guarded {
            windowManager.updateViewLayout(
                view, wrapParams(if (isLow) Gravity.TOP else Gravity.BOTTOM, isWide = true)
            )
        }
    }

    private fun block() {
        val pick = pick ?: return
        val panel = panel ?: return
        val all = panel.switchAllLikeThis.isChecked
        val element = (if (all) pick.everyOne else pick.onlyThis).copy(
            id = UUID.randomUUID().toString(),
            leavesTab = pick.isTab && panel.switchLeaveTab.isChecked && !all
        )
        guarded { showPill() }
        launchGuarded {
            service.dataStoreManager.addBlockedElement(element)
            withContext(Dispatchers.Main) { toast(service.getString(R.string.element_picker_blocked)) }
        }
    }

    private fun closeAll() {
        listOfNotNull(pill, panel?.root, surface).forEach { view ->
            try {
                windowManager.removeView(view)
            } catch (e: Exception) {
                Log.e("ElementPicker", "Failed to close a window", e)
            }
        }
        pill = null
        panel = null
        surface = null
        pick = null
        chain = emptyList()
    }

    private fun readScreen(read: suspend (ElementFinder.Screen) -> Unit) = launchGuarded {
        service.rootInActiveWindow?.let { read(ElementFinder.Screen(it)) }
    }

    private fun launchGuarded(work: suspend () -> Unit) {
        scope?.launch(Dispatchers.Default) {
            try {
                work()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                logError(t)
            }
        }
    }

    private inline fun guarded(work: () -> Unit) {
        try {
            work()
        } catch (t: Throwable) {
            logError(t)
        }
    }

    private fun logError(t: Throwable) {
        Log.e("ElementPicker", "Picker failed", t)
        CrashLogger(service).logNonFatalError(Exception(t))
    }

    private fun toast(message: String) = Toast.makeText(service, message, Toast.LENGTH_SHORT).show()

    private fun themedInflater() = LayoutInflater.from(AppThemes.wrap(service))

    private fun wrapParams(gravity: Int, isWide: Boolean) = WindowManager.LayoutParams(
        if (isWide) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).also { it.gravity = gravity }

    /** Dims the app, shows what is picked, and takes every tap. */
    @SuppressLint("ViewConstructor")
    private class PickSurface(context: Context, private val onPick: (Int, Int) -> Unit) : View(context) {

        private var picked: List<Rect> = emptyList()
        private val density = resources.displayMetrics.density
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3 * density
            color = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.WHITE)
        }

        fun show(bounds: List<Rect>) {
            picked = bounds
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val origin = IntArray(2).also(::getLocationOnScreen)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            canvas.save()
            picked.forEach { canvas.clipOutRect(it) }
            canvas.drawColor(Color.argb(110, 0, 0, 0))
            canvas.restore()
            picked.forEach { canvas.drawRect(it, outline) }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) onPick(event.rawX.toInt(), event.rawY.toInt())
            return true
        }
    }
}
