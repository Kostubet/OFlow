package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.xposed.FlexibleGrid.BRIGHTNESS
import com.cosmod.launcherglass.xposed.FlexibleGrid.COMBINED
import com.cosmod.launcherglass.xposed.FlexibleGrid.VOLUME
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object FlexibleGridSliders {
    private const val TABLE = "sep_edit_info_table"
    private const val BRIGHTNESS_VIEW_TYPE = 2101
    private const val VOLUME_VIEW_TYPE = 2102

    private class SliderContent(val control: View) : FrameLayout(control.context) {
        var glyph: View? = null

        init {
            clipChildren = false
            addView(control, LayoutParams(-1, -1, Gravity.FILL))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val horizontal = MeasureSpec.getSize(widthMeasureSpec) > MeasureSpec.getSize(heightMeasureSpec) * 1.1f
            val orientation = if (horizontal) 90f else 0f
            if (rotation != orientation) rotation = orientation
            glyph?.let { if (it.rotation != -orientation) it.rotation = -orientation }
            if (horizontal) super.onMeasure(heightMeasureSpec, widthMeasureSpec)
            else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private data class SeedSlider(val user: Int, val brightnessLocation: String, val volumeLocation: String,
        val extra: List<String?>)

    fun seedCopy(database: SQLiteDatabase) {
        database.beginTransaction()
        try {
            val split = database.rawQuery(
                "SELECT t.user_id, t.loc, t.size, t.expand_info, t.expand_info_two, t.expand_info_three, " +
                    "COALESCE(g.grid_col, 4), COALESCE(g.grid_row, 4) FROM $TABLE t " +
                    "LEFT JOIN sep_edit_grid_size_table g ON t.user_id = g.user_id WHERE t.tile_spec = ?",
                arrayOf(COMBINED),
            ).use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        val brightness = rows.getString(1)
                        val volume = volumeLocation(brightness, rows.getString(2), rows.getInt(6), rows.getInt(7))
                        add(SeedSlider(rows.getInt(0), brightness, volume, (3..5).map(rows::getString)))
                    }
                }
            }
            for (slider in split) {
                val oldTiles = database.rawQuery("SELECT tile_spec, loc, size FROM $TABLE WHERE user_id = ? AND tile_spec != ?",
                    arrayOf(slider.user.toString(), COMBINED)).use { rows ->
                    buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getString(1) to rows.getString(2)) }
                }
                for ((spec, location) in listOf(BRIGHTNESS to slider.brightnessLocation, VOLUME to slider.volumeLocation)) {
                    if (spec in oldTiles) continue
                    val placement = freeSliderLocation(location, oldTiles.values)
                    database.insertOrThrow(TABLE, null, ContentValues().apply {
                        put("user_id", slider.user)
                        put("tile_spec", spec)
                        put("loc", placement)
                        put("size", "1,2")
                        put("expand_info", slider.extra[0])
                        put("expand_info_two", slider.extra[1])
                        put("expand_info_three", slider.extra[2])
                    })
                }
                database.delete(TABLE, "user_id = ? AND tile_spec = ?", arrayOf(slider.user.toString(), COMBINED))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    internal fun freeSliderLocation(location: String, tiles: Collection<Pair<String, String>>): String {
        val (page, column, row) = location.split(',').map(String::toInt)
        if (column < 0 || row < 0) return location
        val overlaps = tiles.any { (tileLocation, tileSize) ->
            val (tilePage, tileColumn, tileRow) = tileLocation.split(',').map(String::toInt)
            val (width, height) = tileSize.split(',').map(String::toInt)
            tilePage == page && tileColumn >= 0 && tileRow >= 0 &&
                column in tileColumn until tileColumn + width && row < tileRow + height && tileRow < row + 2
        }
        return if (overlaps) "-1,-1,-1" else location
    }

    internal fun volumeLocation(location: String, footprint: String, columns: Int, rows: Int): String {
        require(footprint == "2,2") { "Unexpected brightness/volume span" }
        val cells = location.split(',').map(String::toInt)
        require(cells.size == 3)
        val (page, column, row) = cells
        if (column < 0 && row < 0) return location
        require(page == 0 && column in 0 until columns - 1 && row in 0 until rows - 1) {
            "Brightness/volume cell is outside the personal grid"
        }
        return "$page,${column + 1},$row"
    }

    fun install(host: FlexibleGrid.Host) {
        val flag = Boolean::class.javaPrimitiveType!!
        val int = Int::class.javaPrimitiveType!!
        val string = String::class.java
        val pair = host.type("kotlin.Pair")
        val first = pair.gridMethod("getFirst")
        val second = pair.gridMethod("getSecond")
        val newPair = pair.getConstructor(Any::class.java, Any::class.java)
        val defaults = host.edit("data.repo.SepDefaultTileSpecRepository").gridMethod("getDefaultTileSpecs")
        host.hook(defaults) { hook ->
            val original = hook.result
            val top = first.invoke(original) as List<*>
            val bottom = second.invoke(original) as List<*>
            if (COMBINED in top || COMBINED in bottom) hook.result = newPair.newInstance(split(top), split(bottom))
        }

        val fake = host.type("com.oplus.systemui.qs.tiles.OplusInnerFakeTile").getConstructor(string, flag)
        val spec = host.type("com.android.systemui.qs.pipeline.shared.TileSpec")
        val getSpec = spec.gridMethod("getSpec")
        val pipeline = host.type("com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractorImpl")
        host.hook(pipeline.gridMethod("createTileSync", spec), before = true) { hook ->
            val id = getSpec.invoke(hook.args[0])
            if (FlexibleGrid.slider(id)) hook.result = fake.newInstance(id, true)
        }

        val mapper = host.edit("viewmodel.TileDataViewModelMapper\$Companion")
        val mapping = host.edit("viewmodel.model.QSTileAndConfig")
        val config = mapping.gridMethod("getUiConfig")
        val configType = config.returnType
        val configSpec = configType.gridMethod("getTileSpec")
        val sliderData = host.edit("view.viewholder.BrightnessVolumeViewModel").getField("INSTANCE").get(null)
        host.hook(mapper.gridMethod("convertTileConfigToViewModel", mapping, List::class.java), before = true) { hook ->
            if (FlexibleGrid.slider(configSpec.invoke(config.invoke(hook.args[0])))) hook.result = sliderData
        }

        val grid = host.type("com.oplusos.systemui.common.viewholder.GridData")
        val id = grid.gridMethod("getUniqueId")
        val getData = grid.gridMethod("getData")
        val makeId = host.type("com.oplusos.systemui.common.viewholder.GridViewHolderKt").gridMethod("toUniqueLong", string)
        val brightnessId = makeId.invoke(null, BRIGHTNESS)
        val volumeId = makeId.invoke(null, VOLUME)
        fun role(data: Any?): String? {
            if (data == null || getData.invoke(data) !== sliderData) return null
            return when (id.invoke(data)) {
                brightnessId -> BRIGHTNESS
                volumeId -> VOLUME
                else -> null
            }
        }
        host.hook(mapper.gridMethod("getSpecFromGridData", grid), before = true) { hook ->
            role(hook.args[0])?.let { hook.result = it }
        }

        val static = host.edit("data.model.TileStaticConfig")
        val staticSpec = static.gridMethod("getTileSpec")
        val spanType = host.type("com.oplusos.systemui.common.model.SpanSize")
        val cache = host.type("com.oplusos.systemui.common.model.SpanCache")
        val vertical = cache.gridMethod("spanSize", int, int).invoke(cache.getField("INSTANCE").get(null), 1, 2)
        normalizeRestoredSliders(host, vertical, spanType, pair)
        host.hook(static.gridMethod("getDefaultSize")) { hook ->
            if (FlexibleGrid.slider(staticSpec.invoke(hook.thisObject))) hook.result = vertical
        }

        val adapter = host.edit("view.EditTileAdapter")
        val getList = adapter.superclass!!.gridMethod("getDataList")
        host.hook(adapter.gridMethod("getItemViewType", int)) { hook ->
            val items = getList.invoke(hook.thisObject) as List<*>
            when (role(items.getOrNull(hook.args[0] as Int))) {
                BRIGHTNESS -> hook.result = BRIGHTNESS_VIEW_TYPE
                VOLUME -> hook.result = VOLUME_VIEW_TYPE
            }
        }

        val creation = ThreadLocal<String>()
        host.creatingSplitSlider = { creation.get() != null }
        val holderRoles = WeakHashMap<Any, String>()
        val ignored = WeakHashMap<Any, Unit>()
        val creator = host.edit("view.EditTileAdapter\$1").gridMethod("create", Context::class.java, int, ViewGroup::class.java)
        host.hook(creator, before = true) { hook ->
            val slider = when (hook.args[1] as Int) {
                BRIGHTNESS_VIEW_TYPE -> BRIGHTNESS
                VOLUME_VIEW_TYPE -> VOLUME
                else -> return@hook
            }
            creation.set(slider)
            try {
                val holder = XposedBridge.invokeOriginalMethod(creator, hook.thisObject,
                    arrayOf(hook.args[0], 2, hook.args[2]))
                if (holder != null) holderRoles[holder] = slider
                hook.result = holder
            } finally {
                creation.remove()
            }
        }

        val combined = host.edit("view.viewholder.EditableBrightnessVolumeViewHolder")
        val brightness = combined.getDeclaredField("brightnessViewHolder").apply { isAccessible = true }
        val volume = combined.getDeclaredField("volumeViewHolder").apply { isAccessible = true }
        val tileCreator = host.edit("view.viewholder.EditableBrightnessVolumeViewHolder\$1")
        val owner = tileCreator.getDeclaredField("this\$0").apply { isAccessible = true }
        val label = host.edit("view.tile.QsLabelView")
        val fetch = tileCreator.gridMethod("fetchTileView", label, spanType, flag)
        val sliderViews = WeakHashMap<ViewGroup, WeakReference<SliderContent>>()
        val holderLayouts = WeakHashMap<Any, WeakReference<FrameLayout>>()
        val splitBrightnessHolders = WeakHashMap<Any, Unit>()
        val splitBrightnessViews = WeakHashMap<View, Unit>()
        fun sliderFor(creatorObject: Any): String? = creation.get() ?: holderRoles[owner.get(creatorObject)]
        host.hook(fetch, before = true) { hook ->
            val holder = owner.get(hook.thisObject)
            val role = sliderFor(hook.thisObject) ?: return@hook
            val laidOut = holderLayouts[holder]?.get()
            if (laidOut != null) {
                hook.result = laidOut
                return@hook
            }
            if (role == BRIGHTNESS) {
                ignored[volume.get(holder)] = Unit
                splitBrightnessHolders[brightness.get(holder)] = Unit
            } else {
                ignored[brightness.get(holder)] = Unit
            }
        }
        host.hook(fetch) { hook ->
            val slider = sliderFor(hook.thisObject) ?: return@hook
            val layout = hook.result as? FrameLayout ?: return@hook
            if (sliderViews.containsKey(layout)) return@hook
            val light = lookup(layout, "brightness_slider")
            val sound = lookup(layout, "qs_volume_slider_layout")
            val kept = if (slider == BRIGHTNESS) light else sound
            val removed = if (slider == BRIGHTNESS) sound else light
            check(kept != null && removed != null && kept.parent === layout && removed.parent === layout)
            // ColorOS still updates the two-slider outline's drawable when the brightness theme changes.
            lookup(layout, "view_bg_stroke")?.alpha = 0f
            layout.removeView(removed)
            layout.removeView(kept)
            val content = SliderContent(kept)
            layout.addView(content, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            sliderViews[layout] = WeakReference(content)
            holderLayouts[owner.get(hook.thisObject)] = WeakReference(layout)
        }

        val toggle = host.qs("widget.OplusQsToggleSliderLayout")
        val sliderBase = host.type("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout")
        val getToggle = sliderBase.gridMethod("getToggleView")
        val getRadius = sliderBase.gridMethod("getBackgroundRadius")
        val layoutType = host.qs("widget.OplusQsBrightnessVolumeLayout")
        host.hook(layoutType.gridMethod("getViewRadius")) { hook ->
            val layout = hook.thisObject as ViewGroup
            val slider = sliderViews[layout]?.get()?.control ?: return@hook
            val native = getRadius.invoke(slider) as? Float ?: return@hook
            hook.result = native.coerceIn(0f, minOf(layout.width, layout.height) / 2f)
        }

        host.hook(brightness.type.gridMethod("initSliderLayout", toggle), before = true) { hook ->
            if (splitBrightnessHolders.containsKey(hook.thisObject)) (hook.args[0] as? View)?.let {
                splitBrightnessViews[it] = Unit
            }
        }
        val brightnessController = host.type("com.oplus.systemui.qs.slider.OplusQsBrightnessSliderController")
        val mirror = host.type("com.android.systemui.qs.brightness.MirrorController")
        val brightnessView = brightnessController.gridMethod("getView")
        val currentMirror = brightnessController.getDeclaredField("mMirror").apply { isAccessible = true }
        host.hook(brightnessController.gridMethod("setMirrorControllerAndMirror", mirror), before = true) { hook ->
            if (splitBrightnessViews.containsKey(brightnessView.invoke(hook.thisObject) as? View)) {
                currentMirror.set(hook.thisObject, null)
                hook.args[0] = null
            }
        }
        val colors = host.type("com.android.systemui.plugins.qs.QSSpecialModeUpdateMonitor\$ColorType")
        for (delegate in listOf(brightness.type, volume.type)) {
            for (method in listOf(delegate.gridMethod("initSliderLayout", toggle), delegate.gridMethod("onViewCreated"),
                delegate.gridMethod("setBeingDragged", flag), delegate.gridMethod("setEditMode", flag),
                delegate.gridMethod("setListening", flag), delegate.gridMethod("updateColor", colors))) {
                host.hook(method, before = true) { hook ->
                    if (ignored.containsKey(hook.thisObject)) hook.result = null
                }
            }
        }

        host.isSplitSlider = sliderViews::containsKey
        host.sliderLayers = { content, add ->
            val slider = sliderViews[content]?.get()?.control
            if (slider != null) (getToggle.invoke(slider) as? View)?.let(add)
        }
        fun layoutSlider(container: ViewGroup, width: Int, height: Int) {
            val orientation = sliderViews[container]?.get() ?: return
            if (width <= 0 || height <= 0) return
            if (orientation.glyph == null) orientation.glyph = getToggle.invoke(orientation.control) as? View
            orientation.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            val childWidth = orientation.measuredWidth
            val childHeight = orientation.measuredHeight
            val left = (width - childWidth) / 2
            val top = (height - childHeight) / 2
            if (orientation.left != left || orientation.top != top || orientation.width != childWidth || orientation.height != childHeight) {
                orientation.layout(left, top, left + childWidth, top + childHeight)
            }
        }

        val base = host.edit("view.viewholder.BaseEditableViewHolder")
        val frame = host.edit("view.deformation.DeformationFrameLayout")
        val getFrame = base.gridMethod("getDeformationContainer")
        val getContent = frame.gridMethod("getCurrInnerView")
        val getSize = grid.gridMethod("getSize")
        val setCurrentSize = frame.gridMethod("setCurSize", spanType)
        val updateResizeOutline = frame.gridMethod("updateStrokeAndDragBar\$default", frame)
        val pressing = frame.getDeclaredField("isDragBarBePressing").apply { isAccessible = true }
        val viewCreator = frame.getDeclaredField("tileViewCreator").apply { isAccessible = true }
        val cellInfo = viewCreator.type.gridMethod("getCellInfo")
        val cellWidth = cellInfo.returnType.gridMethod("getCellWidth")
        val cellHeight = cellInfo.returnType.gridMethod("getCellHeight")
        val calculator = host.qs("CellCalculatorManager")
        val cellCalculator = calculator.getField("Companion").get(null)
        val instance = cellCalculator.javaClass.gridMethod("getInstance", Context::class.java)
        val constraint = calculator.gridMethod("getLayoutConstraint", spanType, flag, flag, flag)
        val capsuleWidth = constraint.returnType.gridMethod("getCapsuleWidth")
        val capsuleHeight = constraint.returnType.gridMethod("getCapsuleHeight")
        val compact = cache.gridMethod("spanSize", int, int).invoke(cache.getField("INSTANCE").get(null), 1, 1)
        val enableResize = base.gridMethod("setEnableResize", flag)
        val inPersonal = base.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        val frameCompanion = frame.getField("Companion").get(null)
        val setSizeTag = frameCompanion.javaClass.declaredMethods.single { method ->
            method.name.startsWith("setSize\$") && method.parameterTypes.contentEquals(arrayOf(View::class.java, spanType))
        }.apply { isAccessible = true }
        host.hook(base.gridMethod("bindData", grid)) { hook ->
            if (!holderRoles.containsKey(hook.thisObject)) return@hook
            val tileFrame = getFrame.invoke(hook.thisObject)
            if (inPersonal.getBoolean(hook.thisObject)) enableResize.invoke(hook.thisObject, true)
            if (!pressing.getBoolean(tileFrame)) setCurrentSize.invoke(tileFrame, getSize.invoke(hook.args[0]))
        }
        host.hook(setCurrentSize, before = true) { hook ->
            val content = getContent.invoke(hook.thisObject) as? ViewGroup ?: return@hook
            if (sliderViews.containsKey(content)) setSizeTag.invoke(frameCompanion, content, hook.args[0])
        }
        host.hook(frame.gridMethod("onLayout", flag, int, int, int, int)) { hook ->
            val container = hook.thisObject as ViewGroup
            val view = getContent.invoke(container) as? ViewGroup ?: return@hook
            if (!sliderViews.containsKey(view) || pressing.getBoolean(container)) return@hook
            val cell = cellInfo.invoke(viewCreator.get(container)) ?: return@hook
            val regular = constraint.invoke(instance.invoke(cellCalculator, container.context), compact, false, false, false)
            val horizontalGap = (cellWidth.invoke(cell) as Int) - (capsuleWidth.invoke(regular) as Int)
            val verticalGap = (cellHeight.invoke(cell) as Int) - (capsuleHeight.invoke(regular) as Int)
            val width = container.width - horizontalGap.coerceAtLeast(0)
            val height = container.height - verticalGap.coerceAtLeast(0)
            if (width <= 0 || height <= 0) return@hook
            val left = (container.width - width) / 2
            val top = view.top.coerceIn(0, container.height - height)
            if (view.left != left || view.width != width || view.height != height || view.top != top) {
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                view.layout(left, top, left + width, top + height)
                updateResizeOutline.invoke(null, container)
            }
            layoutSlider(view, width, height)
        }

        val drag = host.edit("view.animation.deform.DragResizeHelper")
        val current = drag.getDeclaredField("currHostView").apply { isAccessible = true }
        host.hook(drag.gridMethod("access\$onSizeChange", drag, int, int)) { hook ->
            val view = current.get(hook.args[0]) as? ViewGroup ?: return@hook
            layoutSlider(view, hook.args[1] as Int, hook.args[2] as Int)
        }
    }

    private fun normalizeRestoredSliders(host: FlexibleGrid.Host, vertical: Any, span: Class<*>, pair: Class<*>) {
        val int = Int::class.javaPrimitiveType!!
        val continuation = host.type("kotlin.coroutines.Continuation")
        val repository = host.edit("data.repo.SepUserTileConfigRepository")
        val config = host.edit("data.model.TileConfig")
        val spec = config.gridMethod("getTileSpec")
        val location = config.gridMethod("getLocation")
        val loc = location.returnType
        val column = loc.gridMethod("getStartCol")
        val row = loc.gridMethod("getStartRow")
        val page = loc.gridMethod("getPageIndex")
        val locCache = host.type("com.oplusos.systemui.common.model.LocCache")
        val locInstance = locCache.getField("INSTANCE").get(null)
        val newLoc = locCache.gridMethod("loc", int, int, int)
        val newConfig = config.getConstructor(String::class.java, span, loc, List::class.java)
        val sizes = listOf(vertical)

        fun normalize(top: List<*>, bottom: List<*>): Pair<List<*>, List<*>>? {
            if (top.none { spec.invoke(it) == COMBINED } && bottom.none { spec.invoke(it) == COMBINED }) return null
            val known = (top.asSequence() + bottom.asSequence()).map { spec.invoke(it) }.toMutableSet()
            fun convert(items: List<*>): List<*> = buildList {
                for (tile in items) {
                    if (spec.invoke(tile) != COMBINED) {
                        add(tile)
                        continue
                    }
                    val cell = location.invoke(tile)
                    if (known.add(BRIGHTNESS)) add(newConfig.newInstance(BRIGHTNESS, vertical, cell, sizes))
                    if (known.add(VOLUME)) {
                        val x = column.invoke(cell) as Int
                        val next = if (x < 0) cell else newLoc.invoke(locInstance, page.invoke(cell), x + 1, row.invoke(cell))
                        add(newConfig.newInstance(VOLUME, vertical, next, sizes))
                    }
                }
            }
            return convert(top) to convert(bottom)
        }

        val first = pair.gridMethod("getFirst")
        val second = pair.gridMethod("getSecond")
        val newPair = pair.getConstructor(Any::class.java, Any::class.java)
        val load = repository.gridMethod("loadTilesFromDbOrDefault", int, host.type("kotlin.coroutines.jvm.internal.ContinuationImpl"))
        host.hook(load) { hook ->
            val result = hook.result
            if (!pair.isInstance(result)) return@hook
            normalize(first.invoke(result) as List<*>, second.invoke(result) as List<*>)?.let { (top, bottom) ->
                hook.result = newPair.newInstance(top, bottom)
                GlassLogger.i(FlexibleGrid.TAG, "Separated brightness and volume in loaded layout")
            }
        }
        // The editor and the system restore both persist through this repository entry point.
        host.hook(repository.gridMethod("setTileConfigs", List::class.java, List::class.java, continuation),
            before = true) { hook ->
            val top = hook.args[0] as? List<*>
            val bottom = hook.args[1] as? List<*>
            normalize(top.orEmpty(), bottom.orEmpty())?.let { (normalizedTop, normalizedBottom) ->
                if (top != null) hook.args[0] = normalizedTop
                if (bottom != null) hook.args[1] = normalizedBottom
                GlassLogger.i(FlexibleGrid.TAG, "Separated brightness and volume in restored layout")
            }
        }
    }

    private fun split(specs: List<*>) = specs.flatMap { if (it == COMBINED) listOf(BRIGHTNESS, VOLUME) else listOf(it) }

    @SuppressLint("DiscouragedApi")
    private fun lookup(root: View, name: String): View? =
        root.findViewById(root.resources.getIdentifier(name, "id", root.context.packageName))
}
