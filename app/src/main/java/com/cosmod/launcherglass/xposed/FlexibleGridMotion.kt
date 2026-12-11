package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal object FlexibleGridMotion {
    private val effects = arrayOfNulls<RenderEffect>(41)

    fun install(
        host: FlexibleGrid.Host,
        frame: Class<*>,
        blurTitle: (View, RenderEffect?) -> Unit = { _, _ -> },
        usesLauncherMotion: (View) -> Boolean = { false },
        hasRestrictedFootprints: (View) -> Boolean = { false },
        visitExtraLayers: (View, (View) -> Unit) -> Unit,
    ): (Any) -> Size? {
        installResizeMarker(host, frame)
        installSquarePlaceholders(host)
        val int = Int::class.javaPrimitiveType!!
        val float = Float::class.javaPrimitiveType!!
        val helper = host.edit("view.animation.deform.DragResizeHelper")
        val drive = helper.gridMethod("getSpringDragHelper")
        val spring = drive.returnType
        val getTarget = spring.gridMethod("getAttachPosition")
        val pointType = getTarget.returnType
        val point = pointType.getDeclaredConstructor(float, float).apply { isAccessible = true }
        val setDragResponse = spring.gridMethod("setDragResponse", float)
        val setDragBounce = spring.gridMethod("setDragBounce", float)
        val setAttachResponse = spring.gridMethod("setAttachResponse", float)
        val setAttachBounce = spring.gridMethod("setAttachBounce", float)
        val dragTo = spring.gridMethod("dragTo", float, float, Boolean::class.javaPrimitiveType!!)
        val downX = spring.getDeclaredField("mDownX").apply { isAccessible = true }
        val downY = spring.getDeclaredField("mDownY").apply { isAccessible = true }
        val deltaX = spring.getDeclaredField("mDeltaX").apply { isAccessible = true }
        val deltaY = spring.getDeclaredField("mDeltaY").apply { isAccessible = true }
        val passedSlop = spring.getDeclaredField("mDeltaSatisfy").apply { isAccessible = true }
        val slop = spring.getDeclaredField("mTransformDistance").apply { isAccessible = true }
        val springX = spring.getDeclaredField("mSpringX").apply { isAccessible = true }
        val springY = spring.getDeclaredField("mSpringY").apply { isAccessible = true }
        val setResponse = springX.type.gridMethod("setResponse", float)
        host.avoidInlining(spring.gridMethod("springDrag", MotionEvent::class.java))
        val axisX = spring.getDeclaredField("mAnimX").apply { isAccessible = true }
        val axisY = spring.getDeclaredField("mAnimY").apply { isAccessible = true }
        val skipToEnd = axisX.type.gridMethod("skipToEnd")
        val springRunning = axisX.type.superclass!!.getDeclaredField("mRunning").apply { isAccessible = true }
        val cell = helper.getDeclaredField("cellHostView").apply { isAccessible = true }
        val inner = helper.getDeclaredField("currHostView").apply { isAccessible = true }
        val sizes = helper.getDeclaredField("validSizeMap").apply { isAccessible = true }
        val getSize = frame.gridMethod("getCurrRealSize")
        val outerLabel = frame.gridMethod("getLabelView")
        val onStart = helper.gridMethod("onActionDown", MotionEvent::class.java, ViewGroup::class.java,
            host.type("kotlin.jvm.functions.Function0"))
        val onTouch = helper.gridMethod("onTouchEvent", MotionEvent::class.java)
        host.avoidInlining(onTouch)
        val pressListener = host.edit("view.deformation.DeformationFrameLayout\$PressDragBarTouchListener")
        val pressTouch = pressListener.gridMethod("onTouch", View::class.java, MotionEvent::class.java)
        val pressFrame = pressListener.getDeclaredField("this\$0").apply { isAccessible = true }
        host.avoidInlining(pressTouch)
        val sessions = IdentityHashMap<Any, Gesture>()
        val drivers = IdentityHashMap<Any, Gesture>()
        val viewSessions = IdentityHashMap<View, Gesture>()
        val releases = IdentityHashMap<View, Gesture>()
        var pressedGesture: Gesture? = null
        var endingPress: Gesture? = null
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val onSizeChanged = resizeCallback.gridMethod("onSizeChanged", int, int)
        val callbackFrame = resizeCallback.getDeclaredField("this\$0").apply { isAccessible = true }
        val pressing = frame.getDeclaredField("isDragBarBePressing").apply { isAccessible = true }
        val setPressing = frame.gridMethod("setDragBarBePressing", Boolean::class.javaPrimitiveType!!)
        val holder = host.edit("view.viewholder.BaseEditableViewHolder")
        val intent = host.edit("viewmodel.TileEditIntent")
        val deform = host.edit("viewmodel.TileEditIntent\$DeformTileIntent")
        val preview = ThreadLocal<Boolean>()
        host.avoidInlining(onSizeChanged)
        host.hook(onSizeChanged, before = true) { hook ->
            val root = callbackFrame.get(hook.thisObject) as View
            val gesture = viewSessions[root] ?: return@hook
            if (!gesture.commitOnRelease || !pressing.getBoolean(root)) return@hook
            hook.setObjectExtra("cpiGridPreview", true)
            preview.set(true)
        }
        host.cleanup(onSizeChanged) { hook ->
            if (hook.getObjectExtra("cpiGridPreview") == true) preview.remove()
        }
        host.hook(holder.gridMethod("sendIntent", intent), before = true) { hook ->
            if (preview.get() == true && deform.isInstance(hook.args[0])) hook.result = null
        }

        fun forget(gesture: Gesture) {
            if (pressedGesture === gesture) pressedGesture = null
            if (viewSessions[gesture.frame] === gesture) viewSessions.remove(gesture.frame)
            if (sessions[gesture.helper] === gesture) sessions.remove(gesture.helper)
            if (drivers[gesture.driver] === gesture) drivers.remove(gesture.driver)
            releases.remove(gesture.frame)?.clearEffects()
            gesture.clearEffects()
        }

        fun releasePress(gesture: Gesture, event: MotionEvent) {
            gesture.released = true
            gesture.cancel = event.actionMasked != MotionEvent.ACTION_UP
            if (pressedGesture === gesture) pressedGesture = null
            endingPress = gesture
            try {
                try {
                    setPressing.invoke(gesture.frame, false)
                } finally {
                    onTouch.invoke(gesture.helper, event)
                }
            } finally {
                endingPress = null
                if (gesture.clearAfterRelease) forget(gesture)
            }
        }

        fun cancelPress(gesture: Gesture) {
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                releasePress(gesture, cancel)
            } finally {
                cancel.recycle()
            }
        }

        fun clear(view: View) {
            val gesture = viewSessions[view]
            if (gesture != null) {
                if (endingPress === gesture) {
                    gesture.clearAfterRelease = true
                    gesture.cancel = true
                    return
                }
                try {
                    if (!gesture.released && pressing.getBoolean(view)) cancelPress(gesture)
                } finally {
                    forget(gesture)
                }
            } else if (pressing.getBoolean(view)) {
                setPressing.invoke(view, false)
            }
            releases.remove(view)?.clearEffects()
        }

        val window = host.type("com.android.systemui.shade.NotificationShadeWindowView")
        val dispatch = window.gridMethod("dispatchTouchEvent", MotionEvent::class.java)
        var dispatchingMove: Gesture? = null
        host.hook(dispatch, before = true) { hook ->
            val action = (hook.args[0] as MotionEvent).actionMasked
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                pressedGesture?.takeIf { pressing.getBoolean(it.frame) }?.let(::cancelPress)
            } else if (action == MotionEvent.ACTION_MOVE) {
                hook.setObjectExtra("cpiGridMove", dispatchingMove)
                dispatchingMove = pressedGesture
            }
        }
        host.cleanup(dispatch) { hook ->
            if ((hook.args[0] as MotionEvent).actionMasked == MotionEvent.ACTION_MOVE) {
                dispatchingMove = hook.getObjectExtra("cpiGridMove") as? Gesture
            }
        }
        host.hook(pressTouch, before = true) { hook ->
            val gesture = pressedGesture ?: return@hook
            if (pressFrame.get(hook.thisObject) !== gesture.frame) return@hook
            val event = hook.args[1] as MotionEvent
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                // A parent can cancel its child target while intercepting a MOVE. Finish on the window's real terminal event.
                if (event.actionMasked != MotionEvent.ACTION_CANCEL || dispatchingMove !== gesture) releasePress(gesture, event)
                hook.result = true
            }
        }
        host.hook(dispatch) { hook ->
            val gesture = pressedGesture ?: return@hook
            if (!pressing.getBoolean(gesture.frame)) return@hook
            val event = hook.args[0] as MotionEvent
            if (gesture.lastTouchTime == event.eventTime && gesture.lastTouchAction == event.actionMasked) return@hook
            // Let the shade dispatch normally first. Keep the handle as a fallback if the pager or a relayout took the event.
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    onTouch.invoke(gesture.helper, event)
                    hook.result = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releasePress(gesture, event)
            }
        }

        host.hook(onStart, before = true) { hook ->
            val root = cell.get(hook.thisObject) as View
            releases.remove(root)?.clearEffects()
            val animator = drive.invoke(hook.thisObject)
            val animate = host.motion.animationsEnabled
            val launcher = animate && usesLauncherMotion(hook.args[1] as View)
            setDragResponse.invoke(animator, if (launcher || !animate) .10f else .075f)
            setDragBounce.invoke(animator, if (launcher) .20f else if (animate) .12f else 0f)
            setAttachResponse.invoke(animator, if (launcher) .43f else if (animate) .20f else .10f)
            setAttachBounce.invoke(animator, if (launcher) .27f else if (animate) .14f else 0f)
        }
        host.hook(onStart) { hook ->
            if (hook.result != true) return@hook
            val root = cell.get(hook.thisObject) as View
            val previous = viewSessions[root]
            if (previous != null && (!previous.released || previous.resize == null)) return@hook
            val view = hook.args[1] as View
            val candidates = sizes.get(hook.thisObject) as Map<*, *>
            val valid = candidates.values.filterIsInstance<Size>()
            if (valid.isEmpty()) return@hook
            val starting = candidates[getSize.invoke(root)] as? Size
                ?: valid.minBy { distance(it, view.width, view.height) }
            val driver = drive.invoke(hook.thisObject) ?: return@hook
            val preferences = host.motion
            val launcher = usesLauncherMotion(view)
            val down = hook.args[0] as MotionEvent
            val resize = if (preferences.animationsEnabled && launcher && valid.size > 1) {
                ResizePreview(starting, valid, view.width, view.height, down.rawX, down.rawY)
            } else null
            if (previous != null) {
                sessions.remove(previous.helper)
                drivers.remove(previous.driver)
                previous.clearEffects()
            }
            val gesture = Gesture(root, hook.thisObject, driver, starting, valid, preferences, blurTitle, resize,
                launcher || hasRestrictedFootprints(view)) { content, add ->
                add(outerLabel.invoke(root) as View)
                id(root, "label_container").takeIf { it != 0 }?.let { content.findViewById<View>(it)?.let(add) }
                id(root, "label_container_two_x_two").takeIf { it != 0 }?.let { content.findViewById<View>(it)?.let(add) }
                visitExtraLayers(content, add)
            }
            sessions[hook.thisObject] = gesture
            drivers[driver] = gesture
            viewSessions[root] = gesture
            pressedGesture = gesture
        }
        host.hook(onTouch, before = true) { hook ->
            val gesture = sessions[hook.thisObject] ?: return@hook
            val event = hook.args[0] as MotionEvent
            val action = event.actionMasked
            gesture.lastTouchTime = event.eventTime
            gesture.lastTouchAction = action
            if (!gesture.cancel && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                gesture.resize?.updatePointer(event.rawX, event.rawY, slop.getFloat(gesture.driver))
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                gesture.released = true
                gesture.cancel = gesture.cancel || action == MotionEvent.ACTION_CANCEL
                if (pressedGesture === gesture) pressedGesture = null
            }
        }
        host.hook(getTarget, before = true) { hook ->
            val gesture = drivers[hook.thisObject] ?: return@hook
            val size = if (gesture.cancel) gesture.start else gesture.resize?.takeIf { it.receivedMovement }?.target ?: return@hook
            hook.result = point.newInstance(size.width.toFloat(), size.height.toFloat())
        }
        host.hook(getTarget) { hook ->
            val gesture = drivers[hook.thisObject] ?: return@hook
            if (gesture.released && hook.result == null) {
                hook.result = point.newInstance(gesture.start.width.toFloat(), gesture.start.height.toFloat())
            }
        }
        host.hook(dragTo, before = true) { hook ->
            val gesture = drivers[hook.thisObject] ?: return@hook
            val resize = gesture.resize ?: return@hook
            if (hook.args[2] == true || gesture.released || !resize.receivedMovement) return@hook
            val x = downX.getFloat(gesture.driver)
            val y = downY.getFloat(gesture.driver)
            val dx = (hook.args[0] as Float) - x
            val dy = (hook.args[1] as Float) - y
            if (!passedSlop.getBoolean(gesture.driver) && maxOf(abs(dx), abs(dy)) >= slop.getFloat(gesture.driver)) {
                passedSlop.setBoolean(gesture.driver, true)
            }
            val shapeSpring = resize.target != gesture.start || resize.outsideElasticRange
            if (shapeSpring != resize.usingShapeSpring) {
                val response = if (shapeSpring) .43f else .10f
                setResponse.invoke(springX.get(gesture.driver), response)
                setResponse.invoke(springY.get(gesture.driver), response)
                resize.usingShapeSpring = shapeSpring
            }
            // COUI adds its own pointer offset, including when a new drag interrupts settling.
            val atStart = resize.target == gesture.start
            hook.args[0] = resize.target.width + (if (atStart) resize.elasticX else 0f) - deltaX.getFloat(gesture.driver)
            hook.args[1] = resize.target.height + (if (atStart) resize.elasticY else 0f) - deltaY.getFloat(gesture.driver)
        }
        host.hook(onTouch) { hook ->
            val gesture = sessions[hook.thisObject] ?: return@hook
            if (gesture.released) (inner.get(gesture.helper) as? View)?.let(gesture::handoff)
            if (gesture.released && !host.motion.animationsEnabled) {
                val x = axisX.get(gesture.driver)
                val y = axisY.get(gesture.driver)
                if (springRunning.getBoolean(x)) skipToEnd.invoke(x)
                if (springRunning.getBoolean(y)) skipToEnd.invoke(y)
            }
        }
        host.hook(helper.gridMethod("access\$onSizeChange", helper, int, int)) { hook ->
            val gesture = sessions[hook.args[0]] ?: return@hook
            val view = inner.get(gesture.helper) as? View ?: return@hook
            gesture.update(view, hook.args[1] as Int, hook.args[2] as Int)
        }
        host.hook(helper.gridMethod("access\$onEnd", helper)) { hook ->
            val gesture = sessions.remove(hook.args[0]) ?: return@hook
            drivers.remove(gesture.driver)
            viewSessions.remove(gesture.frame)
            if (pressedGesture === gesture) pressedGesture = null
            val content = inner.get(gesture.helper) as? View
            if (gesture.cancel || content == null || !gesture.frame.isAttachedToWindow) {
                gesture.clearEffects()
            } else {
                releases[gesture.frame] = gesture
                gesture.release(content) { releases.remove(gesture.frame) }
            }
        }
        for (method in listOf("onRecycled", "onDetachedFromWindow")) {
            host.hook(frame.gridMethod(method), before = true) { hook -> clear(hook.thisObject as View) }
        }
        host.hook(frame.gridMethod("setEditMode", Boolean::class.javaPrimitiveType!!), before = true) { hook ->
            if (hook.args[0] == false) clear(hook.thisObject as View)
        }
        return { sessions[it]?.resize?.takeIf { preview -> preview.receivedMovement }?.target }
    }

    private fun installResizeMarker(host: FlexibleGrid.Host, frame: Class<*>) {
        val stroke = host.edit("view.deformation.StrokeDrawable")
        host.hook(stroke.gridMethod("setStrokeWidth", Float::class.javaPrimitiveType!!), before = true) { hook ->
            val owner = (hook.thisObject as Drawable).callback as? View ?: return@hook
            if (frame.isInstance(owner)) {
                hook.args[0] = minOf(hook.args[0] as Float, 1.15f * owner.resources.displayMetrics.density)
            }
        }
        host.hook(stroke.gridMethod("setAlpha", Int::class.javaPrimitiveType!!), before = true) { hook ->
            if (frame.isInstance((hook.thisObject as Drawable).callback)) {
                hook.args[0] = minOf(hook.args[0] as Int, 70)
            }
        }
        val marker = host.edit("view.deformation.DragBarView")
        val radius = marker.gridMethod("getRadius")
        val overhang = marker.gridMethod("getStrokeExtraWidth")
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        host.hook(marker.gridMethod("onDraw", Canvas::class.java), before = true) { hook ->
            val view = hook.thisObject as View
            if (!frame.isInstance(view.parent)) return@hook
            val extra = overhang.invoke(view) as Float
            val right = view.width - extra
            val bottom = view.height - extra
            if (extra <= 0f || right <= 0f || bottom <= 0f) return@hook
            val density = view.resources.displayMetrics.density
            val corner = (radius.invoke(view) as Float).coerceIn(0f, minOf(right, bottom) * .5f)
            if (corner <= 0f) return@hook
            val sweep = (32f * density * (180f / PI.toFloat()) / corner).coerceAtMost(90f)
            paint.strokeWidth = minOf(7f * density, 2f * extra)
            (hook.args[0] as Canvas).drawArc(right - corner * 2f, bottom - corner * 2f, right, bottom,
                (90f - sweep) * .5f, sweep, false, paint)
            hook.result = null
        }
    }

    private fun installSquarePlaceholders(host: FlexibleGrid.Host) {
        val layer = host.edit("view.drawable.EmptyPlaceHolderProxy\$PlaceHolderLayerDrawable")
        val layers = layer.gridMethod("getLayers")
        val context = layer.getDeclaredField("context").apply { isAccessible = true }
        val lowGaussianColor = host.type("com.oplus.systemui.qs.base.util.QsColorUtil")
            .gridMethod("isLowGaussianLevelColor", Context::class.java, Boolean::class.javaPrimitiveType!!)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        var dashUnit = 0f
        var dash: DashPathEffect? = null
        host.hook(layer.gridMethod("draw", Canvas::class.java), before = true) { hook ->
            val drawable = hook.thisObject as Drawable
            val bounds = drawable.bounds
            val side = bounds.height()
            if (side <= 0 || bounds.width() != side) return@hook
            val parts = layers.invoke(drawable) as Array<*>
            val backdrop = parts.getOrNull(0) as? Drawable ?: return@hook
            val foreground = parts.getOrNull(1) as? Drawable ?: return@hook
            val lowGaussian = lowGaussianColor.invoke(null, context.get(drawable), true) == true
            val canvas = hook.args[0] as Canvas
            val unit = side / 62f
            val alpha = drawable.alpha
            if (alpha == 0) {
                hook.result = null
                return@hook
            }
            val saved = if (alpha == 255) -1 else canvas.saveLayerAlpha(null, alpha)
            try {
                backdrop.draw(canvas)
                paint.color = if (lowGaussian) Color.BLACK else Color.WHITE
                if (dashUnit != unit) {
                    dashUnit = unit
                    dash = DashPathEffect(floatArrayOf(3.8f * unit, 3.8f * unit), 0f)
                }
                paint.strokeWidth = 2f * unit
                paint.strokeCap = Paint.Cap.BUTT
                paint.pathEffect = dash
                paint.alpha = ((if (lowGaussian) .26f else .30f) * foreground.alpha).roundToInt()
                val corner = 18f * unit
                canvas.drawRoundRect(bounds.left + unit, bounds.top + unit, bounds.right - unit, bounds.bottom - unit,
                    corner, corner, paint)
                paint.pathEffect = null
                paint.strokeCap = Paint.Cap.ROUND
                paint.alpha = ((if (lowGaussian) .26f else .54f) * foreground.alpha).roundToInt()
                val x = bounds.exactCenterX()
                val y = bounds.exactCenterY()
                val arm = 7.8f * unit
                canvas.drawLine(x - arm, y, x + arm, y, paint)
                canvas.drawLine(x, y - arm, x, y + arm, paint)
            } finally {
                if (saved != -1) canvas.restoreToCount(saved)
            }
            hook.result = null
        }
    }

    private class Gesture(
        val frame: View,
        val helper: Any,
        val driver: Any,
        val start: Size,
        private val sizes: List<Size>,
        private val motion: FlexibleGrid.Motion,
        private val blurTitle: (View, RenderEffect?) -> Unit,
        val resize: ResizePreview?,
        private val deferCommit: Boolean,
        private val collect: (View, (View) -> Unit) -> Unit,
    ) {
        private val changedViews = ArrayList<View>(5)
        private var content: View? = null
        private var previousSize = start
        private var strength = 0f
        private var bucket = 0
        private var recovery: SpringAnimation? = null
        var released = false
        var cancel = false
        var clearAfterRelease = false
        var lastTouchTime = -1L
        var lastTouchAction = -1
        val commitOnRelease get() = deferCommit && (resize == null || resize.receivedMovement)

        private val mayBlur = motion.animationsEnabled && motion.blurStrength > 0 && frame.isHardwareAccelerated
        private val density = frame.resources.displayMetrics.density

        fun update(view: View, width: Int, height: Int) {
            resize?.onFrame(width, height)
            if (!released && motion.haptics) {
                var nearest = resize?.target ?: previousSize
                if (resize == null) {
                    var best = distance(nearest, width, height)
                    for (size in sizes) {
                        val candidate = distance(size, width, height)
                        if (candidate < best) {
                            best = candidate
                            nearest = size
                        }
                    }
                }
                if (nearest != previousSize) {
                    previousSize = nearest
                    val tick = if (android.os.Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
                        else HapticFeedbackConstants.CLOCK_TICK
                    frame.performHapticFeedback(tick)
                }
            }
            if (!mayBlur) return
            val delta = sizes.minOf { maxOf(abs(it.width - width), abs(it.height - height)) }
            strength = ((delta - 2f * density) / (9f * density)).coerceIn(0f, 1f)
            handoff(view)
        }

        fun handoff(view: View) {
            if (!mayBlur) return
            useLayers(view)
            updateEffect(strength)
        }

        fun release(view: View, onEnd: () -> Unit) {
            if (!mayBlur || strength == 0f) {
                clearEffects()
                onEnd()
                return
            }
            useLayers(view)
            updateEffect(strength)
            recovery = SpringAnimation(FloatValueHolder(strength)).apply {
                spring = SpringForce(0f).setStiffness(360f).setDampingRatio(1f)
                setMinimumVisibleChange(1f / 256f)
                addUpdateListener { _, value, _ -> updateEffect(value) }
                addEndListener { _, _, _, _ ->
                    recovery = null
                    dropLayers()
                    onEnd()
                }
                start()
            }
        }

        fun clearEffects() {
            recovery?.cancel()
            recovery = null
            dropLayers()
        }

        private fun useLayers(view: View) {
            if (view === content) return
            dropLayers()
            content = view
            collect(view) { if (!changedViews.contains(it) && it.visibility == View.VISIBLE) changedViews.add(it) }
        }

        private fun updateEffect(progress: Float) {
            val next = (progress.coerceIn(0f, 1f) * motion.blurStrength * .4f).roundToInt()
            if (next == bucket) return
            val effect = if (next == 0) null else effects[next] ?: RenderEffect.createBlurEffect(
                next * .5f, next * .5f, Shader.TileMode.DECAL,
            ).also { effects[next] = it }
            for (layer in changedViews) layer.setRenderEffect(effect)
            content?.let { blurTitle(it, effect) }
            bucket = next
        }

        private fun dropLayers() {
            if (bucket != 0) {
                for (layer in changedViews) layer.setRenderEffect(null)
                content?.let { blurTitle(it, null) }
            }
            changedViews.clear()
            content = null
            bucket = 0
        }
    }

    private class ResizePreview(
        private val start: Size,
        private val sizes: List<Size>,
        width: Int,
        height: Int,
        private val downX: Float,
        private val downY: Float,
    ) {
        private val minWidth = sizes.minOf { it.width }
        private val maxWidth = sizes.maxOf { it.width }
        private val minHeight = sizes.minOf { it.height }
        private val maxHeight = sizes.maxOf { it.height }
        private val widthStep = smallestStep(sizes.map { it.width })
        private val heightStep = smallestStep(sizes.map { it.height })
        private val span = (widthStep + heightStep).toFloat() /
            ((if (widthStep > 0) 1 else 0) + (if (heightStep > 0) 1 else 0)).coerceAtLeast(1)
        private var origin = start
        private var axes = 0
        var target = start
            private set
        private val elasticLimit = span * .1f
        private var width = width
        private var height = height
        var usingShapeSpring = false
        var receivedMovement = false
            private set
        var elasticX = 0f
            private set
        var elasticY = 0f
            private set
        val outsideElasticRange get() =
            abs(width - start.width) > elasticLimit + 1f || abs(height - start.height) > elasticLimit + 1f

        fun onFrame(width: Int, height: Int) {
            this.width = width
            this.height = height
        }

        fun updatePointer(rawX: Float, rawY: Float, slop: Float) {
            val dx = rawX - downX
            val dy = rawY - downY
            if (!receivedMovement && maxOf(abs(dx), abs(dy)) < slop) return
            receivedMovement = true
            val fingerWidth = (start.width + dx).coerceIn(minWidth.toFloat(), maxWidth.toFloat())
            val fingerHeight = (start.height + dy).coerceIn(minHeight.toFloat(), maxHeight.toFloat())
            if (target != origin && isNearPreview(fingerWidth - target.width, fingerHeight - target.height, span)) {
                origin = target
                axes = 0
            }
            val x = fingerWidth - origin.width
            val y = fingerHeight - origin.height
            axes = resizeAxes(x, y, span, axes)
            val wantedWidth = if (axes and HORIZONTAL == 0) origin.width.toFloat()
                else (fingerWidth + if (x < 0f) -.5f else .5f)
            val wantedHeight = if (axes and VERTICAL == 0) origin.height.toFloat()
                else (fingerHeight + if (y < 0f) -.5f else .5f)
            var best = Float.POSITIVE_INFINITY
            var next = target
            for (i in sizes.indices) {
                val size = sizes[i]
                if (axes and HORIZONTAL == 0 && size.width != origin.width ||
                    axes and VERTICAL == 0 && size.height != origin.height) continue
                val distanceX = size.width - wantedWidth
                val distanceY = size.height - wantedHeight
                val score = distanceX * distanceX + distanceY * distanceY
                if (score >= best) continue
                best = score
                next = size
            }
            if (next != target && (axes == 0 || winsResizeTarget(
                    target.width - wantedWidth, target.height - wantedHeight, best, span))) target = next
            elasticX = (dx * .15f).coerceIn(-elasticLimit, elasticLimit)
            elasticY = (dy * .15f).coerceIn(-elasticLimit, elasticLimit)
        }
    }

    private fun smallestStep(values: List<Int>): Int =
        values.distinct().sorted().zipWithNext { a, b -> b - a }.minOrNull() ?: 0

    internal fun isNearPreview(x: Float, y: Float, span: Float) = hypot(x, y) < span * .4f

    internal fun winsResizeTarget(oldX: Float, oldY: Float, newScore: Float, span: Float): Boolean =
        oldX * oldX + oldY * oldY - newScore > span * span * .08f

    internal fun resizeAxes(x: Float, y: Float, span: Float, previous: Int = 0): Int {
        if (hypot(x, y) <= span * (if (previous == 0) .5f else .44f)) return 0
        // The launcher separates horizontal, diagonal and vertical drags at 22.5 degrees.
        val horizontal = abs(x) * .41421356f - abs(y)
        val vertical = abs(y) * .41421356f - abs(x)
        val margin = span * .04f
        return when {
            previous == HORIZONTAL && horizontal >= -margin -> HORIZONTAL
            previous == VERTICAL && vertical >= -margin -> VERTICAL
            previous == (HORIZONTAL or VERTICAL) && maxOf(horizontal, vertical) < margin -> previous
            horizontal >= 0f -> HORIZONTAL
            vertical >= 0f -> VERTICAL
            else -> HORIZONTAL or VERTICAL
        }
    }

    internal const val HORIZONTAL = 1
    internal const val VERTICAL = 2

    private fun distance(size: Size, width: Int, height: Int): Long {
        val x = size.width.toLong() - width
        val y = size.height.toLong() - height
        return x * x + y * y
    }

    @SuppressLint("DiscouragedApi")
    private fun id(view: View, name: String) = view.resources.getIdentifier(name, "id", view.context.packageName)
}
