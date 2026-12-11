package com.cosmod.launcherglass.xposed

import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.IdentityHashMap
import kotlin.math.abs

internal object FlexibleGridNeighbors {
    data class Shift(val columns: Int = 0, val rows: Int = 0, val pages: Int = 0)
    private data class OffsetPixels(val x: Int = 0, val y: Int = 0)

    fun install(
        host: FlexibleGrid.Host,
        frame: Class<*>,
        lowerPreview: (View) -> Map<Any, Map<String, Shift>>,
        resizeTarget: (Any) -> Size?,
    ) {
        val int = Int::class.javaPrimitiveType!!
        val helper = host.edit("view.animation.deform.DragResizeHelper")
        val start = helper.gridMethod("onActionDown", MotionEvent::class.java, ViewGroup::class.java,
            host.type("kotlin.jvm.functions.Function0"))

        val recycler = host.type("androidx.recyclerview.widget.RecyclerView")
        val holder = host.type("androidx.recyclerview.widget.RecyclerView\$ViewHolder")
        val itemView = holder.getField("itemView")
        val find = recycler.gridMethod("findViewHolderForItemId", Long::class.javaPrimitiveType!!)
        val uniqueId = host.type("com.oplusos.systemui.common.viewholder.GridViewHolderKt")
            .gridMethod("toUniqueLong", String::class.java)
        val info = helper.getDeclaredField("cellHostView").apply { isAccessible = true }
        val sizes = helper.getDeclaredField("validSizeMap").apply { isAccessible = true }
        val creator = frame.getDeclaredField("tileViewCreator").apply { isAccessible = true }
        val cell = creator.type.gridMethod("getCellInfo")
        val width = cell.returnType.gridMethod("getCellWidth")
        val height = cell.returnType.gridMethod("getCellHeight")
        val horizontalGap = cell.returnType.gridMethod("getHorizontalSpace")
        val verticalGap = cell.returnType.gridMethod("getVerticalSpace")
        val personal = frame.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        val active = IdentityHashMap<Any, Gesture>()
        val byFrame = IdentityHashMap<View, Any>()

        fun clear(key: Any) {
            val gesture = active.remove(key) ?: return
            byFrame.remove(gesture.grabbed)
            gesture.reset()
        }

        host.hook(start) { hook ->
            val key = hook.thisObject
            val grabbed = info.get(key) as View
            val shapes = if (personal.getBoolean(grabbed)) host.personalResizePreview(grabbed) else lowerPreview(grabbed)
            if (hook.result != true || shapes.isEmpty()) return@hook
            val container = grabbed.parent as? ViewGroup ?: return@hook
            if (!recycler.isInstance(container)) return@hook
            val cellInfo = cell.invoke(creator.get(grabbed)) ?: return@hook
            val stepX = (width.invoke(cellInfo) as Int) + (horizontalGap.invoke(cellInfo) as Int)
            val stepY = (height.invoke(cellInfo) as Int) + (verticalGap.invoke(cellInfo) as Int)
            val direction = if (grabbed.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
            val dimensions = sizes.get(key) as Map<*, *>
            val allSizes = dimensions.values.filterIsInstance<Size>()
            val offsets = shapes.mapNotNull { (shape, shifts) ->
                val target = dimensions[shape] as? Size ?: return@mapNotNull null
                target to shifts.mapNotNull shift@{ (spec, shift) ->
                    val viewHolder = find.invoke(container, uniqueId.invoke(null, spec)) ?: return@shift null
                    val view = itemView.get(viewHolder) as View
                    if (view === grabbed) return@shift null
                    view to OffsetPixels(direction * (stepX * shift.columns + container.width * shift.pages),
                        stepY * shift.rows)
                }.toMap()
            }.toMap()
            if (offsets.isEmpty()) return@hook
            clear(key)
            active[key] = Gesture(grabbed, allSizes, offsets)
            byFrame[grabbed] = key
        }
        host.hook(helper.gridMethod("access\$onSizeChange", helper, int, int)) { hook ->
            val key = hook.args[0] ?: return@hook
            active[key]?.update(hook.args[1] as Int, hook.args[2] as Int, resizeTarget(key))
        }
        host.hook(helper.gridMethod("onTouchEvent", MotionEvent::class.java), before = true) { hook ->
            val event = hook.args[0] as MotionEvent
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                active[hook.thisObject]?.finish(event.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
        host.hook(helper.gridMethod("access\$onEnd", helper), before = true) { hook -> clear(hook.args[0]) }
        for (name in listOf("onRecycled", "onDetachedFromWindow")) {
            host.hook(frame.gridMethod(name), before = true) { hook -> byFrame[hook.thisObject]?.let(::clear) }
        }
    }

    private class Gesture(val grabbed: View, val sizes: List<Size>, val offsets: Map<Size, Map<View, OffsetPixels>>) {
        private val neighbors = offsets.values.flatMap { it.keys }.distinct().associateWith(::Offset)
        private var shown: Size? = null
        private var finishing = false
        private var tree: ViewTreeObserver? = null
        private val afterLayout = ViewTreeObserver.OnPreDrawListener {
            for (offset in neighbors.values) offset.clearAfterLayout()
            true
        }

        fun update(width: Int, height: Int, target: Size?) {
            if (finishing) return
            val closest = target ?: sizes.minByOrNull { abs(it.width - width) + abs(it.height - height) } ?: return
            if (closest == shown) return
            shown = closest
            val delta = offsets[closest].orEmpty()
            for ((view, offset) in neighbors) offset.moveTo(delta[view] ?: OffsetPixels())
        }

        fun finish(canceled: Boolean) {
            if (finishing) return
            finishing = true
            if (canceled) {
                for (offset in neighbors.values) offset.moveTo(OffsetPixels())
            } else {
                // Keep the preview visible until the committed layout positions reach the views.
                tree = grabbed.viewTreeObserver.also { it.addOnPreDrawListener(afterLayout) }
            }
        }

        fun reset() {
            tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(afterLayout)
            tree = null
            neighbors.values.forEach(Offset::reset)
        }
    }

    private class Offset(private val view: View) {
        private val startX = view.translationX
        private val startY = view.translationY
        private val startLeft = view.left
        private val startTop = view.top
        private val x = spring(DynamicAnimation.TRANSLATION_X)
        private val y = spring(DynamicAnimation.TRANSLATION_Y)
        private var moving = false

        fun moveTo(shift: OffsetPixels) {
            if (!moving && shift.x == 0 && shift.y == 0) return
            moving = true
            x.animateToFinalPosition(startX + shift.x)
            y.animateToFinalPosition(startY + shift.y)
        }

        fun clearAfterLayout() {
            if (view.left != startLeft || view.top != startTop || !view.isAttachedToWindow) reset()
        }

        fun reset() {
            if (!moving) return
            moving = false
            x.cancel()
            y.cancel()
            view.translationX = startX
            view.translationY = startY
        }

        private fun spring(property: DynamicAnimation.ViewProperty) = SpringAnimation(view, property).apply {
            spring = SpringForce().setDampingRatio(.92f).setStiffness(450f)
        }
    }
}
