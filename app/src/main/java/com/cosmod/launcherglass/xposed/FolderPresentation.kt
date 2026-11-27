package com.cosmod.launcherglass.xposed

import android.animation.Animator
import de.robv.android.xposed.XposedHelpers
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.ref.WeakReference

/** Positions the native pager and title around the same frame as the glass. */
internal class FolderPresentation(
    private val pager: Position,
    private val header: Position,
    private val indicator: Position?,
    title: TextView,
) {
    private val title = WeakReference(title)
    private val titleGravity = title.gravity
    private val titleAlignment = title.textAlignment
    private val titleTypeface = title.typeface
    private val pageOffset = IntArray(2)
    private val rootOffset = IntArray(2)
    private val headerOffset = IntArray(2)
    private val indicatorOffset = IntArray(2)
    val bounds = Rect()
    val clipPath = Path()
    var radius = 0f
        private set
    private var pagerScale = 1f
    private var pagerX = 0f
    private var pagerY = 0f
    private var headerX = 0f
    private var headerY = 0f
    private var indicatorY = 0f

    fun prepare(root: View): Boolean {
        val content = pager.view.get() ?: return false
        val titleBar = header.view.get() ?: return false
        val window = root.rootView
        val page = NativeIconAccess.call(content, "getCurrentCellLayout") as? ViewGroup ?: return false
        val cells = NativeIconAccess.call(page, "getShortcutsAndWidgets") as? View ?: return false
        if (cells.width == 0 || cells.height == 0 || titleBar.height == 0 || window.height == 0) return false

        val insets = root.rootWindowInsets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        if (!offsetIn(root, window, rootOffset) || !offsetIn(cells, content, pageOffset, ignoreScroll = true)) return false
        val screenHeight = window.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)
        val size = (root.width * .86f).toInt().coerceAtMost(root.height)
            .coerceAtMost(screenHeight - titleBar.height)
        if (size <= 0) return false

        val left = (root.width - size) / 2
        val centerY = (insets?.top ?: 0) + screenHeight / 2 - rootOffset[1]
        val top = (centerY - size / 2).coerceIn(0, root.height - size)
        bounds.set(left, top, left + size, top + size)
        radius = minOf(size * .14f, root.resources.displayMetrics.density * 36)
        clipPath.rewind()
        clipPath.addRoundRect(RectF(bounds), radius, radius, Path.Direction.CW)

        val padding = size * .07f
        // Page width repeats horizontally. Ignore the current page's strip
        // offset, which changes while swiping even though the cell grid does not.
        val cellInsetX = (content.width - cells.width) / 2f
        pagerScale = minOf(
            (size - padding * 2) / cells.width,
            (size - padding * 2.5f) / cells.height,
            1f,
        )
        pagerX = bounds.exactCenterX() - content.left - (cellInsetX + cells.width / 2f) * pagerScale
        pagerY = top + padding - content.top - pageOffset[1] * pagerScale

        val name = title.get() ?: return false
        val headerParent = titleBar.parent as? View ?: return false
        if (!offsetIn(headerParent, window, headerOffset)) return false
        val rtl = titleBar.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val nameInset =
            if (rtl) name.right - name.totalPaddingRight else name.left + name.totalPaddingLeft
        val titleStart = if (rtl) bounds.right - padding else left + padding
        headerX = rootOffset[0] + titleStart - headerOffset[0] - titleBar.left - nameInset
        headerY = rootOffset[1] + top - padding * .35f - headerOffset[1] - titleBar.bottom

        indicator?.view?.get()?.let { dots ->
            val parent = dots.parent as? View
            if (parent != null && offsetIn(parent, window, indicatorOffset)) {
                indicatorY = rootOffset[1] + bounds.bottom - padding * .48f -
                    indicatorOffset[1] - dots.top - dots.height / 2f
            }
        }

        if (name.textAlignment != View.TEXT_ALIGNMENT_VIEW_START) name.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        val gravity = Gravity.START or Gravity.CENTER_VERTICAL
        if (name.gravity != gravity) name.gravity = gravity
        if (name.typeface?.isBold != true) name.typeface = Typeface.create(titleTypeface, Typeface.BOLD)
        return true
    }

    fun setProgress(progress: Float) {
        pager.apply(progress, pagerX, pagerY, pagerScale)
        header.apply(progress, headerX, headerY)
        indicator?.apply(progress, y = indicatorY)
    }

    fun restore() {
        pager.restore()
        header.restore()
        indicator?.restore()
        title.get()?.let { name ->
            name.textAlignment = titleAlignment
            name.gravity = titleGravity
            name.typeface = titleTypeface
        }
    }

    class Position(view: View) {
        val view = WeakReference(view)
        private val x = view.translationX
        private val y = view.translationY
        private val scaleX = view.scaleX
        private val scaleY = view.scaleY
        private val pivotX = view.pivotX
        private val pivotY = view.pivotY

        fun apply(progress: Float, x: Float = 0f, y: Float = 0f, scale: Float = 1f) {
            val target = view.get() ?: return
            val factor = 1f + (scale - 1f) * progress
            target.translationX = this.x + (x - pivotX * (1f - scale)) * progress
            target.translationY = this.y + (y - pivotY * (1f - scale)) * progress
            target.scaleX = scaleX * factor
            target.scaleY = scaleY * factor
        }

        fun restore() = apply(0f)
    }

    companion object {
        fun create(folder: View, root: View): FolderPresentation? {
            val pager = NativeIconAccess.field(folder, "mContent") as? ViewGroup ?: return null
            if (pager.parent !== root) return null
            val header = NativeIconAccess.field(folder, "mFolderHeader") as? View ?: return null
            val title = NativeIconAccess.field(folder, "mFolderName") as? TextView ?: return null
            if (title.parent !== header) return null
            val indicator = NativeIconAccess.field(folder, "mIndicator") as? View
            return FolderPresentation(Position(pager), Position(header), indicator?.let(::Position), title)
        }

        private fun offsetIn(view: View, ancestor: View, out: IntArray, ignoreScroll: Boolean = false): Boolean {
            var child = view
            var x = 0
            var y = 0
            while (child !== ancestor) {
                val parent = child.parent as? View ?: return false
                x += child.left - if (ignoreScroll) 0 else parent.scrollX
                y += child.top - parent.scrollY
                child = parent
            }
            out[0] = x
            out[1] = y
            return true
        }

        fun tune(animator: Animator, opening: Boolean) {
            val springs = NativeIconAccess.field(animator, "rtSpringAnimatorList") as? List<*> ?: return
            val response = if (opening) .42f else .39f
            for (spring in springs.filterNotNull()) {
                val tag = NativeIconAccess.call(spring, "getUniqueTag") as? String ?: continue
                if (tag.startsWith("child-transXAnim-") || tag.startsWith("child-transYAnim-") ||
                    tag.startsWith("child-scaleAnim-")
                ) XposedHelpers.callMethod(spring, "setBounceAndResponse", 0f, response)
            }
            GlassLogger.limited("FolderPresentation", "motion:$opening") { "Using native folder springs, response=$response" }
        }
    }
}
