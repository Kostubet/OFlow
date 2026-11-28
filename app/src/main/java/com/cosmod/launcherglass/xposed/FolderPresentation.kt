package com.cosmod.launcherglass.xposed

import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import java.lang.ref.WeakReference

/** Maps the native pager, title and indicator onto a single animated frame. */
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
    val frame = RectF()
    val clipPath = Path()
    val pagerClip = RectF()
    var radius = 0f
        private set
    private var pagerScale = 1f
    private var pagerVisibleWidth = 0f
    private var pagerX = 0f
    private var pagerY = 0f
    private var headerX = 0f
    private var headerY = 0f
    private var indicatorY = 0f

    fun prepare(root: View): Boolean {
        val content = pager.view.get() ?: return false
        val titleBar = header.view.get() ?: return false
        val name = title.get() ?: return false
        val window = root.rootView
        val page = NativeIconAccess.call(content, "getCurrentCellLayout") as? ViewGroup ?: return false
        val cells = NativeIconAccess.call(page, "getShortcutsAndWidgets") as? View ?: return false
        val cellWidth = (NativeIconAccess.call(page, "getCellWidth") as? Number)?.toFloat() ?: return false
        val cellHeight = (NativeIconAccess.call(page, "getCellHeight") as? Number)?.toFloat() ?: return false
        if (cells.width == 0 || cellWidth <= 0f || cellHeight <= 0f || titleBar.height == 0 || window.height == 0) return false
        val headerParent = titleBar.parent as? View ?: return false
        if (!offsetIn(root, window, rootOffset) || !offsetIn(headerParent, window, headerOffset) ||
            !offsetIn(cells, content, pageOffset, ignoreHorizontalScroll = true)
        ) return false

        val insets = root.rootWindowInsets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val screenHeight = window.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)
        val aspectRatio = 1.14f
        val width = minOf(window.width * .76f, root.width.toFloat(), root.height / aspectRatio,
            (screenHeight - titleBar.height) / aspectRatio).toInt()
        if (width <= 0) return false
        val height = (width * aspectRatio).toInt()
        val left = (window.width / 2 - rootOffset[0] - width / 2).coerceIn(0, root.width - width)
        val centerY = (insets?.top ?: 0) + screenHeight / 2 - rootOffset[1]
        val top = (centerY - height / 2).coerceIn(0, root.height - height)
        bounds.set(left, top, left + width, top + height)
        radius = width * .125f

        val columns = ((NativeIconAccess.field(content, "mGridCountX") as? Number)?.toInt() ?: 3).coerceAtLeast(3)
        val rows = ((NativeIconAccess.field(content, "mGridCountY") as? Number)?.toInt() ?: 3).coerceAtLeast(3)
        val gridWidth = columns * cellWidth
        pagerScale = minOf(width * .90f / gridWidth, height * .87f / (rows * cellHeight), 1f)
        pagerVisibleWidth = minOf(width.toFloat(), gridWidth * pagerScale + width * .12f)
        // Page offsets repeat across the horizontal strip. Use the strip's
        // stable inset so a swipe never moves the panel or its visible aperture.
        val cellInsetX = (content.width - cells.width) / 2f
        pagerX = bounds.exactCenterX() - (cellInsetX + gridWidth / 2f) * pagerScale
        pagerY = top + height * .075f - pageOffset[1] * pagerScale

        val padding = width * .075f
        val rtl = titleBar.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val nameInset = if (rtl) name.right - name.totalPaddingRight else name.left + name.totalPaddingLeft
        val titleStart = if (rtl) bounds.right - padding else left + padding
        headerX = rootOffset[0] + titleStart - headerOffset[0] - titleBar.left - nameInset
        headerY = rootOffset[1] + top - height * .04f - headerOffset[1] - titleBar.bottom

        indicator?.view?.get()?.let { dots ->
            val parent = dots.parent as? View
            if (parent != null && offsetIn(parent, window, indicatorOffset)) {
                indicatorY = rootOffset[1] + bounds.bottom - height * .05f -
                    indicatorOffset[1] - dots.top - dots.height / 2f
            }
        }

        if (name.textAlignment != View.TEXT_ALIGNMENT_VIEW_START) name.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        val gravity = Gravity.START or Gravity.CENTER_VERTICAL
        if (name.gravity != gravity) name.gravity = gravity
        if (name.typeface?.isBold != true) name.typeface = Typeface.create(titleTypeface, Typeface.BOLD)
        return true
    }

    fun setProgress(progress: Float, origin: RectF) {
        frame.set(bounds)
        if (!origin.isEmpty && progress < 1f) {
            frame.set(
                origin.left + (bounds.left - origin.left) * progress,
                origin.top + (bounds.top - origin.top) * progress,
                origin.right + (bounds.right - origin.right) * progress,
                origin.bottom + (bounds.bottom - origin.bottom) * progress,
            )
        }
        val scaleX = frame.width() / bounds.width()
        val scaleY = frame.height() / bounds.height()
        val corner = radius * minOf(scaleX, scaleY)
        clipPath.rewind()
        clipPath.addRoundRect(frame, corner, corner, Path.Direction.CW)
        // Tall native pages scale down to fit. Keep neighboring page previews
        // out of the exposed margins while retaining the native page swipe.
        val halfPage = pagerVisibleWidth * scaleX / 2f
        pagerClip.set(frame.centerX() - halfPage, frame.top, frame.centerX() + halfPage, frame.bottom)
        val content = pager.view.get()
        if (content != null) {
            val scale = pagerScale * minOf(scaleX, scaleY)
            val x = frame.left + (pagerX - bounds.left) * scaleX
            val y = frame.top + (pagerY - bounds.top) * scaleY
            pager.apply(x - content.left - content.pivotX * (1f - scale),
                y - content.top - content.pivotY * (1f - scale), scale, contentOpacity(progress))
        }
        val caption = smoothStep((progress - .33f) / .60f)
        header.apply(headerX, headerY + (frame.top - bounds.top) * .22f, alpha = caption)
        indicator?.apply(y = indicatorY + (frame.bottom - bounds.bottom), alpha = caption)
    }

    fun restore() {
        bounds.setEmpty()
        frame.setEmpty()
        clipPath.rewind()
        pagerClip.setEmpty()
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
        private val alpha = view.alpha

        fun apply(x: Float = 0f, y: Float = 0f, scale: Float = 1f, alpha: Float = 1f) {
            val target = view.get() ?: return
            target.translationX = this.x + x
            target.translationY = this.y + y
            target.scaleX = scaleX * scale
            target.scaleY = scaleY * scale
            target.alpha = this.alpha * alpha
        }

        fun restore() = apply()
    }

    companion object {
        fun contentOpacity(progress: Float) = smoothStep(progress / .44f)

        fun smoothStep(value: Float): Float {
            val t = value.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        fun create(folder: View, root: View): FolderPresentation? {
            val pager = NativeIconAccess.field(folder, "mContent") as? ViewGroup ?: return null
            if (pager.parent !== root) return null
            val header = NativeIconAccess.field(folder, "mFolderHeader") as? View ?: return null
            val title = NativeIconAccess.field(folder, "mFolderName") as? TextView ?: return null
            if (title.parent !== header) return null
            val indicator = NativeIconAccess.field(folder, "mIndicator") as? View
            return FolderPresentation(Position(pager), Position(header), indicator?.let(::Position), title)
        }

        private fun offsetIn(view: View, ancestor: View, out: IntArray, ignoreHorizontalScroll: Boolean = false): Boolean {
            var child = view
            var x = 0
            var y = 0
            while (child !== ancestor) {
                val parent = child.parent as? View ?: return false
                x += child.left - if (ignoreHorizontalScroll) 0 else parent.scrollX
                y += child.top - parent.scrollY
                child = parent
            }
            out[0] = x
            out[1] = y
            return true
        }
    }
}
