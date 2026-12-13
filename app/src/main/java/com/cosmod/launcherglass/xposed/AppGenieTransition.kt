package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import android.view.View
import com.cosmod.launcherglass.util.AppGenieTrajectory
import com.cosmod.launcherglass.util.Ba31kGenieMotion
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.hypot
import kotlin.math.min

/** Shapes the app surface on the native ColorOS transition timeline. */
internal object AppGenieTransition {
    private var attempted = false
    private var installed = false
    private data class Source(val x: Float, val y: Float, val width: Float, val height: Float)
    private data class Frame(
        val native: Matrix, val crop: Rect, val screen: RectF, val leash: SurfaceControl, val transaction: Any,
        val record: Any?, val minimized: Double, val iconLeft: Double,
        val iconWidth: Double, val row: Double,
        val opening: Boolean, val time: Long,
        val droplet: Float, val swipe: Boolean,
        val config: Ba31kAppTransitions.Config,
        var radiusTarget: Any? = null, var replayMatrix: FloatArray? = null
    )
    private val warped = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<SurfaceControl, Boolean>()))
    private val frame = ThreadLocal<Frame>()
    private val pendingSource = ThreadLocal<Source>()
    private val sources = Collections.synchronizedMap(WeakHashMap<Any, Source>())
    private val paths = Collections.synchronizedMap(WeakHashMap<Any, AppGenieTrajectory>())
    private val widgetTransition = ThreadLocal<Boolean>()
    private val iconSource = ThreadLocal<Source>()
    private val widgetHelpers = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Any, Boolean>()))
    private val animationDirection = ThreadLocal<Boolean>()
    private val scratch = ThreadLocal.withInitial { FloatArray(16) }
    private val identity = FloatArray(16).apply {
        this[0] = 1f
        this[5] = 1f
        this[10] = 1f
        this[15] = 1f
    }
    private var speedInstalled = false
    private var cornersInstalled = false
    private var trajectoryInstalled = false
    private var launcherContract = "unresolved"
    private var legacyCompatible = false
    private var layers: GenieTransitionLayers? = null
    private val openingTypes = setOf("LAUNCH_FROM_HOME", "PRE_START3_LAUNCH",
        "LAUNCH_FROM_RECENTS", "SWIPE_BREAK_LAUNCH")
    private val closingTypes = setOf("REMOTE_CLOSE_TO_HOME", "PREDICTIVE_BACK_TO_HOME",
        "SWIPE_TO_HOME", "SWIPE_TO_CLIENT_HOME")

    private fun active() = Ba31kAppTransitions.config != null

    fun diagnostics() = "iOS motion enabled=${active()}, installed=$installed, colorOs16=$legacyCompatible, speed=$speedInstalled, corners=$cornersInstalled, trajectory=$trajectoryInstalled, icon=" + (layers?.supportsIconProjection() == true) + ", iconFrames=${layers?.projectedFrames() ?: 0}, replay=" + (layers?.replayInstalled == true) + ", contract=$launcherContract"

    fun usesNativeTransitionBlur(): Boolean {
        val config = Ba31kAppTransitions.config ?: return false
        return PrefsHelper.enabled && (installed || legacyCompatible) &&
            (config.opening || config.closing) && ValueAnimator.areAnimatorsEnabled()
    }

    private fun usesProjectedIcon() = usesNativeTransitionBlur() &&
        layers?.supportsIconProjection() == true && Ba31kAppTransitions.config?.projectsWindow == true

    fun install(loader: ClassLoader) {
        if (attempted) return
        attempted = true
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        try {
            val (helper,contract) = GenieLauncherContract.window(loader)
            val params = contract.params
            val target = contract.target
            val transaction = contract.surface.transaction
            val builder = contract.surface.builder
            val record = contract.record
            val transform = contract.transform
            val matrix = helper.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Matrix::class.java
            }.apply { isAccessible = true }
            val crop = helper.getDeclaredField("c").apply { isAccessible = true }
            check(crop.type == Rect::class.java)
            val type = helper.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type.isEnum
            }.apply { isAccessible = true }
            val fullBounds = helper.declaredMethods.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.parameterCount == 0 &&
                    it.returnType == Rect::class.java
            }.apply { isAccessible = true }
            val rotating = GenieLauncherContract.rotation(contract)
            val targetLeash = target.getDeclaredField("d").apply { isAccessible = true }
            check(targetLeash.type == SurfaceControl::class.java)
            val canTransform = helper.declaredMethods.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, target)) &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.apply { isAccessible = true }
            val setMatrix = contract.surface.matrix
            val setPerspective = contract.surface.perspective
            val surface = builder.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == SurfaceControl::class.java
            }.apply { isAccessible = true }
            launcherContract = "${transaction.name} -> ${builder.name}, target=${target.name}, record=${record.name}"
            val transitionLayers = GenieTransitionLayers(setPerspective, identity)
            layers = transitionLayers
            trajectoryInstalled = bindFeature("trajectory", hooks) { installFrameScope(loader, hooks) }
            bindFeature("icon frame pipeline", hooks) {
                for (pipeline in GenieLauncherContract.pipelines(loader, params)) {
                    hooks += XposedBridge.hookMethod(pipeline, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) { transitionLayers.beginFrame() }
                        override fun afterHookedMethod(p: MethodHookParam) { transitionLayers.endFrame() }
                    })
                }
                true
            }

            val sourceMethods = setOf("startAppLaunchWindowAnim", "startAppCloseWindowAnim")
            for (name in listOf("OplusLauncherAppTransitionHelper", "OplusLauncherAppTransitionHelperV2")) {
                val owner = XposedHelpers.findClassIfExists("com.android.launcher3.anim.$name", loader) ?: continue
                for (method in owner.declaredMethods) {
                    if (method.name !in sourceMethods) continue
                    val viewIndex = method.parameterTypes.indexOfFirst { View::class.java.isAssignableFrom(it) }
                    if (viewIndex < 0) continue
                    hooks += XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) {
                            p.setObjectExtra("cpiPreviousWidget", widgetTransition.get())
                            p.setObjectExtra("cpiPreviousSource", pendingSource.get())
                            val view = p.args[viewIndex] as? View
                            val widget = widgetTransition.get() == true || PhotoWidgetMaterial.transitionHost(view) != null
                            widgetTransition.set(widget)
                            pendingSource.remove()
                            if (widget || !active() || view == null || !view.isAttachedToWindow ||
                                view.width <= 0 || view.height <= 0) return
                            val location = IntArray(2)
                            view.getLocationOnScreen(location)
                            pendingSource.set(Source(location[0] + view.width * .5f,
                                location[1] + view.height * .5f, view.width.toFloat(), view.height.toFloat()))
                        }

                        override fun afterHookedMethod(p: MethodHookParam) {
                            val widget = p.getObjectExtra("cpiPreviousWidget") as? Boolean
                            if (widget == null) widgetTransition.remove() else widgetTransition.set(widget)
                            val source = p.getObjectExtra("cpiPreviousSource") as? Source
                            if (source == null) pendingSource.remove() else pendingSource.set(source)
                        }
                    })
                }
            }
            val sourceCapture = object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (widgetTransition.get() == true) widgetHelpers.add(p.thisObject)
                    pendingSource.get()?.let { sources[p.thisObject] = it }
                }
            }
            hooks += XposedBridge.hookAllConstructors(helper, sourceCapture)
            cornersInstalled = bindFeature("corners", hooks) {
                installDroplet(builder, hooks)
                true
            }

            hooks += XposedBridge.hookMethod(transform, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    p.setObjectExtra("cpiGeniePrevious", frame.get())
                    frame.remove()
                    val config = Ba31kAppTransitions.config ?: return
                    if (!PrefsHelper.enabled || !ValueAnimator.areAnimatorsEnabled()) return
                    try {
                        val widget = widgetTransition.get() == true || p.thisObject in widgetHelpers
                        val parameters = p.args[0]
                        val name = (type.get(p.thisObject) as Enum<*>).name
                        val opening = animationDirection.get() ?: when (name) {
                            in openingTypes -> true
                            in closingTypes -> false
                            else -> return
                        }
                        if (widget || name == "LAUNCH_FROM_RECENTS") return
                        if (!(if (opening) config.opening else config.closing)) return
                        if (rotating(parameters)) return
                        val appTargets = p.args[1] as Array<*>
                        val mode = p.args[2] as Int
                        val preferred = p.args[8]?.takeIf { candidate -> appTargets.any { it === candidate } }
                        val selected = preferred?.takeIf { canTransform.invoke(p.thisObject, mode, it) == true }
                            ?: appTargets.singleOrNull {
                                it != null && canTransform.invoke(p.thisObject, mode, it) == true
                            }
                            ?: return
                        val primary = targetLeash.get(selected) as? SurfaceControl ?: return
                        if (!primary.isValid) return
                        val bounds = fullBounds.invoke(p.thisObject) as Rect
                        val rect = p.args[5] as RectF
                        if (bounds.isEmpty || rect.isEmpty || bounds.width() >= bounds.height()) return
                        val source = iconSource.get() ?: sources[p.thisObject]
                        val ratio = rect.height() / bounds.height()
                        val anchor = Ba31kGenieMotion.iconHeightRatio(source?.height, bounds.height())
                        val progress = Ba31kGenieMotion.openFraction(ratio, anchor)
                        val remaining = (1f - ratio).coerceAtLeast(.2f)
                        val fromX = 2f * ((source?.x ?: rect.centerX()) - bounds.exactCenterX()) /
                            (bounds.width() * if (source == null) remaining else 1f)
                        val fromY = 2f * ((source?.y ?: rect.centerY()) - bounds.exactCenterY()) /
                            (bounds.height() * if (source == null) remaining else 1f)
                        if (!ratio.isFinite() || !fromX.isFinite() || !fromY.isFinite()) return
                        val iconWidth = (source?.width ?: anchor * bounds.height()) / bounds.width()
                        val swipe = name == "SWIPE_TO_HOME" || name == "SWIPE_TO_CLIENT_HOME"
                        val time=System.nanoTime()
                        val droplet = Ba31kGenieMotion.droplet(progress.toDouble(), opening, config.droplet)
                        if (!config.projectsWindow && droplet == 0f) return
                        frame.set(Frame(matrix.get(p.thisObject) as Matrix, crop.get(p.thisObject) as Rect,
                            RectF(rect), primary, p.args[3], p.args[4], 1.0 - progress, (fromX + 1.0 - iconWidth) * .5,
                            iconWidth.toDouble(), fromY.toDouble(), opening, time, droplet, swipe, config))
                    } catch (error: Throwable) {
                        GlassLogger.limited("AppGenieTransition", "frame") { "Native transition retained: $error" }
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    val previous = p.getObjectExtra("cpiGeniePrevious") as? Frame
                    if (previous == null) frame.remove() else frame.set(previous)
                }
            })
            hooks += XposedBridge.hookMethod(setMatrix, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val current = frame.get()?.takeIf { p.args[0] === it.native }
                    if (current == null && warped.isEmpty() && !transitionLayers.hasIconWork()) return
                    try {
                        val leash = surface.get(p.thisObject) as? SurfaceControl ?: return
                        if (!leash.isValid) return
                        if (transitionLayers.captureIcon(p.thisObject, leash, p.args[0] as Matrix)) return
                        transitionLayers.clearIcon(p.thisObject, leash)
                        if (current == null || current.leash != leash || current.crop.isEmpty) {
                            if (warped.remove(leash)) setPerspective.invoke(p.thisObject, identity)
                            return
                        }
                        current.radiusTarget = p.thisObject
                        // The record survives changes to the underlying app surface on fast reversals.
                        val owner = current.record ?: leash
                        val pose = Ba31kAppTransitions.deformation(owner, current.config, 1 - current.minimized,
                            current.iconLeft, current.iconWidth, current.row, current.opening, current.swipe, current.time)
                        val bounds = current.crop
                        val out = scratch.get()!!
                        val left = bounds.left.toFloat()
                        val top = bounds.top.toFloat()
                        val width = bounds.width().toFloat()
                        val height = bounds.height().toFloat()
                        val perspective = pose?.let { deformation ->
                            out.also { deformation.writeMatrix(it,left,top,width,height) }.takeIf { it.all(Float::isFinite) }
                        }
                        if (perspective == null) {
                            if (warped.remove(leash)) {
                                setPerspective.invoke(p.thisObject, identity)
                                current.replayMatrix = identity
                            }
                        } else {
                            setPerspective.invoke(p.thisObject, perspective)
                            warped.add(leash)
                            if (current.record != null && transitionLayers.replayInstalled) {
                                current.replayMatrix = perspective.copyOf()
                            }
                        }
                        if (transitionLayers.supportsIconProjection()) {
                            transitionLayers.stageWindow(current.transaction, current.screen, current.time,
                                pose.takeIf { perspective != null && usesProjectedIcon() }, 1 - current.minimized)
                        }
                        if (perspective != null) Ba31kAppTransitions.recordFrame(current.opening)
                    } catch (error: Throwable) {
                        GlassLogger.limited("AppGenieTransition", "matrix") { "Native matrix retained: $error" }
                    }
                }
            })
            transitionLayers.installIcon(loader, hooks,
                active = {
                    PrefsHelper.enabled && usesProjectedIcon() && widgetTransition.get() != true
                }) { GenieLauncherContract.icon(loader, params, contract.surface) }
            transitionLayers.installReplay(loader, record, hooks, active = { PrefsHelper.enabled && active() }) { owner ->
                frame.get()?.takeIf { it.record === owner }?.let { current ->
                    current.replayMatrix?.let { GenieTransitionLayers.Replay(it, current.time) }
                }
            }
            speedInstalled = bindFeature("speed", hooks) { installSpeed(loader, type.type, hooks, sourceCapture) }
            installed = true
            GlassLogger.i("AppGenieTransition", "ColorOS genie transition hooks installed: $launcherContract")
        } catch (error: Throwable) {
            hooks.forEach { it.unhook() }
            installed = false
            speedInstalled = false
            cornersInstalled = false
            trajectoryInstalled = false
            layers = null
            if (android.os.Build.VERSION.SDK_INT == 36) {
                legacyCompatible = Ba31kColorOs16.install(loader) {
                    PrefsHelper.enabled && usesProjectedIcon() && widgetTransition.get() != true
                }
                if (legacyCompatible) {
                    layers = Ba31kColorOs16.iconLayers
                    speedInstalled = Ba31kColorOs16.speedInstalled
                    cornersInstalled = true
                    launcherContract = "ColorOS 16 RectTransformHelper"
                    trajectoryInstalled = bindFeature("ColorOS 16 trajectory", ArrayList()) {
                        installFrameScope(loader, it, legacy = true)
                    }
                }
            }
            if (!legacyCompatible) GlassLogger.e("AppGenieTransition", "Window transform contract unavailable", error)
        }
    }

    private fun installFrameScope(loader: ClassLoader, hooks: MutableList<XC_MethodHook.Unhook>,
                                  legacy: Boolean = false): Boolean {
        var trajectoryBound = false
        for (owner in GenieLauncherContract.callbacks(loader)) {
            val opening=owner.name.contains("startAppLaunchWindowAnim")
            if(!opening && !owner.name.contains("startAppCloseWindowAnim"))continue
            val widget = owner.declaredFields.singleOrNull {
                it.name == "\$isWidget" && it.type == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            val sourceView = if (legacy && opening && widget == null) owner.declaredFields.singleOrNull {
                it.name == "\$view" && View::class.java.isAssignableFrom(it.type)
            }?.apply { isAccessible = true } else null
            if (widget == null && sourceView == null) continue
            val iconRect = owner.declaredFields.firstOrNull {
                it.name in setOf("\$iconRect","\$iconRectF") && it.type == RectF::class.java
            }?.apply { isAccessible = true }
            val fullRect = owner.declaredFields.firstOrNull {
                it.name == "\$screenRectF" && it.type == RectF::class.java
            }?.apply { isAccessible = true }
            val transformHelper = owner.declaredFields.firstOrNull { it.name == "\$rectTransformHelper" }
                ?.apply { isAccessible = true }
            val update = owner.declaredMethods.singleOrNull {
                it.name == "onUpdate" && it.returnType == Void.TYPE && it.parameterCount == 6 &&
                    it.parameterTypes[0] == RectF::class.java &&
                    (1..5).all { index -> it.parameterTypes[index] == Float::class.javaPrimitiveType }
            } ?: continue
            if (iconRect != null && fullRect != null) trajectoryBound = true
            hooks += XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (active() && layers != null) {
                        layers?.beginFrame()
                        p.setObjectExtra("cpiGenieFrameScope", true)
                    }
                    p.setObjectExtra("cpiPreviousWidget", widgetTransition.get())
                    p.setObjectExtra("cpiPreviousDirection", animationDirection.get())
                    val view = sourceView?.get(p.thisObject) as? View
                    val isWidget = widget?.getBoolean(p.thisObject) ?: (view == null ||
                        view is android.appwidget.AppWidgetHostView || PhotoWidgetMaterial.transitionHost(view) != null)
                    widgetTransition.set(isWidget)
                    animationDirection.set(opening)
                    val config = Ba31kAppTransitions.config
                    val icon = (iconRect?.get(p.thisObject) as? RectF)?.takeUnless { it.isEmpty }
                    if (config != null) {
                        p.setObjectExtra("cpiBa31kIconScope", true)
                        p.setObjectExtra("cpiBa31kPreviousIcon", iconSource.get())
                        val helper = transformHelper?.get(p.thisObject)
                        val original = helper?.let { sources[it] }
                        val source = if (icon == null || isWidget) null else {
                            val x = icon.centerX()
                            val y = icon.centerY()
                            val width = icon.width()
                            val height = icon.height()
                            original?.takeIf { it.x == x && it.y == y && it.width == width && it.height == height }
                                ?: Source(x, y, width, height)
                        }
                        if (source == null || isWidget) {
                            iconSource.remove()
                        } else {
                            iconSource.set(source)
                            if (helper != null && source !== original) sources[helper] = source
                        }
                    }
                    if (PrefsHelper.enabled && config?.trajectory == true &&
                        (if (opening) config.opening else config.closing) &&
                        !isWidget && ValueAnimator.areAnimatorsEnabled()) {
                        val current = p.args[0] as? RectF
                        val full = fullRect?.get(p.thisObject) as? RectF
                        if (current != null && !current.isEmpty && icon != null && full != null &&
                            !full.isEmpty && full.height() > maxOf(full.width(), icon.height()) &&
                            NativeIconAccess.field(p.thisObject, "\$needsRotation") != true) {
                            val progress = (current.height() - icon.height()) / (full.height() - icon.height())
                            val path = synchronized(paths) { paths.getOrPut(p.thisObject) { AppGenieTrajectory() } }
                            val distance = hypot((icon.centerX() - full.centerX()) / full.width(),
                                (icon.centerY() - full.centerY()) / full.height())
                            val sample = path.sample(progress, opening, distance)
                            if (sample != null && sample.blend > 0f && progress > 0f && progress < 1f) {
                                val nativeX = current.centerX()
                                val nativeY = current.centerY()
                                val x = icon.centerX() + (full.centerX() - icon.centerX()) * sample.center
                                val y = icon.centerY() + (full.centerY() - icon.centerY()) * sample.center
                                val centerX = nativeX + (x - nativeX) * sample.blend
                                val centerY = nativeY + (y - nativeY) * sample.blend
                                val height = icon.height() + (full.height() - icon.height()) * sample.size
                                val scale = height / current.height()
                                val halfWidth = current.width() * scale * .5f
                                val halfHeight = current.height() * scale * .5f
                                // Delayed icon/window updaters keep this frame. Give them a snapshot.
                                p.args[0] = RectF(centerX - halfWidth, centerY - halfHeight,
                                    centerX + halfWidth, centerY + halfHeight)
                                GlassLogger.limited("AppGenieTransition","trajectory",2000){"Native trajectory active, opening=$opening, progress=$progress"}
                            }
                        }
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.getObjectExtra("cpiGenieFrameScope") == true) layers?.endFrame()
                    widgetTransition.set(p.getObjectExtra("cpiPreviousWidget") as? Boolean)
                    animationDirection.set(p.getObjectExtra("cpiPreviousDirection") as? Boolean)
                    if (p.getObjectExtra("cpiBa31kIconScope") == true) {
                        val previous = p.getObjectExtra("cpiBa31kPreviousIcon") as? Source
                        if (previous == null) iconSource.remove() else iconSource.set(previous)
                    }
                }
            })
        }
        return trajectoryBound
    }

    private inline fun bindFeature(name: String, hooks: MutableList<XC_MethodHook.Unhook>,
                                   register: (MutableList<XC_MethodHook.Unhook>) -> Boolean): Boolean {
        val start = hooks.size
        return runCatching { register(hooks) }.getOrElse { error ->
            while (hooks.size > start) hooks.removeAt(hooks.lastIndex).unhook()
            GlassLogger.limited("AppGenieTransition", name) { "Launcher contract unavailable: $error" }
            false
        }
    }

    private fun installDroplet(builder: Class<*>, hooks: MutableList<XC_MethodHook.Unhook>) {
        val float = Float::class.javaPrimitiveType
        val methods = builder.declaredMethods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        val rounded = methods.single {
            it.parameterTypes.contentEquals(arrayOf(float, float, Int::class.javaPrimitiveType)) &&
                (it.returnType == builder || it.returnType == Void.TYPE)
        }
        val radius = methods.singleOrNull {
            it.name == "d" && it.parameterTypes.contentEquals(arrayOf(float)) &&
                (it.returnType == builder || it.returnType == Void.TYPE)
        }
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val current = frame.get() ?: return
                if (current.radiusTarget !== p.thisObject || current.droplet <= 0f || current.crop.isEmpty) return
                current.radiusTarget = null
                val native = p.args[0] as Float
                val limit = min(current.crop.width(), current.crop.height()) * .5f
                if (native.isFinite() && native >= 0f && native < limit) {
                    p.args[0] = native + (limit - native) * current.droplet
                }
            }
        }
        hooks += XposedBridge.hookMethod(rounded, hook)
        if (radius != null) hooks += XposedBridge.hookMethod(radius, hook)
    }

    private fun installSpeed(loader: ClassLoader, animationType: Class<*>,
                             hooks: MutableList<XC_MethodHook.Unhook>, sourceCapture: XC_MethodHook): Boolean {
        val (kind, setter) = GenieLauncherContract.spring(loader, animationType) ?: return false
        hooks += XposedBridge.hookAllConstructors(setter.declaringClass, sourceCapture)
        hooks += XposedBridge.hookMethod(setter, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val config = Ba31kAppTransitions.config ?: return
                if (!PrefsHelper.enabled || !ValueAnimator.areAnimatorsEnabled() ||
                    widgetTransition.get() == true || p.thisObject in widgetHelpers) return
                val name = (kind.get(p.thisObject) as? Enum<*>)?.name ?: return
                if (name == "LAUNCH_FROM_RECENTS") return
                val swipe = name == "SWIPE_TO_HOME" || name == "SWIPE_TO_CLIENT_HOME"
                if (name in openingTypes && config.opening)
                    Ba31kAppTransitions.tuneSpring(p.args,config,opening=true,swipe=false)
                else if (name in closingTypes && config.closing)
                    Ba31kAppTransitions.tuneSpring(p.args,config,opening=false,swipe=swipe)
            }
        })
        return true
    }
}
