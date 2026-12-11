package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.lang.reflect.Method
import java.util.IdentityHashMap
import kotlin.math.exp
import kotlin.math.roundToInt

internal object FlexibleGridContentMotion {
    fun install(
        host: FlexibleGrid.Host,
        frame: Class<*>,
        tileType: Class<*>,
        icon: Method,
        iconImage: Method,
        labelContainer: Method,
    ): (View, RenderEffect?) -> Unit {
        val helper = host.edit("view.animation.deform.DragResizeHelper")
        val int = Int::class.javaPrimitiveType!!
        val hosts = helper.getDeclaredField("allSupportHost").apply { isAccessible = true }
        val sizes = helper.getDeclaredField("validSizeMap").apply { isAccessible = true }
        val current = helper.getDeclaredField("currHostView").apply { isAccessible = true }
        val parent = helper.getDeclaredField("cellHostView").apply { isAccessible = true }
        val iconBackdrop = iconImage.declaringClass.getDeclaredField("iconBgView").apply { isAccessible = true }
        val hasIconBackdrop = iconImage.declaringClass.getDeclaredField("showIconBg").apply { isAccessible = true }
        val iconBackdropDrawable = iconImage.declaringClass.gridMethod("getIconBgDrawable")
        val updateIconDrawable = iconImage.declaringClass.gridMethod("onIconDrawableUpdate", Boolean::class.javaPrimitiveType!!)
        val updateIconBackdrop = iconImage.declaringClass.gridMethod("updateIconBgDrawable")
        val gestures = IdentityHashMap<Any, Gesture>()
        val byFrame = IdentityHashMap<View, Any>()
        val byTile = IdentityHashMap<View, Gesture>()

        fun clear(key: Any) {
            val gesture = gestures.remove(key) ?: return
            byFrame.remove(gesture.frame)
            gesture.reset()
        }

        val start = helper.gridMethod("onActionDown", MotionEvent::class.java, ViewGroup::class.java,
            host.type("kotlin.jvm.functions.Function0"))
        val controller = helper.gridMethod("getAnimationController")
        val tileController = host.edit("view.animation.deform.TileDeformationAnimationController")
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val resizeFrame = resizeCallback.getDeclaredField("this\$0").apply { isAccessible = true }
        val onSizeChanged = resizeCallback.gridMethod("onSizeChanged", int, int)
        host.avoidInlining(onSizeChanged)
        val activeControllers = IdentityHashMap<Any, Gesture>()
        val preparing = ThreadLocal<Any>()
        val inDrag = tileController.superclass!!.getDeclaredField("isForDrag").apply { isAccessible = true }
        val backgroundBounds = tileController.getDeclaredField("bgBoundTransitionProperty").apply { isAccessible = true }
        val createProperties = tileController.gridMethod("createShareTransitionProperties", ViewGroup::class.java, Map::class.java)
        tileController.superclass!!.declaredMethods.filter { it.name == "prepare" }.forEach(host::avoidInlining)
        host.hook(start, before = true) { hook ->
            if (host.motion.animationsEnabled && tileType.isInstance(hook.args[1])) preparing.set(hook.thisObject)
        }
        host.cleanup(start) { hook ->
            preparing.remove()
            if (hook.hasThrowable() || hook.result != true) clear(hook.thisObject)
        }
        host.hook(createProperties) { hook ->
            val key = preparing.get() ?: return@hook
            if (!inDrag.getBoolean(hook.thisObject) || controller.invoke(key) !== hook.thisObject || key in gestures) return@hook
            val currentTile = hook.args[0] as View
            val shapes = sizes.get(key) as Map<*, *>
            val candidates = hosts.get(key) as Map<*, *>
            val anchors = candidates.mapNotNull { (shape, candidate) ->
                val tile = candidate as? View ?: return@mapNotNull null
                if (!tileType.isInstance(tile)) return@mapNotNull null
                val viewport = shapes[shape] as? Size ?: return@mapNotNull null
                if (tile !== currentTile) {
                    // Capture the incoming label before the OEM moves shared elements to its overlay.
                    tile.measure(View.MeasureSpec.makeMeasureSpec(viewport.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(viewport.height, View.MeasureSpec.EXACTLY))
                    tile.layout(0, 0, viewport.width, viewport.height)
                }
                val iconView = icon.invoke(tile) as? View ?: return@mapNotNull null
                val stockIcon = iconImage.declaringClass.isInstance(iconView)
                val image = if (stockIcon) iconImage.invoke(iconView) as? View else null
                val glyph = image?.takeIf { it.width > 0 && it.height > 0 } ?: iconView
                if (glyph.width <= 0 || glyph.height <= 0) return@mapNotNull null
                val backdrop = if (stockIcon) (iconBackdrop.get(iconView) as? View)?.takeIf {
                    it.visibility == View.VISIBLE && it.width > 0 && it.height > 0
                } else null
                if (backdrop != null && backdrop.background == null && hasIconBackdrop.getBoolean(iconView)) {
                    // Resize candidates are measured before attachment, when ColorOS normally binds the icon plate.
                    backdrop.background = iconBackdropDrawable.invoke(iconView) as Drawable
                    updateIconDrawable.invoke(iconView, false)
                    updateIconDrawable.invoke(iconView, true)
                    updateIconBackdrop.invoke(iconView)
                }
                val title = findLabelView(tile, labelContainer, iconView)
                Anchor(tile, glyph, backdrop, title, viewport)
            }
            if (anchors.size < 2 || anchors.none { it.root === currentTile }) return@hook
            val root = parent.get(key) as View
            val driver = hook.thisObject
            val gesture = Gesture(root, anchors) {
                activeControllers.remove(driver)
                for (anchor in anchors) byTile.remove(anchor.root)
            }
            gestures[key] = gesture
            for (anchor in anchors) byTile[anchor.root] = gesture
            activeControllers[driver] = gesture
            byFrame[root] = key
            gesture.update(currentTile, currentTile.width, currentTile.height)
            backgroundBounds.set(driver, null)
            hook.result = emptyMap<Any, Any>()
        }
        host.hook(tileController.gridMethod("squeezeOrStretch", int, int, int), before = true) { hook ->
            if (hook.thisObject in activeControllers) hook.result = null
        }
        host.hook(onSizeChanged) { hook ->
            val key = byFrame[resizeFrame.get(hook.thisObject)] ?: return@hook
            val gesture = gestures[key] ?: return@hook
            val view = current.get(key) as? View ?: return@hook
            gesture.update(view, hook.args[0] as Int, hook.args[1] as Int)
        }
        host.hook(helper.gridMethod("onTouchEvent", MotionEvent::class.java)) { hook ->
            val action = (hook.args[0] as MotionEvent).actionMasked
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                val gesture = gestures[hook.thisObject] ?: return@hook
                (current.get(hook.thisObject) as? View)?.let(gesture::show)
            }
        }
        host.hook(frame.gridMethod("onLayout", Boolean::class.javaPrimitiveType!!, int, int, int, int)) { hook ->
            val key = byFrame[hook.thisObject] ?: return@hook
            val view = current.get(key) as? View ?: return@hook
            gestures[key]?.show(view)
        }
        host.hook(helper.gridMethod("access\$onEnd", helper), before = true) { hook -> clear(hook.args[0]) }
        for (name in listOf("onRecycled", "onDetachedFromWindow")) {
            host.hook(frame.gridMethod(name), before = true) { hook -> byFrame[hook.thisObject]?.let(::clear) }
        }
        host.hook(frame.gridMethod("setEditMode", Boolean::class.javaPrimitiveType!!), before = true) { hook ->
            if (hook.args[0] == false) byFrame[hook.thisObject]?.let(::clear)
        }
        return { view, effect -> byTile[view]?.setLabelBlur(effect) }
    }

    @SuppressLint("DiscouragedApi")
    private fun findLabelView(tile: View, secondaryClickHost: Method, iconView: View): View? {
        fun hasVisibleText(view: View): Boolean {
            if (view === iconView || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
            if (view is TextView) return !view.text.isNullOrBlank()
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (hasVisibleText(view.getChildAt(i))) return true
                }
            }
            return false
        }
        fun valid(candidate: View?): View? = candidate?.takeIf {
            it !== tile && it !== iconView && it.visibility == View.VISIBLE &&
                it.width > 0 && it.height > 0 && isChildOf(it, tile) && hasVisibleText(it)
        }
        valid(runCatching { secondaryClickHost.invoke(tile) as? View }.getOrNull())?.let { return it }
        val resources = tile.resources
        val packages = listOf(tile.context.packageName, "com.android.systemui").distinct()
        for (name in listOf("label_container_two_x_two", "label_container")) {
            for (pkg in packages) {
                val resId = resources.getIdentifier(name, "id", pkg)
                if (resId != 0) valid(tile.findViewById(resId))?.let { return it }
            }
        }
        val texts = ArrayList<View>()
        fun collectTexts(view: View) {
            if (view === iconView || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return
            if (view is TextView) {
                if (!view.text.isNullOrBlank()) texts.add(view)
                return
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collectTexts(view.getChildAt(i))
            }
        }
        collectTexts(tile)
        if (texts.isEmpty()) return null
        if (texts.size == 1) return texts[0]
        fun ancestors(view: View): List<View> = generateSequence(view) { it.parent as? View }
            .takeWhile { it !== tile }.toList().asReversed()
        var common = ancestors(texts[0])
        for (i in 1 until texts.size) {
            val path = ancestors(texts[i])
            val limit = minOf(common.size, path.size)
            var matched = 0
            while (matched < limit && common[matched] === path[matched]) matched++
            common = common.subList(0, matched)
        }
        return common.lastOrNull()?.takeIf { it.width > 0 && it.height > 0 && !isChildOf(iconView, it) } ?: texts[0]
    }

    private class Element(val view: View, private val root: View) {
        private val originalX = view.translationX
        private val originalY = view.translationY
        private val scaleX = view.scaleX
        private val scaleY = view.scaleY
        val width = view.width * scaleX
        val height = view.height * scaleY
        val x = center(view, root, true, originalX, scaleX)
        val y = center(view, root, false, originalY, scaleY)
        val alpha = view.alpha
        val effectiveAlpha = if (alpha > .05f) alpha else 1f

        fun place(x: Float, y: Float, width: Float, height: Float) {
            if (view.width <= 0 || view.height <= 0) return
            view.scaleX = width / view.width
            view.scaleY = height / view.height
            view.translationX = x - center(view, root, true, 0f, view.scaleX)
            view.translationY = y - center(view, root, false, 0f, view.scaleY)
        }

        fun reset() {
            view.translationX = originalX
            view.translationY = originalY
            view.scaleX = scaleX
            view.scaleY = scaleY
            view.alpha = alpha
        }
    }

    private class Anchor(val root: View, glyph: View, backdrop: View?, title: View?, val size: Size) {
        val glyph = Element(glyph, root)
        val backdrop = backdrop?.let { Element(it, root) }
        val originalBackdrop = backdrop?.background
        val title = title?.let { Element(it, root) }
        val titleNode = title?.let { recordOpaque(it, "Flexible Grid tile label") }
        private val clipping = generateSequence(glyph.parent as? ViewGroup) { it.parent as? ViewGroup }
            .takeWhile { it !== root }
            .map { Clipping(it, it.clipChildren, it.clipToPadding) }
            .toList()

        fun begin(previewBackdrop: Drawable?) {
            if (originalBackdrop == null && backdrop != null) backdrop.view.background = previewBackdrop
            for (entry in clipping) {
                entry.group.clipChildren = false
                entry.group.clipToPadding = false
            }
        }

        fun reset(previewBackdrop: Drawable?) {
            glyph.reset()
            backdrop?.let {
                if (originalBackdrop == null && it.view.background === previewBackdrop) it.view.background = null
                it.reset()
            }
            title?.let { it.view.alpha = it.alpha }
            for ((group, children, padding) in clipping) {
                group.clipChildren = children
                group.clipToPadding = padding
            }
        }

        private data class Clipping(val group: ViewGroup, val children: Boolean, val padding: Boolean)
    }

    private class Gesture(val frame: View, private val anchors: List<Anchor>, private val onEnd: () -> Unit) : Drawable() {
        private var shown: Anchor? = null
        private var overlayAttached = false
        private val hasLabels = anchors.any { it.titleNode != null }
        private val backdropPreview = anchors.firstNotNullOfOrNull { anchor ->
            anchor.backdrop?.takeIf { anchor.originalBackdrop != null }?.let { BackdropPreview(it.view) }
        }
        private val widths = IntArray(anchors.size) { anchors[it].size.width }
        private val heights = IntArray(anchors.size) { anchors[it].size.height }
        private val weights = FloatArray(anchors.size)
        private val minWidth = widths.min()
        private val minHeight = heights.min()
        private val maxWidth = widths.max()
        private val maxHeight = heights.max()
        private var width = 0
        private var height = 0
        private var offsetX = 0f
        private var offsetY = 0f
        private val rtl = frame.layoutDirection == View.LAYOUT_DIRECTION_RTL
        private var titleStart = 0f
        private var titleY = 0f
        private var contentWidth = 0f
        private var contentHeight = 0f
        private var frameTime = 0L

        fun update(view: View, width: Int, height: Int) {
            this.width = width
            this.height = height
            val now = SystemClock.elapsedRealtimeNanos()
            val follow = if (frameTime == 0L) 1f else reflowFraction(now - frameTime, 58)
            frameTime = now
            contentWidth += (width - contentWidth) * follow
            contentHeight += (height - contentHeight) * follow
            shapeWeights(contentWidth.roundToInt(), contentHeight.roundToInt(), widths, heights,
                minWidth, minHeight, maxWidth, maxHeight, weights)
            show(view)
        }

        fun show(view: View) {
            var visual = shown
            if (visual?.root !== view) {
                for (i in anchors.indices) {
                    if (anchors[i].root === view) {
                        visual = anchors[i]
                        break
                    }
                }
            }
            if (visual == null || visual.root !== view) return
            if (shown !== visual) {
                shown?.reset(backdropPreview)
                shown = visual
                visual.begin(backdropPreview)
            }
            if (hasLabels && !overlayAttached) {
                // Attach to the resizing DeformationFrameLayout so the label is never clipped to the initial 1x1 bounds.
                frame.overlay.add(this)
                overlayAttached = true
            }
            offsetX = offsetInFrame(visual.root, frame, horizontal = true)
            offsetY = offsetInFrame(visual.root, frame, horizontal = false)
            var x = 0f
            var y = 0f
            var glyphWidth = 0f
            var glyphHeight = 0f
            var labelStart = 0f
            var labelY = 0f
            var labels = 0f
            var backdropAlpha = 0f
            var backdropWidth = 0f
            var backdropHeight = 0f
            for (i in anchors.indices) {
                val anchor = anchors[i]
                val weight = weights[i]
                x += anchor.glyph.x * weight
                y += anchor.glyph.y * weight
                glyphWidth += anchor.glyph.width * weight
                glyphHeight += anchor.glyph.height * weight
                val title = anchor.title
                if (title != null) {
                    labelStart += (title.x + if (rtl) title.width * .5f else -title.width * .5f) * weight
                    labelY += title.y * weight
                    labels += weight
                }
                val backdrop = anchor.backdrop
                if (backdrop != null) {
                    backdropWidth += backdrop.width * weight
                    backdropHeight += backdrop.height * weight
                    if (anchor.originalBackdrop != null) backdropAlpha += backdrop.alpha * weight
                }
            }
            visual.glyph.place(x, y, glyphWidth, glyphHeight)
            visual.backdrop?.let {
                it.place(x, y, backdropWidth, backdropHeight)
                it.view.alpha = backdropAlpha.coerceIn(0f, 1f)
            }
            if (hasLabels) visual.title?.view?.alpha = 0f
            if (labels > 0f) {
                titleStart = labelStart / labels
                titleY = labelY / labels
            }
            val left = offsetX.roundToInt()
            val top = offsetY.roundToInt()
            setBounds(left, top, left + width, top + height)
            invalidateSelf()
            frame.invalidate()
        }

        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipRect(bounds)
            for (i in anchors.indices) {
                val anchor = anchors[i]
                val node = anchor.titleNode ?: continue
                val title = anchor.title ?: continue
                val alpha = title.effectiveAlpha * weights[i]
                if (alpha <= 0f) continue
                val layer = canvas.save()
                canvas.translate(
                    offsetX + titleStart - if (rtl) node.width.toFloat() else 0f,
                    offsetY + minOf(titleY - node.height * .5f, height - node.height.toFloat()),
                )
                if (canvas.isHardwareAccelerated) {
                    node.setAlpha(alpha.coerceIn(0f, 1f))
                    canvas.drawRenderNode(node)
                } else {
                    val opacity = canvas.saveLayerAlpha(0f, 0f, node.width.toFloat(), node.height.toFloat(),
                        (alpha * 255f).toInt().coerceIn(0, 255))
                    title.view.draw(canvas)
                    canvas.restoreToCount(opacity)
                }
                canvas.restoreToCount(layer)
            }
            canvas.restoreToCount(saved)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        fun setLabelBlur(effect: RenderEffect?) {
            for (i in anchors.indices) anchors[i].titleNode?.setRenderEffect(effect)
            invalidateSelf()
            frame.invalidate()
        }

        private fun removeOverlay() {
            if (overlayAttached) {
                frame.overlay.remove(this)
                overlayAttached = false
            }
            shown?.reset(backdropPreview)
            shown = null
        }

        fun reset() {
            removeOverlay()
            for (anchor in anchors) anchor.titleNode?.discardDisplayList()
            backdropPreview?.recycle()
            onEnd()
        }
    }

    private class BackdropPreview(private val source: View) : Drawable() {
        private val node = record(source, "Flexible Grid icon background")

        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width().toFloat() / node.width, bounds.height().toFloat() / node.height)
            if (canvas.isHardwareAccelerated) canvas.drawRenderNode(node) else source.draw(canvas)
            canvas.restoreToCount(saved)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        fun recycle() = node.discardDisplayList()
    }

    private fun recordOpaque(view: View, label: String): RenderNode {
        val previousAlpha = view.alpha
        if (previousAlpha < .99f) view.alpha = 1f
        return try {
            record(view, label)
        } finally {
            if (previousAlpha < .99f) view.alpha = previousAlpha
        }
    }

    private fun record(view: View, label: String): RenderNode = RenderNode(label).apply {
        setPosition(0, 0, view.width, view.height)
        val canvas = beginRecording()
        try {
            view.draw(canvas)
        } finally {
            endRecording()
        }
    }

    private fun offsetInFrame(view: View, frame: View, horizontal: Boolean): Float {
        var offset = 0f
        var current: View? = view
        while (current != null && current !== frame) {
            val parent = current.parent as? View ?: break
            offset += if (horizontal) current.left - parent.scrollX + current.translationX
            else current.top - parent.scrollY + current.translationY
            current = parent
        }
        return if (current === frame) offset else 0f
    }

    internal fun shapeWeights(
        width: Int, height: Int, widths: IntArray, heights: IntArray,
        minWidth: Int, minHeight: Int, maxWidth: Int, maxHeight: Int, weights: FloatArray,
    ) {
        val widthRange = maxOf(1, maxWidth - minWidth)
        val heightRange = maxOf(1, maxHeight - minHeight)
        val x = (width.coerceIn(minWidth, maxWidth) - minWidth).toFloat() / widthRange
        val y = (height.coerceIn(minHeight, maxHeight) - minHeight).toFloat() / heightRange
        val horizontal = x * x * (3f - 2f * x)
        val vertical = y * y * (3f - 2f * y)
        var total = 0f
        var rectangular = true
        for (i in weights.indices) {
            val across = when (widths[i]) {
                minWidth -> 1f - horizontal
                maxWidth -> horizontal
                else -> {
                    rectangular = false
                    0f
                }
            }
            val down = when (heights[i]) {
                minHeight -> 1f - vertical
                maxHeight -> vertical
                else -> {
                    rectangular = false
                    0f
                }
            }
            weights[i] = across * down
            total += weights[i]
        }
        if (rectangular && total >= 1f) return

        // A shape can be unavailable when its cells are occupied. Distribute its weight continuously.
        val remaining = if (rectangular) 1f - total else 1f
        var proximity = 0f
        for (i in weights.indices) {
            proximity += shapeProximity(x, y, widths[i], heights[i], minWidth, minHeight, widthRange, heightRange)
        }
        for (i in weights.indices) {
            val share = shapeProximity(x, y, widths[i], heights[i], minWidth, minHeight, widthRange, heightRange)
            weights[i] = (if (rectangular) weights[i] else 0f) + remaining * (share / proximity)
        }
    }

    internal fun reflowFraction(elapsedNanos: Long, responseMs: Int): Float =
        (1.0 - exp(-elapsedNanos.coerceAtLeast(0) / (responseMs * 1_000_000.0))).toFloat()

    private fun shapeProximity(
        x: Float, y: Float, width: Int, height: Int, minWidth: Int, minHeight: Int, widthRange: Int, heightRange: Int,
    ): Float {
        val dx = x - (width - minWidth).toFloat() / widthRange
        val dy = y - (height - minHeight).toFloat() / heightRange
        return 1f / (dx * dx + dy * dy).coerceAtLeast(.000001f)
    }

    private fun center(view: View, tile: View, horizontal: Boolean, translation: Float, scale: Float): Float {
        val half = (if (horizontal) view.width else view.height) * .5f
        val pivot = if (horizontal) view.pivotX else view.pivotY
        var position = pivot + (half - pivot) * scale + translation
        var element = view
        while (element !== tile) {
            val parent = element.parent as? View ?: break
            position += if (horizontal) element.left - parent.scrollX else element.top - parent.scrollY
            if (parent !== tile) position += if (horizontal) parent.translationX else parent.translationY
            element = parent
        }
        return position
    }

    private fun isChildOf(view: View, root: View): Boolean =
        generateSequence(view.parent) { it.parent }.any { it === root }
}
