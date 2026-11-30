package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.content.res.TypedArray
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.util.LauncherGridIconScale
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Keep the native icon bounds and the launch target geometry in agreement. */
internal object LauncherIconSize {
    private data class Size(val native:Int,val applied:Int)
    private val sizes=WeakHashMap<View,Size>()

    private class Scale(
        var nativeX: Float, var nativeY: Float, var appliedX: Float, var appliedY: Float,
        var nativePivotX: Float, var nativePivotY: Float, var pivotX: Float, var pivotY: Float,
        var ratio: Float,
        var reordering: Boolean,
    )
    private val scales = WeakHashMap<View, Scale>()
    private var applyingScale = false
    private class ContainerGeometry {
        val bounds = RectF()
        var normal = 1f
        var enlarged = 1f
        var gridPivotX = 0f
        var gridPivotY = 0f
        var suspended = false
    }

    private val containers = WeakHashMap<View, ContainerGeometry>()
    private data class GridCell(val width: Int, val height: Int, val bounds: Rect, val scaleLimit: Float)
    private data class GridReference(val view: WeakReference<View>, val cell: GridCell)
    private val gridReferences = WeakHashMap<ViewGroup, GridReference>()
    private val workspaceViews = WeakHashMap<View, Boolean>()
    private val labelAlpha = WeakHashMap<View, Float>()
    private val labelViews = WeakHashMap<View, Boolean>()
    private data class IconGeometry(val bounds: Rect, val normal: Float, val enlarged: Float)
    private val iconGeometries = WeakHashMap<View, IconGeometry>()
    private val resizingIcons = WeakHashMap<View, Boolean>()
    private var scaleWorkspaceIcon: ((View, Float?, Boolean) -> Unit)? = null
    private var updateLabel: ((View) -> Unit)? = null

    private fun scaleAround(
        view: View, ratio: Float, centerX: Float, centerY: Float, nativeScale: Float? = null,
    ) {
        val previous = scales[view]
        val restore = ratio == 1f
        if (restore && previous == null) return
        val currentX=view.scaleX
        val currentY=view.scaleY
        val nativeX=LauncherGridIconScale.baseScale(currentX, previous?.appliedX, previous?.nativeX, nativeScale)
        val nativeY=LauncherGridIconScale.baseScale(currentY, previous?.appliedY, previous?.nativeY, nativeScale)
        val rerenderingReorder = (nativeScale != null || previous?.reordering == true) &&
            (nativeX != 1f || nativeY != 1f)
        val nativePivotX = previous?.takeIf { view.pivotX == it.pivotX }?.nativePivotX ?: view.pivotX
        val nativePivotY = previous?.takeIf { view.pivotY == it.pivotY }?.nativePivotY ?: view.pivotY
        val pivotX = if (rerenderingReorder) LauncherGridIconScale.reorderPivot(centerX, nativePivotX, nativeX) else centerX
        val pivotY = if (rerenderingReorder) LauncherGridIconScale.reorderPivot(centerY, nativePivotY, nativeY) else centerY
        val x=nativeX*ratio
        val y=nativeY*ratio
        applyingScale = true
        try {
            if (x != currentX) view.scaleX = x
            if (y != currentY) view.scaleY = y
        } finally {
            applyingScale = false
        }
        if (restore) {
            if (previous != null) {
                view.pivotX = nativePivotX
                view.pivotY = nativePivotY
                scales.remove(view)
            }
            return
        }
        if (view.pivotX != pivotX) view.pivotX = pivotX
        if (view.pivotY != pivotY) view.pivotY = pivotY
        if (previous == null) {
            scales[view] = Scale(nativeX, nativeY, x, y, nativePivotX, nativePivotY, pivotX, pivotY, ratio, rerenderingReorder)
        } else {
            previous.nativeX = nativeX
            previous.nativeY = nativeY
            previous.appliedX = x
            previous.appliedY = y
            previous.nativePivotX = nativePivotX
            previous.nativePivotY = nativePivotY
            previous.pivotX = pivotX
            previous.pivotY = pivotY
            previous.ratio = ratio
            previous.reordering = rerenderingReorder
        }
    }
    private var refresh:((View)->Unit)?=null
    private var lastPercent=percent
    private var lastLarge = large
    private var lastDockGeometry: List<Int> = emptyList()
    private val large get() = PrefsHelper.enabled && PrefsHelper.desktopLargeIcons
    private val percent get()=if(PrefsHelper.enabled)PrefsHelper.launcherIconSize else 100
    private var largeProgress = if (large) 1f else 0f
    private var largeMotion: ValueAnimator? = null
    private val normalScale get() = percent / 100f
    private val enlargedScale get() = (percent * DesktopAppearance.LARGE_ICON_PERCENT / 10_000f).coerceAtMost(1.30f)

    private fun updateWorkspaceSizes(rebuild: Boolean = false) {
        for (view in containers.keys.weakSnapshot()) if (view.isAttachedToWindow) runCatching { updateContainer(view, rebuild = rebuild) }
        val update = scaleWorkspaceIcon
        if (update != null) for (view in workspaceViews.keys.weakSnapshot()) if (view.isAttachedToWindow) update(view, null, rebuild)
        val showLabel = updateLabel
        if (showLabel != null) for (view in labelViews.keys.weakSnapshot()) if (view.isAttachedToWindow) showLabel(view)
    }

    fun onSettingsChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post(::onSettingsChanged)
            return
        }
        val percentChanged = percent != lastPercent
        if (percentChanged) {
            lastPercent = percent
            refresh?.let { apply ->
                for (view in synchronized(sizes) { sizes.keys.weakSnapshot() }) if (view.isAttachedToWindow) apply(view)
            }
            updateWorkspaceSizes(rebuild = true)
        }
        val dockGeometry = listOf(PrefsHelper.dockWidth, PrefsHelper.dockHeight, PrefsHelper.dockInset, PrefsHelper.dockCorner)
        if (dockGeometry != lastDockGeometry) {
            lastDockGeometry = dockGeometry
            if (large || percent > 100) updateWorkspaceSizes(rebuild = true)
        }
        if (large == lastLarge) return
        lastLarge = large
        largeMotion?.cancel()
        val target = if (large) 1f else 0f
        if (!ValueAnimator.areAnimatorsEnabled() || (workspaceViews.isEmpty() && containers.isEmpty())) {
            largeProgress = target
            updateWorkspaceSizes()
            return
        }
        largeMotion = ValueAnimator.ofFloat(largeProgress, target).apply {
            duration = 460L
            interpolator = PathInterpolator(.30f, 0f, .28f, 1f)
            addUpdateListener {
                largeProgress = it.animatedValue as Float
                updateWorkspaceSizes()
            }
            start()
        }
    }

    fun onNativeIconReturned(view: View) {
        if (!large && largeProgress == 0f && percent == 100 && view !in scales) return
        if (view in containers) runCatching { updateContainer(view, rebuild = false) }
        else scaleWorkspaceIcon?.invoke(view, null, false)
    }

    fun onWorkspaceVisible() {
        if (!large && percent == 100) return
        updateWorkspaceSizes(rebuild = true)
        // The unlock animation may restore a RenderNode after the user-present broadcast.
        Handler(Looper.getMainLooper()).postDelayed({ updateWorkspaceSizes(rebuild = true) }, 450L)
    }

    private const val SHORTCUT="com.android.launcher3.viewcontainer.ShortcutContainer"
    private const val FOLDER="com.android.launcher3.folder.FolderIcon"
    private const val FLEX_FOLDER="com.android.launcher3.folder.FlexibleFolderIcon"
    private var shortcutType: Class<*>? = null

    private fun hasScaledContainer(view: View, targets: List<Class<*>>): Boolean =
        generateSequence(view.parent as? View) { it.parent as? View }
            .any { parent -> targets.any { it.isInstance(parent) } }

    private fun updateContainer(view: View, nativeScale: Float? = null, rebuild: Boolean = true) {
        if (view.width <= 0 || view.height <= 0) return
        val geometry = containers.getOrPut(view) {
            view.addOnLayoutChangeListener { item, _, _, _, _, _, _, _, _ ->
                runCatching { updateContainer(item) }
            }
            ContainerGeometry()
        }
        if (geometry.suspended) return
        if (rebuild || geometry.bounds.isEmpty) {
            if (NativeIconAccess.call(view, "isResizeFrameActive") == true) return
            val isShortcut = shortcutType?.isInstance(view) == true
            val method = if (isShortcut) "getBackgroundBounds" else "getItemIconBounds"
            val native = (NativeIconAccess.call(view, method) as? Rect)?.takeUnless { it.isEmpty }
            if (native != null) {
                geometry.bounds.set(native)
            } else if (!isShortcut) {
                val fallback = NativeIconAccess.call(view, "getItemFocusOrHoverRect") as? RectF ?: return
                if (fallback.isEmpty) return
                geometry.bounds.set(fallback)
            } else {
                return
            }
            val bounds = geometry.bounds
            val limit = fitCell(view, bounds)
            val parent = view.parent as? ViewGroup
            val reference = if (parent == null) null else gridReferences[parent]?.takeIf {
                it.view.get()?.parent === parent
            }?.cell
            geometry.normal = minOf(normalScale, limit)
            geometry.enlarged = minOf(enlargedScale, limit)
            geometry.gridPivotX = bounds.centerX()
            geometry.gridPivotY = bounds.centerY()
            if (reference != null) {
                val gap = 2f * view.resources.displayMetrics.density
                val gridScale = minOf(maxOf(normalScale, enlargedScale), reference.scaleLimit)
                val horizontal = LauncherGridIconScale.gridAxis(view.width, reference.width,
                    reference.bounds.exactCenterX(), reference.bounds.width(), gridScale, gap)
                val vertical = LauncherGridIconScale.gridAxis(view.height, reference.height,
                    reference.bounds.exactCenterY(), reference.bounds.height(), gridScale, gap)
                val maxScale = minOf(horizontal.fit(1.30f, bounds.width()), vertical.fit(1.30f, bounds.height()))
                geometry.normal = minOf(normalScale, maxScale)
                geometry.enlarged = minOf(enlargedScale, maxScale)
                val targetScale = maxOf(geometry.normal, geometry.enlarged)
                geometry.gridPivotX = horizontal.pivot(bounds.left, bounds.centerX(), targetScale, reference.width.toFloat())
                geometry.gridPivotY = vertical.pivot(bounds.top, bounds.centerY(), targetScale, reference.height.toFloat())
            }
            val label = NativeIconAccess.call(view, if (isShortcut) "getMContainerName" else "getFolderName") as? View
            if (label != null && labelViews.put(label, true) == null && largeProgress > 0f) updateLabel?.invoke(label)
        }
        val ratio = LauncherGridIconScale.interpolate(geometry.normal, geometry.enlarged, largeProgress)
        // Keep native preview icons, the plate and the transition image proportionate.
        val pivotX = if (ratio > 1f) geometry.gridPivotX else geometry.bounds.centerX()
        val pivotY = if (ratio > 1f) geometry.gridPivotY else geometry.bounds.centerY()
        scaleAround(view, ratio, pivotX, pivotY, nativeScale)
    }

    private fun rememberGridCell(view: View, bounds: Rect, scaleLimit: Float) {
        val parent = view.parent as? ViewGroup ?: return
        val previous = gridReferences[parent]
        val previousView = previous?.view?.get()
        if (previousView !== view && previousView?.parent === parent) return
        val info = view.tag ?: return
        if (NativeIconAccess.call(info, "getSpanX") != 1 || NativeIconAccess.call(info, "getSpanY") != 1) return
        val cell = GridCell(view.width, view.height, Rect(bounds), scaleLimit)
        if (cell == previous?.cell && previousView === view) return
        val reference = GridReference(WeakReference(view), cell)
        gridReferences[parent] = reference
        if (cell == previous?.cell) return
        // Some folder views lay out before the first 1×1 icon on this page.
        parent.post {
            if (gridReferences[parent] !== reference) return@post
            for (folder in containers.keys.weakSnapshot()) {
                if (folder.parent === parent && folder.isAttachedToWindow) runCatching { updateContainer(folder) }
            }
        }
    }

    private fun fitCell(view: View, bounds: RectF): Float {
        val gap = 2f * view.resources.displayMetrics.density
        return LauncherGridIconScale.fit(1.30f, 1f, view.width, view.height,
            bounds.centerX(), bounds.centerY(), bounds.width().toInt(), bounds.height().toInt(), gap)
    }

    fun install(loader:ClassLoader){
        for ((name, horizontal) in listOf("setScaleX" to true, "setScaleY" to false)) {
            val method = View::class.java.getMethod(name, Float::class.javaPrimitiveType!!)
            ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (Looper.myLooper() != Looper.getMainLooper() || applyingScale || scales.isEmpty()) return
                    val scale = scales[param.thisObject as View] ?: return
                    val value = param.args[0] as Float
                    if (horizontal) {
                        scale.nativeX = value
                        scale.appliedX = value * scale.ratio
                        param.args[0] = scale.appliedX
                    } else {
                        scale.nativeY = value
                        scale.appliedY = value * scale.ratio
                        param.args[0] = scale.appliedY
                    }
                }
            })
        }
        val targets=listOf(FOLDER,FLEX_FOLDER,SHORTCUT).mapNotNull {XposedHelpers.findClassIfExists(it,loader)}
        shortcutType = targets.firstOrNull { it.name == SHORTCUT }
        val methods=targets.mapNotNull {type->
            generateSequence(type) {it.superclass}.firstNotNullOfOrNull {owner->
                owner.declaredMethods.firstOrNull { it.name == "onLayout" && it.parameterCount == 5 && !owner.name.startsWith("android.") }
            }
        }.toSet()
        val resize=object:XC_MethodHook(){
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.method.name != "notifyFrameAttachedToWindow" || param.args[0] != true) return
                val view = param.thisObject as View
                containers[view]?.let { geometry ->
                    scaleAround(view, 1f, view.pivotX, view.pivotY)
                    geometry.suspended = true
                }
            }

            override fun afterHookedMethod(param:MethodHookParam){
                val view=param.thisObject as? View ?: return
                if (param.method.name == "notifyFrameAttachedToWindow") {
                    if (!param.hasThrowable() && param.args[0] == true) return
                }
                if (param.method.name == "notifyFrameAttachedToWindow" || param.method.name == "resetState" ||
                    param.method.name == "onFolderClose") {
                    containers[view]?.suspended = false
                }
                if(param.hasThrowable())return
                if(targets.any {it.isInstance(view)})runCatching {updateContainer(view)}
            }
        }
        for(method in methods)ModuleHooks.hookMethod(method,resize)
        // Ordinary folders can inherit FrameLayout.onLayout with no stock launcher override.
        targets.firstOrNull { it.name == FOLDER }?.declaredMethods?.firstOrNull {
            it.name == "dispatchDraw" && it.parameterTypes.contentEquals(arrayOf(Canvas::class.java))
        }?.let { method ->
            ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    if (containers[view]?.bounds?.isEmpty != false) runCatching { updateContainer(view) }
                }
            })
        }
        targets.flatMap { target -> target.declaredMethods.filter {
            (it.name == "resetState" && it.parameterCount == 0) ||
                (it.name == "onFolderClose" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))) ||
                (it.name == "notifyFrameAttachedToWindow" &&
                    it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)))
        } }.distinct().forEach { ModuleHooks.hookMethod(it, resize) }
        targets.firstOrNull {it.name==FOLDER}?.declaredMethods?.firstOrNull {
            it.name=="setReorderBounceScale" && it.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))
        }?.let {method->
            ModuleHooks.hookMethod(method,object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    if(!param.hasThrowable())runCatching {
                        updateContainer(param.thisObject as View, param.args[0] as Float, rebuild = false)
                    }
                }
            })
        }
        val type=XposedHelpers.findClassIfExists("com.android.launcher3.BubbleTextView",loader) ?: return
        runCatching {
            val display=type.getDeclaredField("mDisplay").apply {isAccessible=true}
            val size=type.getDeclaredField("mIconSize").apply {isAccessible=true}
            val icon=type.getDeclaredField("mIcon").apply {isAccessible=true}
            val workspace=XposedHelpers.getStaticIntField(type,"DISPLAY_WORKSPACE")
            val drawer=XposedHelpers.getStaticIntField(type,"DISPLAY_ALL_APPS")
            val update=type.getDeclaredMethod("updateIconBounds",Drawable::class.java)
            fun adjust(view:View,observed:Int,nativeOverride:Boolean=false):Int{
                val surface=display.getInt(view)
                if(surface!=drawer || observed<=0)return observed
                return synchronized(sizes){
                    val previous=sizes[view]
                    val native=previous?.takeIf {!nativeOverride && it.applied==observed}?.native ?: observed
                    val adjusted=(native*percent+50)/100
                    if(previous==null || previous.native!=native || previous.applied!=adjusted)sizes[view]=Size(native,adjusted)
                    adjusted
                }
            }
            fun apply(view:View,nativeOverride:Boolean=false){
                val observed=size.getInt(view)
                val adjusted=adjust(view,observed,nativeOverride)
                if(adjusted!=observed)size.setInt(view,adjusted)
            }
            val oplus=XposedHelpers.findClassIfExists("com.android.launcher3.OplusBubbleTextView",loader)
            val textAlpha = type.getDeclaredMethod("setTextAlpha", Float::class.javaPrimitiveType)
            val nativeText = type.getDeclaredField("mTextAlpha").apply { isAccessible = true }
            val labelExtension = runCatching { type.getDeclaredField("mOPlusBtvExtV2").apply { isAccessible = true } }.getOrNull()
            val setLabelEffectAlpha = runCatching {
                labelExtension?.type?.getMethod("setTextAlphaEntryPoint", Float::class.javaPrimitiveType)
            }.getOrNull()
            val refreshShadow = runCatching { type.getMethod("refreshShadowLayer") }.getOrNull()
            val refreshingLabel = ThreadLocal<View>()
            val getIconBounds = type.getDeclaredMethod("getIconBounds", Rect::class.java)
            val iconBounds = Rect()
            fun isWorkspaceIcon(view: View) = display.getInt(view) == workspace || DockMaterial.containingDock(view) != null

            fun resizeWorkspaceIcon(view: View, nativeScale: Float? = null, rebuild: Boolean = true) {
                if (Looper.myLooper() != Looper.getMainLooper() || view.width == 0 || view.height == 0 || view in resizingIcons) return
                var geometry = iconGeometries[view]
                if (rebuild || geometry == null) {
                    if (!isWorkspaceIcon(view) || hasScaledContainer(view, targets)) {
                        if (geometry != null) {
                            scaleAround(view, 1f, view.pivotX, view.pivotY)
                            iconGeometries.remove(view)
                            workspaceViews.remove(view)
                            labelViews.remove(view)
                        }
                        return
                    }
                    if (NativeIconAccess.call(view, "isResizeFrameActive") == true) return
                    iconBounds.setEmpty()
                    getIconBounds.invoke(view, iconBounds)
                    if (iconBounds.isEmpty) return
                    val maximum = fitCell(view, RectF(iconBounds))
                    val inWorkspace = display.getInt(view) == workspace
                    val dock = if (inWorkspace || maximum > 1f) DockMaterial.containingDock(view) else null
                    val limit = if (dock == null || maximum <= 1f) maximum
                        else DockMaterial.limitIconScale(dock, view, iconBounds, maximum)
                    if (inWorkspace && dock == null) rememberGridCell(view, iconBounds, maximum)
                    geometry = IconGeometry(Rect(iconBounds), minOf(normalScale, limit), minOf(enlargedScale, limit))
                    iconGeometries[view] = geometry
                }
                val ratio = LauncherGridIconScale.interpolate(geometry.normal, geometry.enlarged, largeProgress)
                scaleAround(view, ratio, geometry.bounds.exactCenterX(), geometry.bounds.exactCenterY(), nativeScale)
            }

            scaleWorkspaceIcon = { view, native, rebuild -> runCatching { resizeWorkspaceIcon(view, native, rebuild) } }
            val floating = XposedHelpers.findClassIfExists("com.android.launcher3.views.FloatingIconView", loader)
            floating?.declaredMethods?.firstOrNull {
                it.name == "getLocationBoundsForView" && java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.drop(1) == listOf(View::class.java, Boolean::class.javaPrimitiveType,
                        RectF::class.java, Rect::class.java)
            }?.let { method ->
                ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() || param.args[2] != false) return
                        val view = param.args[1] as? View ?: return
                        if (!type.isInstance(view) && view !in containers) return
                        val bounds = param.args[3] as? RectF ?: return
                        if (bounds.isEmpty) return
                        val scale = scales[view] ?: return
                        if (scale.nativeX <= 0f || scale.nativeY <= 0f) return
                        // ColorOS omits View matrices when it computes the closing target.
                        // Reapply only CPI's scale so the flying icon lands at its visible size.
                        val extraX = (scale.appliedX / scale.nativeX - 1f) * bounds.width() / 2f
                        val extraY = (scale.appliedY / scale.nativeY - 1f) * bounds.height() / 2f
                        val geometry = containers[view]?.bounds
                        if (geometry != null && !geometry.isEmpty) {
                            bounds.offset(
                                (geometry.centerX() - scale.pivotX) * (2f * extraX / geometry.width()),
                                (geometry.centerY() - scale.pivotY) * (2f * extraY / geometry.height()),
                            )
                        }
                        bounds.inset(-extraX, -extraY)
                    }
                })
            }
            fun trackWorkspaceIcon(view: View) {
                if (!isWorkspaceIcon(view) || hasScaledContainer(view, targets)) return
                labelViews[view] = true
                workspaceViews[view] = true
                resizeWorkspaceIcon(view, rebuild = view !in iconGeometries)
                if (largeProgress > 0f) updateLabel?.invoke(view)
            }
            fun refreshLabelEffects(view: View, alpha: Float) {
                labelExtension?.get(view)?.let { setLabelEffectAlpha?.invoke(it, alpha) }
                refreshShadow?.invoke(view)
            }

            fun applyLabel(view: View, rebind: Boolean = false) {
                val current = nativeText.getFloat(view)
                val wanted = labelAlpha.getOrPut(view) { current }
                val alpha = wanted * (1f - largeProgress)
                if (!rebind && current == alpha) return
                val previous = refreshingLabel.get()
                refreshingLabel.set(view)
                try {
                    textAlpha.invoke(view, alpha)
                    if (rebind || alpha == 0f || current == 0f) refreshLabelEffects(view, alpha)
                } finally {
                    refreshingLabel.set(previous)
                }
            }

            ModuleHooks.hookMethod(textAlpha, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    if (refreshingLabel.get() === view) return
                    if (view !in labelViews && (!isWorkspaceIcon(view) || hasScaledContainer(view, targets))) return
                    val wanted = param.args[0] as Float
                    labelViews[view] = true
                    labelAlpha[view] = wanted
                    param.args[0] = wanted * (1f - largeProgress)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    if (!param.hasThrowable() && refreshingLabel.get() !== view && largeProgress > 0f &&
                        param.args[0] == 0f && view in labelViews) {
                        runCatching { refreshLabelEffects(view, 0f) }
                    }
                }
            })
            // ColorOS re-creates the text layer and resets its effects to full opacity.
            type.declaredMethods.firstOrNull { it.name == "setMultiNodeEnable" && it.parameterCount == 3 }
                ?.let { method ->
                    ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val view = param.thisObject as View
                            if (largeProgress == 0f || view !in labelViews) return
                            param.setObjectExtra("cpiLabelRebind", true)
                            param.setObjectExtra("cpiPreviousLabel", refreshingLabel.get())
                            refreshingLabel.set(view)
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (param.getObjectExtra("cpiLabelRebind") != true) return
                            refreshingLabel.set(param.getObjectExtra("cpiPreviousLabel") as? View)
                            if (!param.hasThrowable()) runCatching { applyLabel(param.thisObject as View, rebind = true) }
                        }
                    })
                }
            updateLabel = { view -> runCatching { applyLabel(view) } }
            // Adjust the stock size after the device profile and any XML override have been resolved.
            val initialize=object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    if(!param.hasThrowable())param.result=adjust(param.thisObject as View,param.result as Int)
                }
            }
            val initializers=listOfNotNull(type,oplus).mapNotNull {owner->
                owner.declaredMethods.firstOrNull {
                    it.name=="getInitIconSize" && it.returnType==Int::class.javaPrimitiveType &&
                        it.parameterTypes.contentEquals(arrayOf(TypedArray::class.java,Int::class.javaPrimitiveType))
                }
            }
            initializers.forEach {ModuleHooks.hookMethod(it,initialize)}
            if(initializers.isEmpty())ModuleHooks.hookAllConstructors(type,object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    if(!param.hasThrowable())apply(param.thisObject as View)
                }
            })
            type.declaredMethods.firstOrNull { it.name == "onAttachedToWindow" && it.parameterCount == 0 }
                ?.let { method ->
                    ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!param.hasThrowable()) runCatching { trackWorkspaceIcon(param.thisObject as View) }
                        }
                    })
                }
            ModuleHooks.hookMethod(update,object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){apply(param.thisObject as View)}
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!param.hasThrowable()) runCatching { trackWorkspaceIcon(param.thisObject as View) }
                }
            })
            // This native method resets both View scale axes after setIcon updates its bounds.
            oplus?.declaredMethods?.firstOrNull {
                it.name == "resetViewProperties" && it.parameterTypes.contentEquals(arrayOf(Drawable::class.java))
            }?.let { method ->
                ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable()) scaleWorkspaceIcon?.invoke(param.thisObject as View, null, false)
                    }
                })
            }
            oplus?.declaredMethods?.firstOrNull {
                it.name=="setIconSize" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }?.let {method->
                ModuleHooks.hookMethod(method,object:XC_MethodHook(){
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.args[0] = adjust(param.thisObject as View, param.args[0] as Int, nativeOverride = true)
                    }
                })
            }
            // This firmware can reset icon view properties without updating the drawable bounds.
            val nativeGeometryChanged = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.method.name != "notifyFrameAttachedToWindow" || param.args[0] != true) return
                    val view = param.thisObject as View
                    if (view !in iconGeometries) return
                    scaleAround(view, 1f, view.pivotX, view.pivotY)
                    resizingIcons[view] = true
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    if (param.method.name == "notifyFrameAttachedToWindow") {
                        if (!param.hasThrowable() && param.args[0] == true) return
                    }
                    if (param.method.name == "notifyFrameAttachedToWindow" || param.method.name == "resetState") {
                        resizingIcons.remove(view)
                    }
                    if (param.hasThrowable()) return
                    val bounce = if (param.method.name == "setReorderBounceScale") param.args[0] as Float else null
                    scaleWorkspaceIcon?.invoke(view, bounce, bounce == null)
                }
            }
            type.declaredMethods.filter {
                (it.name == "setReorderBounceScale" && it.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))) ||
                    (it.name == "resetState" && it.parameterCount == 0) ||
                    (it.name == "onLayout" && it.parameterCount == 5) ||
                    (it.name == "notifyFrameAttachedToWindow" && it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)))
            }.forEach { ModuleHooks.hookMethod(it, nativeGeometryChanged) }
            oplus?.declaredMethods?.firstOrNull { it.name == "setIconToVisibleForFadeInAnimImpl" && it.parameterCount == 1 }
                ?.let { ModuleHooks.hookMethod(it, nativeGeometryChanged) }
            refresh={view->
                runCatching {
                    apply(view)
                    val drawable=icon.get(view) as? Drawable
                    if(drawable!=null)XposedHelpers.callMethod(view,"applyCompoundDrawables",drawable)
                    view.requestLayout()
                    view.invalidate()
                }.onFailure {GlassLogger.limited("LauncherIconSize","refresh"){"Native icon size refresh unavailable: $it"}}
            }
        }.onFailure {GlassLogger.e("LauncherIconSize","Launcher icon geometry hooks unavailable",it)}
    }
}
