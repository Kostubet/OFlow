package com.cosmod.launcherglass.xposed

import android.content.ClipData
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import kotlin.math.roundToInt

internal object FlexibleGridDrag {
    fun install(host: FlexibleGrid.Host, frame: Class<*>, ownsFrame: (Any) -> Boolean) {
        runCatching { installCopySize(host, frame, ownsFrame) }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "tile_drag_copy") { "Native tile drag copy: $error" }
        }
        installAnchor(host, frame, ownsFrame)
    }

    private fun installCopySize(host: FlexibleGrid.Host, frame: Class<*>, ownsFrame: (Any) -> Boolean) {
        val viewHolder = host.type("androidx.recyclerview.widget.RecyclerView\$ViewHolder")
        val itemView = viewHolder.getField("itemView")
        val copy = host.edit("view.animation.drag.CopyViewProxy")
        val copyConstructor = copy.getDeclaredConstructor(viewHolder, viewHolder)
        val helper = host.edit("view.animation.drag.helper.RecyclerViewDragHelper")
        helper.declaredMethods.filter { it.returnType == copy }.forEach(host::avoidInlining)
        host.hook(copyConstructor, before = true) { hook ->
            val source = itemView.get(hook.args[1]) as View
            val overlay = itemView.get(hook.args[0]) as View
            if (!frame.isInstance(source) || !frame.isInstance(overlay) || !ownsFrame(source) ||
                source.width <= 0 || source.height <= 0) return@hook
            val params = overlay.layoutParams ?: return@hook
            // The stock adapter measures this copy in doubled columns instead of the source's actual span.
            params.width = source.width
            params.height = source.height
        }
    }

    private fun installAnchor(host: FlexibleGrid.Host, frame: Class<*>, ownsFrame: (Any) -> Boolean) {
        val holder = host.edit("view.viewholder.BaseEditableViewHolder")
        val longClick = host.edit("view.viewholder.BaseEditableViewHolder\$onViewCreated\$2")
        val onLongClick = longClick.gridMethod("onLongClick", View::class.java)
        val owner = longClick.getDeclaredField("this\$0").apply { isAccessible = true }
        val touchX = holder.getDeclaredField("touchX").apply { isAccessible = true }
        val touchY = holder.getDeclaredField("touchY").apply { isAccessible = true }
        val drag = host.edit("view.animation.drag.util.DragUtil")
        val int = Int::class.javaPrimitiveType!!
        val start = drag.gridMethod("startDrag", View::class.java, ClipData::class.java, Any::class.java, int, int)
        val scopeKey = "cpi.flexibleGrid.lastDragAnchor"
        val holderInLongClick = ThreadLocal<Any>()
        val location = IntArray(2)

        host.avoidInlining(onLongClick)
        host.hook(onLongClick, before = true) { hook ->
            hook.setObjectExtra(scopeKey, holderInLongClick.get())
            holderInLongClick.set(owner.get(hook.thisObject))
        }
        host.cleanup(onLongClick) { hook ->
            val previous = hook.getObjectExtra(scopeKey)
            if (previous == null) holderInLongClick.remove() else holderInLongClick.set(previous)
        }
        host.hook(start, before = true) { hook ->
            val source = hook.args[0] as View
            val pressed = holderInLongClick.get() ?: return@hook
            if (!frame.isInstance(source) || !ownsFrame(source) || source.width <= 0 || source.height <= 0) return@hook
            // The input listener stores screen coordinates, while the stock builder subtracts a window location.
            source.getLocationOnScreen(location)
            val originX = location[0] + (source.scaleX - 1f) * source.pivotX
            val originY = location[1] + (source.scaleY - 1f) * source.pivotY
            val x = touchX.getFloat(pressed) - originX
            val y = touchY.getFloat(pressed) - originY
            if (!x.isFinite() || !y.isFinite()) return@hook
            hook.args[3] = x.roundToInt().coerceIn(0, source.width - 1)
            hook.args[4] = y.roundToInt().coerceIn(0, source.height - 1)
        }
    }
}
