package com.cosmod.launcherglass.xposed

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import java.lang.ref.WeakReference

/** Only the glass is animated here. ColorOS owns icon motion and paging. */
internal class FolderPresentation private constructor(folder: View, panel: View, pager: View) {
    private val pages = WeakReference(pager)
    private var previousClip: Rect? = null
    private var clipped = false
    private val pageBounds = Rect()
    private val host = WeakReference(folder)
    private val background = WeakReference(panel)
    private val rootOffset = IntArray(2)
    private val panelOffset = IntArray(2)
    val bounds = Rect()
    val frame = RectF()
    val clipPath = Path()
    var radius = 0f
        private set
    var frameRadius = 0f
        private set
    var originRadius = 0f
    private val layout = FolderLayout()
    private val inverse = Matrix()
    private val viewport = RectF()

    fun prepare(root: View): Boolean {
        val folder = host.get() ?: return false
        val panel = background.get() ?: return false
        if (panel.width <= 0 || panel.height <= 0 ||
            !offsetIn(root, folder, rootOffset) || !offsetIn(panel, folder, panelOffset)
        ) return false
        val left = panelOffset[0] - rootOffset[0]
        val top = panelOffset[1] - rootOffset[1]
        bounds.set(left, top, left + panel.width, top + panel.height)
        if (pages.get() == null) return false
        runCatching { layout.fit(folder, root, bounds) }.onFailure { layout.restore() }
        radius = minOf(bounds.width(), bounds.height()) * FolderGeometry.CORNER
        if (clipped) clipPages()
        return true
    }

    // Clip the viewport, never the moving icons during the stock open/close transition.
    fun clipPages() {
        val pager = pages.get() ?: return
        if (bounds.isEmpty || pager.width <= 0 || pager.height <= 0) return
        if (!pager.matrix.invert(inverse)) return
        viewport.set(bounds)
        viewport.offset(-pager.left.toFloat(), -pager.top.toFloat())
        inverse.mapRect(viewport)
        viewport.round(pageBounds)
        if (!clipped) previousClip = pager.clipBounds
        previousClip?.let { if (!pageBounds.intersect(it)) return }
        pager.clipBounds = pageBounds
        clipped = true
    }

    fun unclip() {
        if (!clipped) return
        val pager = pages.get()
        if (pager != null && pager.clipBounds == pageBounds) pager.clipBounds = previousClip
        previousClip = null
        clipped = false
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
        val corner = (originRadius + (radius - originRadius) * progress)
            .coerceIn(0f, minOf(frame.width(), frame.height()) * .5f)
        frameRadius = corner
        clipPath.rewind()
        clipPath.addRoundRect(frame, corner, corner, Path.Direction.CW)
    }

    fun restore() {
        unclip()
        layout.restore()
        bounds.setEmpty()
        frame.setEmpty()
        clipPath.rewind()
    }

    companion object {
        const val BLUR_STEPS = 16

        fun panelRadius(radius: Int, progress: Float): Float =
            radius.coerceAtLeast(0) * progress.coerceIn(0f, 1f)

        fun blurStep(strength: Float, progress: Float): Int =
            (strength.coerceIn(0f, 1f) * progress.coerceIn(0f, 1f) * BLUR_STEPS + .5f).toInt()

        // Peak speed at one quarter of the trip, followed by a long, flat landing.
        fun ease(progress: Float): Float {
            val t = progress.coerceIn(0f, 1f)
            val remaining = 1f - t
            val squared = remaining * remaining
            return (1f - squared * squared * (1f + 4f * t)).coerceIn(0f, 1f)
        }

        fun duration(opening: Boolean, start: Float, stockDuration: Long): Long {
            val fraction = (if (opening) 1f - start else start).coerceIn(0f, 1f)
            val full = if (opening) 390L else 310L
            val duration = (full * kotlin.math.sqrt(fraction)).toLong().coerceAtLeast(1L)
            // RtSpringAnimatorSet reports zero because it finishes when the springs settle.
            return if (stockDuration > 0) minOf(duration, stockDuration) else duration
        }

        fun create(folder: View, root: View): FolderPresentation? {
            val panel = NativeIconAccess.field(folder, "mContentBackground") as? View ?: return null
            val pager = NativeIconAccess.field(folder, "mContent") as? View ?: return null
            if (panel === root || pager.parent !== root) return null
            return FolderPresentation(folder, panel, pager)
        }

        private fun offsetIn(view: View, ancestor: View, out: IntArray): Boolean {
            var child = view
            var x = 0
            var y = 0
            while (child !== ancestor) {
                val parent = child.parent as? View ?: return false
                x += child.left - parent.scrollX
                y += child.top - parent.scrollY
                child = parent
            }
            out[0] = x
            out[1] = y
            return true
        }
    }
}
