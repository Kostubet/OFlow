package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Launcher-style 2x2 Quick Settings folders independent of ColorOS's ordered QSTile list. */
internal class FlexibleGridFolders(
    private val host: FlexibleGrid.Host,
    context: Context,
    private val grid: Class<*>,
    model: Class<*>,
    private val spec: (Any?) -> String?,
    private val currentUser: () -> Int,
    private val refresh: () -> Unit,
) {
    private val storage = context.createDeviceProtectedStorageContext().getSharedPreferences(
        "cpi_qs_folders_${host.mode.variant}_${host.mode.reset.toUInt()}", Context.MODE_PRIVATE,
    )
    private val tile = host.type("com.android.systemui.plugins.qs.QSTile")
    private val qsTile = model.gridMethod("getQsTile")
    private val modelData = grid.gridMethod("getData")
    private val tileView = host.edit("view.tile.OplusQSResizeableTileView")
    private val editMode = tileView.gridMethod("isEditMode")
    private val tileBackground = tileView.gridMethod("getBg")
    private val tileSpec = tile.getMethod("getTileSpec")
    private val state = tile.getMethod("getState")
    private val label = tile.getMethod("getTileLabel")
    private val refreshClickable = tileView.getMethod("refreshClickable", state.returnType)
    private val iconValue = state.returnType.getField("icon")
    private val stateValue = state.returnType.getField("state")
    private val iconDrawable = iconValue.type.getMethod("getDrawable", Context::class.java)
    private val expandable = tileView.gridMethod("getClickExpandView")
    private val clickTile = tile.getMethod("click", expandable.returnType)

    private val bindings = WeakHashMap<View, Binding>()
    private var activePopup: WeakReference<PopupWindow>? = null
    private var userId: Int? = null
    private var membership = emptyMap<String, List<String>>()
    private var available = emptyMap<String, WeakReference<Any>>()

    private class Binding(val spec: String, val tile: WeakReference<Any>) {
        var decoration: FolderDecoration? = null
    }

    init {
        val float = Float::class.javaPrimitiveType!!
        val flag = Boolean::class.javaPrimitiveType!!
        val drag = host.edit("view.animation.drag.helper.RecyclerViewDragHelper")
        val dragLocation = drag.gridMethod("onDragLocation", float, float, Any::class.java)
        val move = drag.gridMethod("moveIfDragWaitingEnough", flag)
        val drop = drag.gridMethod("onDrop", float, float, Any::class.java)
        val output = drag.getDeclaredField("outputDragData").apply { isAccessible = true }
        val dragRoot = drag.getDeclaredField("rootView").apply { isAccessible = true }
        val recycler = drag.getDeclaredField("recyclerView").apply { isAccessible = true }
        val itemInfo = output.type.gridMethod("getDragItemInfo")
        val from = output.type.gridMethod("getFromTarget")
        val getHolder = recycler.type.getMethod("getChildViewHolder", View::class.java)
        val holder = host.edit("view.viewholder.BaseEditableViewHolder")
        val getData = holder.getMethod("getData")
        val isPersonal = holder.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        val isEditing = holder.getMethod("isEditMode")
        val hovered = WeakHashMap<Any, PointF>()
        val mergedDrop = ThreadLocal<Any>()
        val rootLocation = IntArray(2)
        val childLocation = IntArray(2)

        fun candidate(helper: Any, x: Float, y: Float, startData: Any? = null): Pair<String, String>? {
            val transfer = output.get(helper) ?: return null
            if ((from.invoke(transfer) as? Enum<*>)?.name != "PERSONAL_LIST") return null
            val moving = spec(itemInfo.invoke(transfer))?.takeIf(::groupable) ?: return null
            if (startData != null && grid.isInstance(startData) && spec(startData) != moving) return null
            val root = dragRoot.get(helper) as View
            val list = recycler.get(helper) as? ViewGroup ?: return null
            root.getLocationInWindow(rootLocation)
            val pointerX = x + rootLocation[0]
            val pointerY = y + rootLocation[1]
            for (index in list.childCount - 1 downTo 0) {
                val child = list.getChildAt(index)
                if (!child.isShown || child.alpha < .6f || child.width == 0 || child.height == 0) continue
                child.getLocationInWindow(childLocation)
                val cellX = (pointerX - childLocation[0]) / child.width
                val cellY = (pointerY - childLocation[1]) / child.height
                if (cellX !in 0.25f..0.75f || cellY !in 0.25f..0.75f) continue
                val target = getHolder.invoke(list, child)
                if (!holder.isInstance(target) || !isPersonal.getBoolean(target) || isEditing.invoke(target) != true) continue
                val destination = spec(getData.invoke(target))?.takeIf(::groupable) ?: return null
                if (destination != moving) return moving to destination
            }
            return null
        }

        val init = tileView.gridMethod("init", tile)
        val setEdit = tileView.gridMethod("setEditMode", flag)
        val recycle = tileView.gridMethod("onRecycle")
        val callback = host.edit("view.tile.OplusQSResizeableTileView\$init\$tileClick\$1")
        val callbackView = callback.getDeclaredField("this\$0").apply { isAccessible = true }
        val callbackTile = callback.getDeclaredField("\$tile").apply { isAccessible = true }
        val onClick = callback.gridMethod("onClick", View::class.java)

        host.avoidInlining(move)
        host.avoidInlining(drop)
        host.hook(dragLocation, before = true) { hook ->
            hovered.getOrPut(hook.thisObject, ::PointF).set(hook.args[0] as Float, hook.args[1] as Float)
        }
        host.hook(move, before = true) { hook ->
            if (mergedDrop.get() === hook.thisObject) {
                hook.result = null
                return@hook
            }
            val point = hovered[hook.thisObject] ?: return@hook
            val hit = candidate(hook.thisObject, point.x, point.y) ?: return@hook
            load()
            val target = membership.entries.firstOrNull { hit.second in it.value }?.key ?: hit.second
            if (hit.first != target && hit.first !in membership[target].orEmpty()) hook.result = null
        }
        host.hook(drop, before = true) { hook ->
            hovered.remove(hook.thisObject)
            val hit = candidate(hook.thisObject, hook.args[0] as Float, hook.args[1] as Float, hook.args[2])
                ?: return@hook
            load()
            val next = group(membership, hit.first, hit.second)
            if (next != membership) {
                mergedDrop.set(hook.thisObject)
                save(next)
            }
        }
        host.cleanup(drop) { hook -> if (mergedDrop.get() === hook.thisObject) mergedDrop.remove() }
        host.hook(init) { hook ->
            val view = hook.thisObject as View
            val current = hook.args[0]
            val key = tileSpec.invoke(current) as? String ?: return@hook
            val existing = bindings[view]
            if (existing?.spec != key || existing.tile.get() !== current) {
                existing?.decoration?.remove()
                bindings[view] = Binding(key, WeakReference(current))
            }
            decorate(view, bindings.getValue(view))
        }
        host.hook(setEdit) { hook ->
            val view = hook.thisObject as View
            bindings[view]?.let { decorate(view, it) }
        }
        host.hook(recycle, before = true) { hook ->
            val view = hook.thisObject as View
            bindings.remove(view)?.decoration?.remove()
        }
        listOf("OneXOne", "OneXTwo", "TwoXOne", "TwoXTwo").mapNotNull { suffix ->
            runCatching { host.edit("view.tile.OplusQSResizeableTileView$suffix").getMethod("refreshClickable", state.returnType) }
                .getOrNull()
        }.filter { !java.lang.reflect.Modifier.isAbstract(it.modifiers) }.distinct().forEach { method ->
            host.hook(method) { hook ->
                val view = hook.thisObject as View
                val info = bindings[view] ?: return@hook
                val decoration = info.decoration ?: return@hook
                if (editMode.invoke(view) != true) {
                    if (view.hasOnClickListeners()) view.isClickable = true
                    decoration.refresh(members(info.spec))
                }
            }
        }
        host.hook(onClick, before = true) { hook ->
            val view = callbackView.get(hook.thisObject) as View
            if (editMode.invoke(view) == true || !view.isAttachedToWindow) return@hook
            load()
            val info = bindings[view] ?: return@hook
            if (info.tile.get() !== callbackTile.get(hook.thisObject)) return@hook
            val contents = members(info.spec)
            if (contents.size < 2) return@hook
            openExpandedFolder(view, info)
            hook.result = null
        }
    }

    private fun load() {
        val id = currentUser()
        if (userId == id) return
        userId = id
        val json = runCatching { JSONObject(storage.getString(id.toString(), "{}") ?: "{}") }.getOrNull()
        membership = json?.let {
            buildMap {
                for (key in it.keys()) {
                    val members = it.optJSONArray(key) ?: continue
                    put(key, List(members.length()) { index -> members.optString(index) }.filter(::groupable))
                }
            }
        }.orEmpty()
        available = emptyMap()
    }

    private fun save(next: Map<String, List<String>>) {
        membership = next
        val json = JSONObject()
        next.forEach { (key, members) -> json.put(key, JSONArray(members)) }
        storage.edit().putString(currentUser().toString(), json.toString()).apply()
        bindings.forEach { (view, binding) -> decorate(view, binding) }
        refresh()
    }

    fun hiddenMembers(items: List<*>): Set<String> {
        load()
        available = buildMap {
            items.forEach { item ->
                val key = spec(item)?.takeIf(::groupable) ?: return@forEach
                val instance = qsTile.invoke(modelData.invoke(item)) ?: return@forEach
                put(key, WeakReference(instance))
            }
        }
        bindings.forEach { (view, binding) -> decorate(view, binding) }
        return membership.entries.flatMapTo(HashSet()) { (anchor, members) ->
            if (available[anchor]?.get() == null) emptyList() else members
        }
    }

    fun folderAnchors(items: List<*>): Set<String> {
        load()
        val present = items.mapNotNull { spec(it)?.takeIf(::groupable) }.toHashSet()
        return membership.entries.mapNotNullTo(HashSet()) { (anchor, members) ->
            if (anchor in present && members.any { it in present }) anchor else null
        }
    }

    private fun members(key: String): List<Any> {
        val children = membership[key] ?: return emptyList()
        return (listOf(key) + children).mapNotNull { available[it]?.get() }
    }

    private fun decorate(view: View, info: Binding) {
        val group = if (editMode.invoke(view) == true) emptyList() else members(info.spec)
        if (group.size < 2) {
            val removed = info.decoration ?: return
            info.decoration = null
            removed.remove()
            info.tile.get()?.let { refreshClickable.invoke(view, state.invoke(it)) }
            return
        }
        val container = view as? ViewGroup ?: return
        val existing = info.decoration
        if (existing == null) {
            val bg = runCatching { tileBackground.invoke(view) as? View }.getOrNull()
            info.decoration = FolderDecoration(container, bg, info)
            if (view.hasOnClickListeners()) view.isClickable = true
        } else {
            existing.refresh(group)
        }
    }

    private fun triggerMember(hostView: View, member: Any, onUpdated: () -> Unit) {
        runCatching {
            hostView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            clickTile.invoke(member, expandable.invoke(hostView))
            hostView.postDelayed(onUpdated, 140L)
            hostView.postDelayed(onUpdated, 420L)
        }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "folder_tile_click") { "$error" }
        }
    }

    private fun tileIconAndState(context: Context, member: Any): Triple<Drawable?, Int, String> {
        val currentState = runCatching { state.invoke(member) }.getOrNull()
        val activation = currentState?.let { runCatching { stateValue.getInt(it) }.getOrDefault(1) } ?: 1
        val drawable = currentState?.let {
            runCatching { iconValue.get(it)?.let { icon -> iconDrawable.invoke(icon, context) as? Drawable } }.getOrNull()
        }?.constantState?.newDrawable(context.resources)?.mutate()
            ?: currentState?.let {
                runCatching { iconValue.get(it)?.let { icon -> iconDrawable.invoke(icon, context) as? Drawable } }.getOrNull()
            }
        val title = runCatching { label.invoke(member)?.toString() }.getOrNull()
            ?: runCatching { tileSpec.invoke(member) as? String }.getOrNull()
            ?: ""
        return Triple(drawable, activation, title)
    }

    private fun openExpandedFolder(anchorView: View, info: Binding) {
        activePopup?.get()?.dismiss()
        val owner = userId
        val contents = members(info.spec)
        if (contents.size < 2 || !anchorView.isAttachedToWindow) return
        val context = anchorView.context
        val density = context.resources.displayMetrics.density
        val russian = context.resources.configuration.locales[0].language == "ru"

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * density).roundToInt()
            setPadding(pad, pad, pad, (14 * density).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28f * density
                setColor(0xEB1E2025.toInt())
                setStroke((1f * density).roundToInt().coerceAtLeast(1), 0x33FFFFFF)
            }
            elevation = 16f * density
        }

        val gridContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        lateinit var popup: PopupWindow
        fun rebuildGrid() {
            gridContainer.removeAllViews()
            val liveMembers = members(info.spec)
            val cols = 3
            val cellWidth = (84 * density).roundToInt()
            val circleSize = (54 * density).roundToInt()
            val iconSize = (24 * density).roundToInt()
            val rowGap = (14 * density).roundToInt()
            for (rowStart in liveMembers.indices step cols) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    if (rowStart > 0) setPadding(0, rowGap, 0, 0)
                }
                for (col in 0 until cols) {
                    val member = liveMembers.getOrNull(rowStart + col)
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(cellWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }
                    if (member != null) {
                        val (drawable, activation, title) = tileIconAndState(context, member)
                        val circle = FrameLayout(context).apply {
                            layoutParams = LinearLayout.LayoutParams(circleSize, circleSize)
                            background = circleDrawable(activation)
                            val icon = ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                drawable?.let {
                                    it.setColorFilter(iconTint(activation), PorterDuff.Mode.SRC_IN)
                                    setImageDrawable(it)
                                }
                            }
                            addView(icon)
                            setOnClickListener {
                                if (currentUser() != owner || !anchorView.isAttachedToWindow) return@setOnClickListener
                                triggerMember(anchorView, member) {
                                    if (popup.isShowing) rebuildGrid()
                                    bindings[anchorView]?.decoration?.refresh(members(info.spec))
                                }
                            }
                        }
                        val caption = TextView(context).apply {
                            text = title
                            setTextColor(0xE6FFFFFF.toInt())
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            val top = (6 * density).roundToInt()
                            val side = (4 * density).roundToInt()
                            setPadding(side, top, side, 0)
                        }
                        cell.addView(circle)
                        cell.addView(caption)
                    }
                    row.addView(cell)
                }
                gridContainer.addView(row)
            }
        }
        rebuildGrid()

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(gridContainer)
        }
        val maxGridHeight = (276 * density).roundToInt()
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (contents.size > 9) height = maxGridHeight
        })

        val ungroup = TextView(context).apply {
            text = if (russian) "Разгруппировать" else "Ungroup"
            setTextColor(0xEBFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            val hPad = (18 * density).roundToInt()
            val vPad = (9 * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(0x28FFFFFF)
            }
            setOnClickListener {
                popup.dismiss()
                if (currentUser() != owner || !anchorView.isAttachedToWindow || bindings[anchorView] !== info) return@setOnClickListener
                save(membership - info.spec)
            }
        }
        root.addView(ungroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (14 * density).roundToInt()
        })

        popup = PopupWindow(root, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            isClippingEnabled = true
            elevation = 16f * density
        }
        activePopup = WeakReference(popup)
        runCatching {
            popup.showAtLocation(anchorView.rootView, Gravity.CENTER, 0, 0)
        }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "folder_popup") { "$error" }
        }
    }

    private fun circleDrawable(activation: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(
            when (activation) {
                2 -> 0xF5FFFFFF.toInt()
                0 -> 0x1AFFFFFF
                else -> 0x33FFFFFF
            },
        )
    }

    private fun iconTint(activation: Int): Int = when (activation) {
        2 -> 0xFF141414.toInt()
        0 -> 0x66FFFFFF
        else -> 0xF2FFFFFF.toInt()
    }

    private inner class FolderDecoration(
        private val container: ViewGroup,
        private val bgView: View?,
        private val info: Binding,
    ) {
        private val hiddenChildren = ArrayList<Pair<View, Int>>()
        private val gridView = FolderGridView(container.context, container, info)
        private val keepChain = buildSet {
            var cursor = bgView
            while (cursor != null && cursor !== container) {
                add(cursor)
                cursor = cursor.parent as? View
            }
        }
        private val layoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            layoutGrid(right - left, bottom - top)
        }

        init {
            hideStockContent(container)
            container.addView(gridView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            gridView.bringToFront()
            container.addOnLayoutChangeListener(layoutListener)
            refresh(members(info.spec))
            layoutGrid(container.width, container.height)
            container.post { layoutGrid(container.width, container.height) }
        }

        private fun hideStockContent(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child === gridView || child === bgView) continue
                if (child in keepChain) {
                    if (child is ViewGroup) hideStockContent(child)
                    continue
                }
                hiddenChildren.add(child to child.visibility)
                child.visibility = View.INVISIBLE
            }
        }

        private fun layoutGrid(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            gridView.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            gridView.layout(0, 0, width, height)
            gridView.bringToFront()
        }

        fun refresh(items: List<Any>) {
            for ((child, _) in hiddenChildren) {
                if (child.visibility != View.INVISIBLE) child.visibility = View.INVISIBLE
            }
            gridView.bind(items)
            layoutGrid(container.width, container.height)
        }

        fun remove() {
            container.removeOnLayoutChangeListener(layoutListener)
            container.removeView(gridView)
            for ((child, originalVisibility) in hiddenChildren) {
                child.visibility = originalVisibility
            }
            hiddenChildren.clear()
        }
    }

    private inner class FolderGridView(
        context: Context,
        private val hostTile: View,
        private val info: Binding,
    ) : ViewGroup(context) {
        private val slots = Array(4) { FrameLayout(context).also(::addView) }

        init {
            clipChildren = false
            clipToPadding = false
            setOnClickListener {
                if (members(info.spec).size > 4) openExpandedFolder(hostTile, info)
            }
            setOnLongClickListener {
                openExpandedFolder(hostTile, info)
                true
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == VISIBLE) bind(members(info.spec))
        }

        fun bind(items: List<Any>) {
            val layout = slotLayout(items.size)
            for (slotIndex in 0 until 4) {
                val slot = slots[slotIndex]
                slot.removeAllViews()
                slot.background = null
                slot.setOnClickListener(null)
                slot.setOnLongClickListener(null)
                slot.isClickable = false
                if (slotIndex < layout.directCount) {
                    val member = items[slotIndex]
                    val (drawable, activation, _) = tileIconAndState(context, member)
                    slot.background = circleDrawable(activation)
                    val icon = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        drawable?.let {
                            it.setColorFilter(iconTint(activation), PorterDuff.Mode.SRC_IN)
                            setImageDrawable(it)
                        }
                    }
                    slot.addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    slot.isClickable = true
                    slot.setOnClickListener {
                        triggerMember(hostTile, member) { bind(members(info.spec)) }
                    }
                    slot.setOnLongClickListener {
                        openExpandedFolder(hostTile, info)
                        true
                    }
                } else if (slotIndex == 3 && layout.hasOverflowCluster) {
                    slot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0x26FFFFFF)
                    }
                    val cluster = MiniClusterView(context, items.drop(3).take(layout.overflowPreviewCount))
                    slot.addView(cluster, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    slot.isClickable = true
                    slot.setOnClickListener { openExpandedFolder(hostTile, info) }
                    slot.setOnLongClickListener {
                        openExpandedFolder(hostTile, info)
                        true
                    }
                }
            }
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val side = minOf(w, h)
            val pad = (side * 0.115f).roundToInt()
            val gap = (side * 0.085f).roundToInt()
            val cellSize = ((side - pad * 2 - gap) / 2).coerceAtLeast(0)
            val spec = MeasureSpec.makeMeasureSpec(cellSize, MeasureSpec.EXACTLY)
            for (slot in slots) {
                slot.measure(spec, spec)
                val iconPad = (cellSize * 0.25f).roundToInt()
                if (slot.childCount == 1 && slot.getChildAt(0) is ImageView) {
                    slot.getChildAt(0).setPadding(iconPad, iconPad, iconPad, iconPad)
                }
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val side = minOf(w, h)
            val pad = (side * 0.115f).roundToInt()
            val gap = (side * 0.085f).roundToInt()
            val cellSize = ((side - pad * 2 - gap) / 2).coerceAtLeast(0)
            val gridSpan = cellSize * 2 + gap
            val startX = (w - gridSpan) / 2
            val startY = (h - gridSpan) / 2
            for (i in 0 until 4) {
                val col = i % 2
                val row = i / 2
                val left = startX + col * (cellSize + gap)
                val top = startY + row * (cellSize + gap)
                slots[i].layout(left, top, left + cellSize, top + cellSize)
            }
        }
    }

    private inner class MiniClusterView(context: Context, items: List<Any>) : ViewGroup(context) {
        private val badges = items.map { member ->
            val (drawable, activation, _) = tileIconAndState(context, member)
            FrameLayout(context).apply {
                background = circleDrawable(activation)
                val icon = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    drawable?.let {
                        it.setColorFilter(iconTint(activation), PorterDuff.Mode.SRC_IN)
                        setImageDrawable(it)
                    }
                }
                addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }.also(::addView)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = minOf(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            setMeasuredDimension(size, size)
            val pad = (size * 0.18f).roundToInt()
            val gap = (size * 0.08f).roundToInt()
            val badgeSize = ((size - pad * 2 - gap) / 2).coerceAtLeast(0)
            val spec = MeasureSpec.makeMeasureSpec(badgeSize, MeasureSpec.EXACTLY)
            val iconPad = (badgeSize * 0.22f).roundToInt()
            for (badge in badges) {
                badge.measure(spec, spec)
                if (badge.childCount == 1) badge.getChildAt(0).setPadding(iconPad, iconPad, iconPad, iconPad)
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val size = minOf(r - l, b - t)
            val pad = (size * 0.18f).roundToInt()
            val gap = (size * 0.08f).roundToInt()
            val badgeSize = ((size - pad * 2 - gap) / 2).coerceAtLeast(0)
            val total = badgeSize * 2 + gap
            val startX = (r - l - total) / 2
            val startY = (b - t - total) / 2
            for (i in badges.indices) {
                val col = i % 2
                val row = i / 2
                val left = startX + col * (badgeSize + gap)
                val top = startY + row * (badgeSize + gap)
                badges[i].layout(left, top, left + badgeSize, top + badgeSize)
            }
        }
    }

    data class FolderLayout(val directCount: Int, val hasOverflowCluster: Boolean, val overflowPreviewCount: Int)

    companion object {
        private fun groupable(spec: String) = spec.isNotBlank() && !spec.startsWith("innerFake_")

        fun slotLayout(memberCount: Int): FolderLayout = when {
            memberCount <= 0 -> FolderLayout(0, false, 0)
            memberCount <= 4 -> FolderLayout(memberCount, false, 0)
            else -> FolderLayout(3, true, minOf(4, memberCount - 3))
        }

        fun group(groups: Map<String, List<String>>, moving: String, destination: String): Map<String, List<String>> {
            if (!groupable(moving) || !groupable(destination) || moving == destination) return groups
            val target = groups.entries.firstOrNull { destination in it.value }?.key ?: destination
            if (moving == target || moving in groups[target].orEmpty()) return groups
            val merged = groups[target].orEmpty() + moving + groups[moving].orEmpty()
            return buildMap {
                for ((key, members) in groups) {
                    if (key == moving) continue
                    val remaining = members - moving
                    if (remaining.isNotEmpty()) put(key, remaining)
                }
                put(target, merged.distinct())
            }
        }
    }
}
