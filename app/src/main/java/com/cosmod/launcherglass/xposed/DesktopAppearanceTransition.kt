package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import androidx.core.animation.doOnEnd
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.util.LiveBlurEngine
import kotlin.math.roundToInt

/** Hold one frame of the visible items while the launcher installs their next material. */
internal object DesktopAppearanceTransition {
    private val main = Handler(Looper.getMainLooper())
    private val curve = PathInterpolator(.25f, .10f, .22f, 1f)
    private val visualKeys = setOf(
        DesktopAppearance.MODE, DesktopAppearance.THEME, DesktopAppearance.COLOR_SOURCE, DesktopAppearance.FROSTED_BACKDROP,
        DesktopAppearance.LARGE_ICONS,
    )
    private var active: Frame? = null
    private var copyPending = false

    fun beforeChange(host: Activity, change: Bundle, panelVisible: () -> Boolean, apply: () -> Unit) {
        val root = host.window.peekDecorView() as? ViewGroup
        if (root == null || !panelVisible() || !root.isShown || !root.isAttachedToWindow || !root.isHardwareAccelerated ||
            root.width <= 0 || root.height <= 0 || !ValueAnimator.areAnimatorsEnabled() ||
            copyPending || LiveBlurEngine.isWorkspaceScrolling || change.keySet().none { it in visualKeys } ||
            change.size() == 1 && change.containsKey(DesktopAppearance.THEME) &&
            PrefsHelper.isSameAppearanceTheme(change.getInt(DesktopAppearance.THEME),
                com.cosmod.launcherglass.util.IconPalette.isSystemDark(host))) {
            apply()
            return
        }
        val viewport = Rect(0, 0, root.width, root.height)
        active?.let { frame ->
            if (frame.canReuse(root, viewport)) {
                frame.holdFor(change)
                apply()
                return
            }
            frame.remove()
        }
        val clip = itemBounds(root, viewport)
        val area = Rect().also { crop ->
            RectF().also { clip.computeBounds(it, true) }.roundOut(crop)
        }
        if (area.isEmpty) {
            apply()
            return
        }
        val scale = minOf(1f, 800f / viewport.width(), 1560f / viewport.height())
        val bitmap = runCatching {
            Bitmap.createBitmap((area.width() * scale).roundToInt().coerceAtLeast(1),
                (area.height() * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            apply()
            return
        }
        var waiting = true
        val timeout = Runnable {
            waiting = false
            copyPending = false
            apply()
        }
        @Suppress("DEPRECATION")
        try {
            copyPending = true
            PixelCopy.request(host.window, Rect(area), bitmap, { result ->
                if (!waiting) {
                    bitmap.recycle()
                } else {
                    copyPending = false
                    main.removeCallbacks(timeout)
                    waiting = false
                    if (result == PixelCopy.SUCCESS && panelVisible() && !LiveBlurEngine.isAppLaunchInProgress &&
                        !LiveBlurEngine.isWorkspaceScrolling && root.isShown && root.isAttachedToWindow &&
                        root.width == viewport.width() && root.height == viewport.height()) {
                        val frame = Frame(root, bitmap, area, viewport, clip, panelVisible)
                        active = frame
                        frame.show()
                        frame.holdFor(change)
                    } else bitmap.recycle()
                    apply()
                }
            }, main)
            main.postDelayed(timeout, 65L)
        } catch (_: IllegalArgumentException) {
            copyPending = false
            bitmap.recycle()
            apply()
        }
    }

    fun clear(host: Activity) {
        active?.takeIf { it.belongsTo(host.window.peekDecorView()) }?.remove()
    }

    private fun itemBounds(root: ViewGroup, area: Rect): Path {
        val tracked = IconGlassHook.registeredViews().mapNotNull { it.get() }.toHashSet()
        tracked.addAll(PhotoWidgetMaterial.appearanceHosts())
        val result = Path()
        val visible = Rect()
        fun collect(view: View) {
            if (view.visibility != View.VISIBLE || view.alpha <= .01f) return
            val name = view.javaClass.name
            if (view in tracked || view is AppWidgetHostView ||
                name.startsWith("com.android.launcher3.") &&
                (name.endsWith("BubbleTextView") || name.endsWith("FolderIcon"))) {
                if (!view.getGlobalVisibleRect(visible) || !visible.intersect(area)) return
                result.addRect(visible.left.toFloat(), visible.top.toFloat(),
                    visible.right.toFloat(), visible.bottom.toFloat(), Path.Direction.CW)
            } else if (view is ViewGroup && view.getGlobalVisibleRect(visible) && visible.intersect(area)) {
                for (index in 0 until view.childCount) collect(view.getChildAt(index))
            }
        }
        collect(root)
        return result
    }

    fun finishWhenRedrawn(stored: Bundle): (() -> Unit)? {
        val frame = active?.takeIf { it.matches(stored) } ?: return null
        return frame.finishWhenRedrawn()
    }

    private class Frame(
        private val root: ViewGroup, private val bitmap: Bitmap, private val area: Rect,
        private val viewport: Rect, clip: Path, private val panelVisible: () -> Boolean,
    ) : View(root.context), View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val localClip = Path(clip).apply { offset(-area.left.toFloat(), -area.top.toFloat()) }
        private val destination = Rect(0, 0, area.width(), area.height())
        private val observer = root.viewTreeObserver
        private val deadline = Runnable { fade() }
        private var animation: ValueAnimator? = null
        private var expected = Bundle()
        private var awaitingRedraw = false

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun show() {
            root.overlay.add(this)
            layout(area.left, area.top, area.right, area.bottom)
            root.addOnAttachStateChangeListener(this)
            observer.addOnPreDrawListener(this)
        }

        override fun onPreDraw(): Boolean {
            if (!panelVisible() || LiveBlurEngine.isAppLaunchInProgress || LiveBlurEngine.isWorkspaceScrolling ||
                root.width != viewport.width() ||
                root.height != viewport.height() || !root.isShown) remove()
            return true
        }

        fun belongsTo(view: View?) = root === view
        fun canReuse(view: ViewGroup, size: Rect) = root === view && viewport == size

        fun holdFor(change: Bundle) {
            // Preserve the currently visible blend and avoid copying a frame that still contains this overlay.
            stopFade()
            expected = change
            awaitingRedraw = true
            main.removeCallbacks(deadline)
            main.postDelayed(deadline, 360L)
        }

        fun finishWhenRedrawn(): (() -> Unit)? {
            if (!awaitingRedraw) return null
            awaitingRedraw = false
            val change = expected
            return { if (expected === change) fade() }
        }

        fun matches(stored: Bundle) = expected.keySet().all { key ->
            expected.getInt(key) == stored.getInt(key, DesktopAppearance.defaults.getValue(key))
        }

        fun fade() {
            if (active !== this || animation != null) return
            main.removeCallbacks(deadline)
            animation = ValueAnimator.ofFloat(alpha, 0f).apply {
                duration = 285L
                interpolator = curve
                addUpdateListener { alpha = it.animatedValue as Float }
                doOnEnd { remove() }
                start()
            }
        }

        fun remove() {
            if (active === this) active = null
            main.removeCallbacks(deadline)
            stopFade()
            if (observer.isAlive) observer.removeOnPreDrawListener(this)
            root.removeOnAttachStateChangeListener(this)
            root.overlay.remove(this)
        }

        private fun stopFade() {
            animation?.removeAllListeners()
            animation?.cancel()
            animation = null
        }

        // The alpha animation can composite this display list without redrawing its bitmap.
        override fun hasOverlappingRendering() = false

        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipPath(localClip)
            canvas.drawBitmap(bitmap, null, destination, paint)
            canvas.restoreToCount(save)
        }

        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = remove()
    }
}
