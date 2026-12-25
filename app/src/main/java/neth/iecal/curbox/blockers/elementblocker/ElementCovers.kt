package neth.iecal.curbox.blockers.elementblocker

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import neth.iecal.curbox.services.BaseBlockingService

/** A tap on the cover counts as a tap on part [elementId]. Null for a cover that only hides. */
data class ElementCover(
    val key: String,
    val bounds: Rect,
    val isGreyedOut: Boolean,
    val elementId: String? = null
)

/** Patches over blocked parts. They take every tap, so what is under them cannot be used. */
class ElementCovers(private val service: BaseBlockingService, private val onTap: (elementId: String) -> Unit) {

    companion object {
        private const val MAX_COVERS = 40

        /** Places a window at exact screen positions, also behind the system bars and the notch. */
        fun windowParams(bounds: Rect): WindowManager.LayoutParams = WindowManager.LayoutParams(
            bounds.width(), bounds.height(), bounds.left, bounds.top,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            }
        }
    }

    private class Shown(val view: View, var cover: ElementCover)

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val shown = HashMap<String, Shown>()

    /** Makes [covers] the only ones on screen. Safe to call from any thread. */
    fun show(covers: List<ElementCover>) {
        handler.post {
            val wanted = covers.take(MAX_COVERS).associateBy { it.key }
            (shown.keys - wanted.keys).forEach { key -> shown.remove(key)?.let { remove(it.view) } }
            wanted.values.forEach(::place)
        }
    }

    private fun place(cover: ElementCover) {
        try {
            val existing = shown[cover.key]
            if (existing == null) {
                val view = View(service).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setBackgroundColor(colorOf(cover))
                    setOnClickListener { shown[cover.key]?.cover?.elementId?.let(onTap) }
                }
                windowManager.addView(view, windowParams(cover.bounds))
                shown[cover.key] = Shown(view, cover)
                return
            }
            if (existing.cover.bounds != cover.bounds) {
                windowManager.updateViewLayout(existing.view, windowParams(cover.bounds))
            }
            existing.view.setBackgroundColor(colorOf(cover))
            existing.cover = cover
        } catch (e: Exception) {
            Log.e("ElementBlocker", "Failed to place a cover", e)
        }
    }

    private fun remove(view: View) {
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            Log.e("ElementBlocker", "Failed to remove a cover", e)
        }
    }

    private fun colorOf(cover: ElementCover): Int {
        val isDark = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val solid = if (isDark) Color.BLACK else Color.WHITE
        return if (cover.isGreyedOut) Color.argb(170, Color.red(solid), Color.green(solid), Color.blue(solid)) else solid
    }
}
