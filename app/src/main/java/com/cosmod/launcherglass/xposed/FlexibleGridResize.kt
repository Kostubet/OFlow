package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal object FlexibleGridResize {
    fun install(host: FlexibleGrid.Host) {
        val spanType = host.type("com.oplusos.systemui.common.model.SpanSize")
        val cache = host.type("com.oplusos.systemui.common.model.SpanCache")
        val span = cache.gridMethod("spanSize", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        val cacheInstance = cache.getField("INSTANCE").get(null)
        fun shape(columns: Int, rows: Int): Any = checkNotNull(span.invoke(cacheInstance, columns, rows))
        val compact = shape(1, 1)
        val horizontal = shape(2, 1)
        val vertical = shape(1, 2)
        val large = shape(2, 2)
        val all = listOf(compact, horizontal, vertical, large)
        val sliderShapes = listOf(horizontal, vertical, large)
        val stockShapes = listOf(compact, horizontal, large)
        useFourColumns(host)
        val frame = host.edit("view.deformation.DeformationFrameLayout")
        if (host.mode.resize) {
            val savedSize = frame.gridMethod("getCurSize")
            host.hook(frame.gridMethod("getCurrRealSize"), before = true) { hook ->
                hook.result = savedSize.invoke(hook.thisObject)
            }
            host.avoidInlining(frame.gridMethod("refreshInnerView"))
        }
        val sliderCreator = host.edit("view.viewholder.EditableBrightnessVolumeViewHolder\$1")
        host.hook(frame.gridMethod("init", spanType, host.edit("view.deformation.ITileViewCreator"),
            host.edit("view.animation.deform.IDeformationAnimationController"), Boolean::class.javaPrimitiveType!!),
            before = true) { hook ->
            if (sliderCreator.isInstance(hook.args[1])) hook.args[0] = if (host.creatingSplitSlider()) vertical else large
        }

        for (type in listOf(host.edit("data.model.TileStaticConfig"), host.edit("data.model.TileConfig"))) {
            val spec = type.gridMethod("getTileSpec")
            host.hook(type.gridMethod("getSupportSizes")) { hook ->
                val id = spec.invoke(hook.thisObject) as String
                if (host.mode.split && FlexibleGrid.slider(id)) {
                    hook.result = sliderShapes
                } else if (host.mode.resize && !id.startsWith("innerFake_")) {
                    hook.result = if (id == "ringermode") stockShapes else all
                }
            }
        }
        if (!host.mode.resize) {
            FlexibleGridMotion.install(host, frame, hasRestrictedFootprints = host.isSplitSlider,
                visitExtraLayers = host.sliderLayers)
            return
        }
        val media = FlexibleGridMedia.install(host, frame, listOf(vertical, horizontal, large, shape(4, 1), shape(4, 2)))
        addCompactTileInSelectedCell(host, spanType, compact)

        val adapter = host.edit("view.EditTileAdapter")
        val lowerTiles = FlexibleGridLowerTiles()
        host.installLowerTiles { lowerTiles.install(host, adapter, compact) }
        val enable = adapter.gridMethod("setResizeEnabled", Boolean::class.javaPrimitiveType!!)
        val personal = adapter.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        val editing = adapter.getDeclaredField("isEditMode").apply { isAccessible = true }
        val editMode = adapter.gridMethod("updateEditMode\$1", Boolean::class.javaPrimitiveType!!)
        host.hook(editMode) { hook ->
            if (hook.args[0] == true && personal.getBoolean(hook.thisObject)) enable.invoke(hook.thisObject, true)
        }
        host.hook(enable, before = true) { hook ->
            if (personal.getBoolean(hook.thisObject) && editing.getBoolean(hook.thisObject)) hook.args[0] = true
        }
        val viewHolder = host.edit("view.viewholder.EditableTileViewHolder")

        val tileBase = host.edit("view.tile.OplusQSResizeableTileView")
        val iconView = host.edit("view.tile.OplusQSIconView")
        val staticIcon = iconView.gridMethod("getIconView")
        val getIcon = tileBase.gridMethod("getIcon")
        val getBackground = tileBase.gridMethod("getBg")
        val getState = tileBase.gridMethod("getTileState")
        val labelType = host.edit("view.tile.QsLabelView")
        val getLeft = tileBase.gridMethod("getLeftView")
        val state = host.type("com.android.systemui.plugins.qs.QSTile\$State")
        val activation = state.getField("state")
        val getContext = host.type("com.oplusos.systemui.common.viewholder.BaseViewHolder").gridMethod("getContext")
        val tile = host.edit("view.tile.OplusQSResizeableTileViewOneXOne")
        val newIcon = iconView.getDeclaredConstructor(Context::class.java, spanType, Boolean::class.javaPrimitiveType!!)
        val newTile = tile.getDeclaredConstructor(Context::class.java,
            host.type("com.android.systemui.plugins.qs.QSIconView"), labelType)
        val setLabelView = tileBase.gridMethod("setLabelView", labelType)
        val recycle = tileBase.gridMethod("onRecycle")
        val verticalTiles = WeakHashMap<View, Unit>()
        host.hook(viewHolder.gridMethod("fetchTileView", spanType, Boolean::class.javaPrimitiveType!!), before = true) { hook ->
            if (hook.args[0] != vertical) return@hook
            val context = getContext.invoke(hook.thisObject) as Context
            val icon = newIcon.newInstance(context, compact, false) as View
            val view = newTile.newInstance(context, icon, null) as View
            val left = getLeft.invoke(view) as FrameLayout
            left.layoutParams = left.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
            val density = context.resources.displayMetrics.density
            val inset = (5 * density).roundToInt()
            val iconHeight = (44 * density).roundToInt()
            icon.layoutParams = FrameLayout.LayoutParams(-1, iconHeight, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { topMargin = inset }
            verticalTiles[view] = Unit
            hook.result = view
        }
        host.hook(tile.gridMethod("getTileViewSize")) { hook ->
            if (verticalTiles.containsKey(hook.thisObject as View)) hook.result = vertical
        }
        host.hook(tile.gridMethod("getCornerRadius")) { hook ->
            val view = hook.thisObject as View
            if (verticalTiles.containsKey(view)) hook.result = sliderCornerRadius(view)
        }
        host.hook(tile.gridMethod("getViewRadius")) { hook ->
            val view = hook.thisObject as View
            if (verticalTiles.containsKey(view)) hook.result = sliderCornerRadius(view)
        }
        val companion = host.edit("view.viewholder.EditableTileViewHolder\$Companion")
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val replaceDuringDrag = resizeCallback.gridMethod("updateInnerView", View::class.java, spanType)
        val switching = ThreadLocal<Int>()
        host.avoidInlining(replaceDuringDrag)
        host.scope(replaceDuringDrag, switching)
        host.hook(companion.gridMethod("recycle", host.type("com.android.systemui.plugins.qs.QSTileView")), before = true) { hook ->
            // The deformation helper returns the old size to the pool after restoring its overlay.
            if (switching.get() != null) {
                hook.result = null
                return@hook
            }
            val view = hook.args[0] as View
            if (!verticalTiles.containsKey(view)) return@hook
            setLabelView.invoke(view, null)
            recycle.invoke(view)
            verticalTiles.remove(view)
            hook.result = null
        }
        val current = frame.gridMethod("getCurrInnerView")
        val size = frame.gridMethod("getCurSize")
        val outerLabel = frame.gridMethod("getLabelView")
        val inPersonalArea = frame.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        fun resizable(frameView: Any) = inPersonalArea.getBoolean(frameView) || lowerTiles.ownsFrame(frameView as View)
        FlexibleGridDrag.install(host, frame, ::resizable)
        val updateLabelVisibility = frame.gridMethod("updateLabelViewVisibility")
        host.hook(updateLabelVisibility) { hook ->
            val view = current.invoke(hook.thisObject)
            if (!tile.isInstance(view)) return@hook
            val spanSize = size.invoke(hook.thisObject)
            if (inPersonalArea.getBoolean(hook.thisObject) && (spanSize == compact || spanSize == vertical) ||
                lowerTiles.ownsFrame(hook.thisObject as View) && spanSize == vertical) {
                (outerLabel.invoke(hook.thisObject) as View).visibility = View.INVISIBLE
            }
        }
        host.hook(frame.gridMethod("setCurSize", spanType)) { hook -> updateLabelVisibility.invoke(hook.thisObject) }
        val squareTile = host.edit("view.tile.OplusQSResizeableTileViewTwoXTwo")
        installSquareLabels(host, squareTile, state)
        installStableTileRendering(host, frame, tileBase, squareTile, viewHolder, current, ::resizable,
            verticalTiles::containsKey, state)
        finishUnsupportedFixedTransforms(host, frame, spanType, ::resizable, compact, horizontal)
        val blurTitle = FlexibleGridContentMotion.install(host, frame, tileBase, getIcon, staticIcon,
            tileBase.gridMethod("getSecondaryClickHostView"))

        val property = host.type("com.oplus.systemui.qs.base.shareanimation.ShareTransitionProperty")
        val getElementId = property.gridMethod("getSharedElementId")
        for (name in listOf("TileDeformationAnimationController", "MediaDeformationAnimationController")) {
            val controller = host.edit("view.animation.deform.$name")
            host.hook(controller.gridMethod("createShareTransitionProperties", ViewGroup::class.java, Map::class.java)) { hook ->
                val properties = hook.result as? Map<*, *> ?: return@hook
                val supported = properties.filter { (transition, target) ->
                    val elementId = getElementId.invoke(transition) as Int
                    elementId == View.NO_ID || (target as ViewGroup).findViewById<View>(elementId) != null
                }
                if (supported.size != properties.size) hook.result = supported
            }
        }

        val resizeTarget = FlexibleGridMotion.install(host, frame, blurTitle,
            usesLauncherMotion = { tileBase.isInstance(it) || media.contains(it) },
            hasRestrictedFootprints = host.isSplitSlider) { root, apply ->
            host.sliderLayers(root, apply)
            media.contentLayer(root)?.let(apply)
            if (tileBase.isInstance(root)) {
                val icon = getIcon.invoke(root)
                if (iconView.isInstance(icon)) (staticIcon.invoke(icon) as? View)?.let(apply)
                val stateValue = getState.invoke(root)
                if (stateValue != null && activation.getInt(stateValue) == 2) (getBackground.invoke(root) as? View)?.let(apply)
            }
        }
        FlexibleGridNeighbors.install(host, frame, lowerTiles::takePreview, resizeTarget)
    }

    private fun installSquareLabels(
        host: FlexibleGrid.Host,
        tile: Class<*>,
        state: Class<*>,
    ) {
        val title = tile.getDeclaredField("labelTitle").apply { isAccessible = true }
        val description = tile.getDeclaredField("labelDesc").apply { isAccessible = true }
        val container = tile.getDeclaredField("labelContainer").apply { isAccessible = true }
        val label = state.getField("label")
        val secondaryLabel = state.getField("secondaryLabel")
        val importantLabel = state.getField("importantLabel")
        val detailUpdate = tile.gridMethod("updateLabelDescText\$1", state)
        fun extraLabel(value: Any?): CharSequence? {
            val name = label.get(value) as? CharSequence
            return (secondaryLabel.get(value) as? CharSequence)?.takeIf { it.isNotBlank() && it != name }
                ?: (importantLabel.get(value) as? CharSequence)?.takeIf { it.isNotBlank() && it != name }
        }
        host.avoidInlining(tile.gridMethod("handleTileStateChange", state))
        val flag = Boolean::class.javaPrimitiveType!!
        for (name in listOf("doAnimation", "refreshTextDesc")) {
            host.hook(tile.gridMethod(name, state, flag), before = true) { hook ->
                if (hook.args[1] == false && extraLabel(hook.args[0]) != null) hook.args[1] = true
            }
        }
        host.hook(detailUpdate) { hook ->
            val detail = description.get(hook.thisObject) as android.widget.TextSwitcher
            if (!(detail.currentView as? TextView)?.text.isNullOrBlank()) return@hook
            val extra = extraLabel(hook.args[0]) ?: return@hook
            detail.setCurrentText(extra)
        }
        host.hook(tile.gridMethod("handleTileStateChange", state)) { hook ->
            val view = hook.thisObject as View
            val group = container.get(view) as ViewGroup
            val params = group.layoutParams
            if (params.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                if (params is ViewGroup.MarginLayoutParams) params.marginEnd = params.marginStart
                group.layoutParams = params
            }
            for (field in listOf(title, description)) {
                val switcher = field.get(view) as ViewGroup
                for (i in 0 until switcher.childCount) (switcher.getChildAt(i) as? TextView)?.apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            }
        }
    }

    private fun addCompactTileInSelectedCell(host: FlexibleGrid.Host, span: Class<*>, compact: Any) {
        val loc = host.type("com.oplusos.systemui.common.model.Loc")
        val column = loc.gridMethod("getStartCol")
        val row = loc.gridMethod("getStartRow")
        val page = loc.gridMethod("getPageIndex")
        val editor = host.edit("viewmodel.interactor.TileEditInteractor")
        val add = editor.gridMethod("addTile", String::class.java, Int::class.javaPrimitiveType!!, loc, span,
            host.type("kotlin.coroutines.Continuation"))
        host.hook(add, before = true) { hook ->
            val cell = hook.args[2] ?: return@hook
            if ((column.invoke(cell) as Int) < 0 || (row.invoke(cell) as Int) < 0) return@hook
            val selectedPage = page.invoke(cell) as Int
            if (selectedPage >= 0) hook.args[1] = selectedPage
            val spec = hook.args[0] as String
            if (hook.args[3] == null && !spec.startsWith("innerFake_")) hook.args[3] = compact
        }
    }

    private fun finishUnsupportedFixedTransforms(
        host: FlexibleGrid.Host,
        frame: Class<*>,
        span: Class<*>,
        resizable: (Any) -> Boolean,
        compact: Any,
        horizontal: Any,
    ) {
        val continuation = host.type("kotlin.jvm.functions.Function1")
        val complete = continuation.getMethod("invoke", Any::class.java)
        val current = frame.gridMethod("getCurrRealSize")
        val end = frame.gridMethod("endAnim")
        val companion = frame.getField("Companion").get(null)
        val getSize = companion.javaClass.gridMethod("getSize", View::class.java)
        val valid = frame.getDeclaredField("_validSizeMap").apply { isAccessible = true }
        val native = setOf(compact, horizontal)
        fun canAnimate(view: Any, source: Any?): Boolean = source in native && current.invoke(view) in native &&
            (valid.get(view) as Map<*, *>).keys.containsAll(native)

        host.hook(frame.gridMethod("executeSizeTransformAnimation", span, continuation), before = true) { hook ->
            if (!resizable(hook.thisObject) || canAnimate(hook.thisObject, hook.args[0])) return@hook
            end.invoke(hook.thisObject)
            hook.result = null
            hook.args[1]?.let { complete.invoke(it, false) }
        }
        val controller = host.edit("view.animation.deform.IDeformationAnimationController")
        host.hook(frame.gridMethod("sizeAnimContinue", controller, ViewGroup::class.java, continuation), before = true) { hook ->
            if (!resizable(hook.thisObject) || canAnimate(hook.thisObject, getSize.invoke(companion, hook.args[1]))) {
                return@hook
            }
            end.invoke(hook.thisObject)
            hook.result = null
            hook.args[2]?.let { complete.invoke(it, false) }
        }
    }

    private fun installStableTileRendering(
        host: FlexibleGrid.Host,
        frame: Class<*>,
        tileType: Class<*>,
        squareTile: Class<*>,
        holder: Class<*>,
        current: java.lang.reflect.Method,
        resizable: (Any) -> Boolean,
        verticalTile: (View) -> Boolean,
        state: Class<*>,
    ) {
        val int = Int::class.javaPrimitiveType!!
        val flag = Boolean::class.javaPrimitiveType!!
        val outline = host.type("com.oplusos.systemui.common.outline.CornerOutlineProvider")
        val rounded = host.type("com.oplusos.systemui.common.outline.RoundRectOutlineProvider")
            .getConstructor(Float::class.javaPrimitiveType!!, Float::class.javaObjectType)
        val drawable = tileType.gridMethod("getTransitionDrawable")
        val layer = drawable.returnType.superclass!!
        val getOutline = layer.gridMethod("getPathProvider")
        val setOutline = layer.gridMethod("setPathProvider", outline)
        val byRadius = HashMap<Int, Any>()
        val circularOutlines = IdentityHashMap<Any, Unit>()
        val appliedOutlines = WeakHashMap<Drawable, Any>()
        val nativeOutlines = WeakHashMap<Drawable, Any>()
        val managedTiles = WeakHashMap<View, Unit>()
        fun restoreOutline(material: Drawable) {
            if (appliedOutlines.remove(material) == null) return
            nativeOutlines.remove(material)?.let { setOutline.invoke(material, it) }
            material.invalidateSelf()
        }
        host.hook(setOutline, before = true) { hook ->
            val material = hook.thisObject as Drawable
            val applied = appliedOutlines[material] ?: return@hook
            val requested = hook.args[0] ?: return@hook
            if (requested !== applied) nativeOutlines[material] = requested
            hook.args[0] = applied
        }
        for (method in listOf("getCornerRadius", "getViewRadius")) {
            host.hook(squareTile.gridMethod(method)) { hook ->
                val tile = hook.thisObject as View
                if (tile in managedTiles) hook.result = sliderCornerRadius(tile)
            }
        }
        fun updateOutline(tile: View, width: Int, height: Int, deforming: Boolean = false) {
            if (width <= 0 || height <= 0) return
            val material = drawable.invoke(tile) as Drawable
            if (!squareTile.isInstance(tile) && !verticalTile(tile) && !deforming) {
                restoreOutline(material)
                return
            }
            val currentOutline = getOutline.invoke(material) ?: return
            if (squareTile.isInstance(tile)) managedTiles[tile] = Unit
            val radius = sliderCornerRadius(tile, width, height)
            val radiusKey = radius.roundToInt()
            val roundedOutline = byRadius.getOrPut(radiusKey) {
                rounded.newInstance(radiusKey.toFloat(), null).also { circularOutlines[it] = Unit }
            }
            if (material !in appliedOutlines) nativeOutlines[material] = currentOutline
            appliedOutlines[material] = roundedOutline
            if (currentOutline !== roundedOutline) {
                setOutline.invoke(material, roundedOutline)
                material.invalidateSelf()
            }
        }
        installRoundedGlassStroke(host, outline, circularOutlines::containsKey)

        val frameBackground = tileType.gridMethod("getBg")
        host.hook(tileType.gridMethod("onRecycle"), before = true) { hook ->
            managedTiles.remove(hook.thisObject as View)
            restoreOutline(drawable.invoke(hook.thisObject) as Drawable)
        }
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val resizeFrame = resizeCallback.getDeclaredField("this\$0").apply { isAccessible = true }
        host.hook(resizeCallback.gridMethod("onSizeChanged", int, int)) { hook ->
            val container = resizeFrame.get(hook.thisObject)
            if (!resizable(container)) return@hook
            val view = current.invoke(container) as? View ?: return@hook
            if (!tileType.isInstance(view)) return@hook
            val width = hook.args[0] as Int
            val height = hook.args[1] as Int
            val background = frameBackground.invoke(view) as View
            background.setLeftTopRightBottom(background.left, background.top, background.left + width, background.top + height)
            updateOutline(view, width, height, width != view.measuredWidth || height != view.measuredHeight)
        }
        host.hook(frame.gridMethod("onLayout", flag, int, int, int, int)) { hook ->
            if (!resizable(hook.thisObject)) return@hook
            val view = current.invoke(hook.thisObject) as? View ?: return@hook
            if (tileType.isInstance(view)) updateOutline(view, view.width, view.height)
        }
        val resizeHelper = host.edit("view.animation.deform.DragResizeHelper")
        val resizeHost = resizeHelper.getDeclaredField("cellHostView").apply { isAccessible = true }
        host.hook(resizeHelper.gridMethod("access\$onEnd", resizeHelper)) { hook ->
            val container = resizeHost.get(hook.args[0])
            if (!resizable(container)) return@hook
            val view = current.invoke(container) as? View ?: return@hook
            if (tileType.isInstance(view)) updateOutline(view, view.width, view.height)
        }

        val spec = state.getField("spec")
        val nativeState = tileType.gridMethod("getTileState")
        val setState = tileType.gridMethod("setStateImmediately", state)
        val model = host.edit("view.viewholder.TileViewModel")
        val tile = model.gridMethod("getQsTile")
        val readState = tile.returnType.getMethod("getState")
        val getSpec = tile.returnType.getMethod("getTileSpec")
        val ownerSpecs = WeakHashMap<View, String>()
        host.hook(tileType.gridMethod("init", tile.returnType), before = true) { hook ->
            val view = hook.thisObject as View
            val id = getSpec.invoke(hook.args[0]) as? String
            if (id.isNullOrEmpty()) ownerSpecs.remove(view) else ownerSpecs[view] = id
        }
        val update = host.edit("view.tile.OplusQSResizeableTileView\$StateChangeRunnable")
        val updateView = update.getDeclaredField("this\$0").apply { isAccessible = true }
        val updateState = update.getDeclaredField("newState").apply { isAccessible = true }
        host.hook(update.gridMethod("run"), before = true) { hook ->
            val view = updateView.get(hook.thisObject) as View
            if (!view.isAttachedToWindow) return@hook
            val expected = ownerSpecs[view] ?: return@hook
            val incoming = spec.get(updateState.get(hook.thisObject)) as? String
            if (!incoming.isNullOrEmpty() && incoming != expected) hook.result = null
        }
        val grid = host.type("com.oplusos.systemui.common.viewholder.GridData")
        val getData = grid.gridMethod("getData")
        val real = holder.gridMethod("getCurrRealTileView")
        host.hook(holder.gridMethod("bindData", grid)) { hook ->
            val view = real.invoke(hook.thisObject) as? View ?: return@hook
            if (!tileType.isInstance(view)) return@hook
            val actual = readState.invoke(tile.invoke(getData.invoke(hook.args[0]))) ?: return@hook
            val displayed = nativeState.invoke(view)
            if (displayed == null || spec.get(displayed) != spec.get(actual)) setState.invoke(view, actual)
        }
    }

    private fun installRoundedGlassStroke(host: FlexibleGrid.Host, outline: Class<*>, isCircular: (Any) -> Boolean) {
        runCatching {
            val mixed = host.type("com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable")
            val glass = mixed.getDeclaredField("autoBlurDrawable").type
            val template = mixed.getDeclaredField("strokeParamsTemplate").type
            val proxy = glass.gridMethod("getViewBlurProxy")
            val config = proxy.returnType.gridMethod("getBlurConfig")
            val params = config.returnType.gridMethod("getGradientStrokeCornerParam")
            val type = host.type("com.oplus.posteffect.params.CornerType")
            val circularArc = type.getField("FULL").get(null)
            val setType = params.returnType.gridMethod("setType", type)
            val setWeight = params.returnType.gridMethod("setWeight", Float::class.javaPrimitiveType!!)
            host.avoidInlining(mixed.gridMethod("invalidatePath"))
            host.hook(outline.gridMethod("updateStrokeParams", glass, template)) { hook ->
                if (!isCircular(hook.thisObject) || hook.args[1] == null) return@hook
                // ColorOS selects a G2 stroke for tall tiles. The custom capsule uses circular arcs.
                val stroke = params.invoke(config.invoke(proxy.invoke(hook.args[0])))
                setType.invoke(stroke, circularArc)
                setWeight.invoke(stroke, 1f)
            }
        }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "tile_stroke_contract") { "Native tile stroke contract: $error" }
        }
    }

    private fun sliderCornerRadius(view: View, width: Int = view.width, height: Int = view.height): Float {
        val shortEdge = minOf(width, height)
        val radius = 31f * view.resources.displayMetrics.density
        return if (shortEdge > 0) minOf(radius, shortEdge * .5f) else radius
    }

    private fun useFourColumns(host: FlexibleGrid.Host) {
        val converter = host.edit("data.algorithm.DataConvertorKt")
        val transforms = converter.declaredMethods.filter { method ->
            method.name in setOf("mergeTwoCols", "revertToTwoCols") && Modifier.isStatic(method.modifiers) &&
                method.parameterTypes.contentEquals(arrayOf(method.returnType))
        }
        check(transforms.size == 7) { "Unexpected number of Quick Settings grid transforms" }
        for (transform in transforms) host.hook(transform, before = true) { hook ->
            val value = hook.args[0]
            hook.result = if (value is List<*>) ArrayList(value) else value
        }

        val calculator = host.qs("CellCalculatorManager")
        val bool = Boolean::class.javaPrimitiveType!!
        val int = Int::class.javaPrimitiveType!!
        val size = calculator.gridMethod("getCellSize", bool)
        val width = size.returnType.gridMethod("getCellWidth")
        val height = size.returnType.gridMethod("getCellHeight")
        val newSize = size.returnType.getDeclaredConstructor(int, int)
        val span = host.type("com.oplusos.systemui.common.model.SpanSize")
        host.avoidInlining(calculator.gridMethod("getGridInfo", bool, bool))
        val constraint = calculator.gridMethod("getLayoutConstraint", span, bool, bool, bool)
        host.avoidInlining(constraint)
        if (host.mode.resize) {
            // The personal pager already supplies four-column spans. Use that span for capsule bounds.
            host.hook(constraint, before = true) { hook -> hook.args[3] = false }
        }
        val scope = ThreadLocal<Int>()
        val proxy = host.edit("component.proxy.CellSizeChangeProxy")
        val constructLayout = proxy.declaredMethods.single { method ->
            Modifier.isStatic(method.modifiers) && method.parameterTypes.contentEquals(arrayOf(proxy)) &&
                method.returnType.name == "com.oplus.systemui.qs.base.widget.recyclerview.StaggeredPagerLayoutManager"
        }
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val root = host.qs("OplusQSRootViewComponent")
        for (caller in listOf(constructLayout, proxy.gridMethod("onCellSizeChange", bool),
            resizeCallback.gridMethod("onSizeChanged", int, int), root.gridMethod("updateResource", String::class.java, bool))) {
            host.avoidInlining(caller)
            host.scope(caller, scope)
        }
        host.hook(size) { hook ->
            if (hook.args[0] != true || scope.get() == null) return@hook
            val native = hook.result
            hook.result = newSize.newInstance((width.invoke(native) as Int) / 2, height.invoke(native))
        }

        val plugin = host.edit("view.viewholder.EditablePluginViewHolder")
        val pluginSize = host.type("com.android.systemui.plugins.qs.SpanSizeInPlugin")
        val pluginColumns = pluginSize.gridMethod("getColSpan")
        val pluginRows = pluginSize.gridMethod("getRowSpan")
        val newPluginSize = pluginSize.getDeclaredConstructor(int, int)
        host.hook(plugin.gridMethod("getLayoutInfo", pluginSize), before = true) { hook ->
            val request = hook.args[0]
            hook.args[0] = newPluginSize.newInstance(2 * (pluginColumns.invoke(request) as Int), pluginRows.invoke(request))
        }
    }
}
