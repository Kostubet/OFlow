package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import android.view.animation.Transformation

/** Reconcile two native layouts during an appearance change without altering a View's properties. */
internal object LauncherSizeTransition {
    private val curve = PathInterpolator(.30f, 0f, .28f, 1f)
    private var pending: Frame? = null

    fun capture(views: List<View>, bounds: (View) -> Rect?): Frame? {
        if (!ValueAnimator.areAnimatorsEnabled()) return null
        pending?.let { return it }
        val visible = Rect()
        val items = views.mapNotNull { view ->
            val motion = view.animation
            if (motion != null && motion !is SizeAnimation && !motion.hasEnded()) return@mapNotNull null
            if (!view.isAttachedToWindow || !view.isShown || view.alpha == 0f ||
                !view.getGlobalVisibleRect(visible)) return@mapNotNull null
            val native = bounds(view)?.takeUnless(Rect::isEmpty) ?: return@mapNotNull null
            val displayed = RectF(native)
            (motion as? SizeAnimation)?.mapDisplayed(displayed)
            view to displayed
        }
        val root = items.firstOrNull()?.first?.rootView ?: return null
        return Frame(root, items.filter { it.first.rootView === root }, bounds)
    }

    fun start(frame: Frame) {
        if (pending === frame) return
        val observer = frame.root.viewTreeObserver
        if (!observer.isAlive) return
        pending = frame
        val listener = object : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            private fun remove() {
                val activeObserver = if (observer.isAlive) observer else frame.root.viewTreeObserver
                if (activeObserver.isAlive) activeObserver.removeOnPreDrawListener(this)
                frame.root.removeOnAttachStateChangeListener(this)
                if (pending === frame) pending = null
            }

            override fun onPreDraw(): Boolean {
                remove()
                val start = AnimationUtils.currentAnimationTimeMillis()
                frame.items.forEach { (view, displayed) ->
                    val current = view.animation
                    if (current != null && current !is SizeAnimation && !current.hasEnded()) return@forEach
                    if (!view.isAttachedToWindow || view.rootView !== frame.root) return@forEach
                    val target = frame.bounds(view)?.takeUnless(Rect::isEmpty) ?: return@forEach
                    if (current is SizeAnimation) view.clearAnimation()
                    if (!displayed.equals(RectF(target))) {
                        val motion = SizeAnimation(displayed, target)
                        view.startAnimation(motion)
                        motion.startTime = start
                    }
                }
                return true
            }

            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = remove()
        }
        frame.root.addOnAttachStateChangeListener(listener)
        observer.addOnPreDrawListener(listener)
        frame.root.postInvalidateOnAnimation()
    }

    internal class Frame(val root: View, val items: List<Pair<View, RectF>>, val bounds: (View) -> Rect?)

    private class SizeAnimation(from: RectF, to: Rect) : Animation() {
        private val widthRatio = from.width() / to.width()
        private val heightRatio = from.height() / to.height()
        private val offsetX = from.left - to.left * widthRatio
        private val offsetY = from.top - to.top * heightRatio
        private var remaining = 1f

        init {
            duration = 460L
            interpolator = curve
        }

        private fun scaleX() = 1f + (widthRatio - 1f) * remaining
        private fun scaleY() = 1f + (heightRatio - 1f) * remaining

        override fun applyTransformation(interpolatedTime: Float, transformation: Transformation) {
            remaining = 1f - interpolatedTime
            transformation.matrix.setScale(scaleX(), scaleY())
            transformation.matrix.postTranslate(offsetX * remaining, offsetY * remaining)
        }

        fun mapDisplayed(rect: RectF) {
            val x = scaleX()
            val y = scaleY()
            rect.set(rect.left * x, rect.top * y, rect.right * x, rect.bottom * y)
            rect.offset(offsetX * remaining, offsetY * remaining)
        }
    }
}
