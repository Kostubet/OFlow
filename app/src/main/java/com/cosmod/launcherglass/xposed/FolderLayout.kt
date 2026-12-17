package com.cosmod.launcherglass.xposed

import android.graphics.Rect
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import android.widget.TextView
import java.util.WeakHashMap

internal object FolderGeometry {
    const val CORNER = .112f

    fun indicatorTop(top: Int, height: Int, dotHeight: Int): Float {
        val available = (height - dotHeight).coerceAtLeast(0)
        return top + (height * .945f - dotHeight * .5f).coerceIn(0f, available.toFloat())
    }
}

// The launcher animates the pager and every icon in its own coordinate system.
internal class FolderLayout : ViewTreeObserver.OnPreDrawListener {
    private class Position(view: View) {
        val x = view.translationX
        val y = view.translationY

        fun restore(view: View) {
            view.translationX = x
            view.translationY = y
        }
    }

    private class Title(view: TextView) {
        val gravity = view.gravity
        val alignment = view.textAlignment
        val face = view.typeface
        val size = view.textSize
    }

    private val positions = WeakHashMap<View, Position>()
    private val titles = WeakHashMap<TextView, Title>()
    private var indicator = WeakReference<View>(null)
    private var observer = WeakReference<ViewTreeObserver>(null)
    private val panel = Rect()

    override fun onPreDraw(): Boolean {
        val dots = indicator.get() ?: return true
        val x = panel.exactCenterX() - dots.width * .5f - dots.left
        val y = FolderGeometry.indicatorTop(panel.top, panel.height(), dots.height) - dots.top
        if (dots.translationX != x) dots.translationX = x
        if (dots.translationY != y) dots.translationY = y
        return true
    }

    private fun detachIndicator() {
        observer.get()?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer.clear()
        indicator.clear()
    }

    fun fit(folder: View, root: View, bounds: Rect) {
        val host = folder.parent as? View ?: return
        if (host.width <= 0 || host.height < host.width) return
        val width = bounds.width()
        val left = bounds.left
        val top = bounds.top
        val dots = NativeIconAccess.field(folder, "mIndicator") as? View
        if (dots != null && dots.parent === root && dots.isAttachedToWindow) {
            panel.set(bounds)
            if (indicator.get() !== dots || observer.get() !== dots.viewTreeObserver) {
                detachIndicator()
                positions.getOrPut(dots) { Position(dots) }
                indicator = WeakReference(dots)
                observer = WeakReference(dots.viewTreeObserver)
                dots.viewTreeObserver.addOnPreDrawListener(this)
            }
        } else detachIndicator()

        val header = NativeIconAccess.field(folder, "mFolderHeader") as? View ?: return
        val name = NativeIconAccess.field(folder, "mFolderName") as? TextView ?: return
        if (header.parent !== folder || name.parent !== header || name.isFocused) return
        val original = titles.getOrPut(name) { Title(name) }
        name.textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        name.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        if (name.typeface?.isBold != true) name.setTypeface(original.face, Typeface.BOLD)
        name.setTextSize(TypedValue.COMPLEX_UNIT_PX, width * .103f)
        val rtl = name.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val inset = width * .075f
        val start = if (rtl) bounds.right - inset - name.right + name.totalPaddingRight
            else left + inset - name.left - name.totalPaddingLeft
        positions.getOrPut(header) { Position(header) }
        header.translationX = root.left + start - header.left
        header.translationY = root.top + top - width * .135f - name.top - name.height * .5f - header.top
    }

    fun restore() {
        for ((view, position) in positions) position.restore(view)
        positions.clear()
        detachIndicator()
        for ((view, title) in titles) {
            view.gravity = title.gravity
            view.textAlignment = title.alignment
            view.typeface = title.face
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, title.size)
        }
        titles.clear()
    }
}
