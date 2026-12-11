package com.cosmod.launcherglass.xposed

import android.content.res.TypedArray
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.LauncherGridIconScale
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Supply the resting size to the same launcher code that measures and animates the icon. */
internal object LauncherIconSize {
    private class Size(var native: Int, var applied: Int) {
        var morph: MorphSize? = null
        var appliedMorph: MorphSize? = null
        var nativeTop: Int? = null
        var appliedTop: Int? = null
    }

    private data class MorphSize(val width: Int, val height: Int, val ratio: Float, val rowHeight: Int?)

    private data class GridReference(
        val owner: WeakReference<View>, val width: Int, val height: Int,
        val row: LauncherGridIconScale.Footprint,
    )

    private val sizes = WeakHashMap<View, Size>()
    private val rows = WeakHashMap<ViewGroup, GridReference>()
    private val labels = WeakHashMap<View, Float>()
    private var refreshIcon: ((View) -> Unit)? = null
    private var workspaceIconBounds: ((View) -> Rect?)? = null
    private var refreshLabel: ((View) -> Unit)? = null
    private var refreshWorkspaceLabel: ((View) -> Unit)? = null
    private var settings = Settings(false, 100, false, 0, 0, 0, 0)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private data class Settings(
        val enabled: Boolean, val percent: Int, val large: Boolean, val dockWidth: Int, val dockHeight: Int,
        val dockInset: Int, val dockCorner: Int,
    )

    private val percent get() = settings.percent
    private val large get() = settings.large
    internal val active get() = percent != 100 || large
    internal val workspaceRatio get() =
        (percent * (if (large) DesktopAppearance.LARGE_ICON_PERCENT else 100) / 10_000f).coerceAtMost(1.30f)

    fun onSettingsChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(::onSettingsChanged)
            return
        }
        val enabled = PrefsHelper.enabled
        val next = Settings(enabled, if (enabled) PrefsHelper.launcherIconSize else 100,
            enabled && PrefsHelper.desktopLargeIcons, PrefsHelper.dockWidth, PrefsHelper.dockHeight,
            PrefsHelper.dockInset, PrefsHelper.dockCorner)
        if (next == settings) return
        val refreshGeometry = active || next.percent != 100 || next.large
        val refreshLabels = next.large != settings.large
        val icons = if (refreshGeometry) sizes.keys.weakSnapshot() else emptyList()
        val transition = if (refreshLabels && settings.enabled && next.enabled) {
            LauncherSizeTransition.capture(icons + LauncherContainerSize.views()) { view ->
                runCatching { workspaceIconBounds?.invoke(view) ?: LauncherContainerSize.animationBounds(view) }
                    .getOrNull()
            }
        } else null
        settings = next
        if (refreshGeometry) {
            val wide = icons.filter { view ->
                val item = view.tag
                LauncherContainerSize.span(item, "getSpanX", "spanX") == 2 &&
                    LauncherContainerSize.span(item, "getSpanY", "spanY") == 1
            }.toHashSet()
            // Publish the new square row before any wide item reads its height.
            icons.forEach { if (it.isAttachedToWindow && it !in wide) refreshIcon?.invoke(it) }
            wide.forEach { if (it.isAttachedToWindow) refreshIcon?.invoke(it) }
            LauncherContainerSize.refresh()
        }
        if (refreshLabels) {
            labels.keys.weakSnapshot().forEach { if (it.isAttachedToWindow) refreshLabel?.invoke(it) }
            if (next.large) icons.forEach { if (it.isAttachedToWindow) refreshWorkspaceLabel?.invoke(it) }
        }
        transition?.let(LauncherSizeTransition::start)
    }

    internal fun nativeSize(view: View): Int? = sizes[view]?.native

    internal fun nativeTop(view: View): Int = sizes[view]?.nativeTop ?: view.paddingTop

    internal fun row(view: View, height: Int): LauncherGridIconScale.Footprint? {
        val parent = view.parent as? ViewGroup ?: return null
        val reference = rows[parent] ?: return null
        return reference.row.takeIf { reference.owner.get()?.parent === parent && reference.height == height }
    }

    private fun rememberRow(view: View, footprint: LauncherGridIconScale.Footprint) {
        val parent = view.parent as? ViewGroup ?: return
        val old = rows[parent]
        val previous = old?.owner?.get()
        if (previous !== view && previous?.parent === parent && previous.isAttachedToWindow) return
        if (old?.row == footprint && old.width == view.width && old.height == view.height && previous === view) return
        val reference = GridReference(WeakReference(view), view.width, view.height, footprint)
        rows[parent] = reference
        if (old?.row == footprint && old.width == view.width && old.height == view.height) return
        if (active) parent.post {
            if (rows[parent] !== reference) return@post
            LauncherContainerSize.refresh(parent)
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                if (child in sizes && LauncherContainerSize.span(child.tag, "getSpanX", "spanX") == 2 &&
                    LauncherContainerSize.span(child.tag, "getSpanY", "spanY") == 1) refreshIcon?.invoke(child)
            }
        }
    }

    internal fun updateContainerLabel(view: View?) {
        if (view != null) refreshLabel?.invoke(view)
    }

    fun install(loader: ClassLoader) {
        val bubble = XposedHelpers.findClassIfExists("com.android.launcher3.BubbleTextView", loader) ?: return
        LauncherContainerSize.install(loader)
        runCatching { installBubbleSize(loader, bubble) }.onSuccess {
            GlassLogger.i("LauncherIconSize", "Native icon sizing contract loaded")
        }.onFailure {
            GlassLogger.e("LauncherIconSize", "Launcher icon geometry contract unavailable", it)
        }
    }

    private fun installBubbleSize(loader: ClassLoader, type: Class<*>) {
        val int = Int::class.javaPrimitiveType!!
        val display = type.getDeclaredField("mDisplay").apply { isAccessible = true }
        val size = type.getDeclaredField("mIconSize").apply { isAccessible = true }
        val icon = type.getDeclaredField("mIcon").apply { isAccessible = true }
        val iconVisible = runCatching { type.getDeclaredField("mIsIconVisible").apply { isAccessible = true } }.getOrNull()
        val centerVertically = runCatching { type.getDeclaredField("mCenterVertically").apply { isAccessible = true } }.getOrNull()
        val horizontal = runCatching { type.getDeclaredField("mLayoutHorizontal").apply { isAccessible = true } }.getOrNull()
        val workspace = XposedHelpers.getStaticIntField(type, "DISPLAY_WORKSPACE")
        val drawer = XposedHelpers.getStaticIntField(type, "DISPLAY_ALL_APPS")
        val update = type.getDeclaredMethod("updateIconBounds", Drawable::class.java)
        val applyDrawable = type.getMethod("applyCompoundDrawables", Drawable::class.java)
        val bounds = runCatching { type.getDeclaredMethod("getIconBounds", int, Rect::class.java) }.getOrNull()
        val oplus = XposedHelpers.findClassIfExists("com.android.launcher3.OplusBubbleTextView", loader)
        val refreshInProgress = WeakHashMap<View, Boolean>()
        val morphSize = ThreadLocal<MorphSize>()
        val morphBounds = runCatching {
            loader.loadClass("com.android.common.util.IconUtils").getDeclaredMethod("getIconBoundsWhenMorphed",
                loader.loadClass("com.android.launcher3.DeviceProfile"), int, int)
        }.getOrNull()

        fun spanX(view: View) = LauncherContainerSize.span(view.tag, "getSpanX", "spanX")
        fun spanY(view: View) = LauncherContainerSize.span(view.tag, "getSpanY", "spanY")
        fun isWorkspace(view: View) = display.getInt(view) == workspace && !LauncherContainerSize.isNestedIcon(view)
        fun hasWorkspaceLabel(view: View) = isWorkspace(view) || DockMaterial.containingDock(view) != null

        fun adjust(view: View, observed: Int, explicit: Boolean = false): Size? {
            if (observed <= 0) return null
            val previous = sizes[view]
            if (!active && previous == null) return null
            val surface = display.getInt(view)
            val dock = if (surface == drawer) null else DockMaterial.containingDock(view)
            val home = isWorkspace(view) || dock != null
            if (!home && surface != drawer && previous == null) return null
            val native = if (!explicit && previous?.applied == observed) previous.native else observed
            val state = previous ?: Size(native, native).also { sizes[view] = it }
            state.native = native
            val requested = when {
                home -> workspaceRatio
                surface == drawer -> percent / 100f
                else -> 1f
            }
            val width = view.width.takeIf { it > 0 } ?: view.measuredWidth
            val height = view.height.takeIf { it > 0 } ?: view.measuredHeight
            val nativeTop = if (view.paddingTop == state.appliedTop) state.nativeTop ?: view.paddingTop else view.paddingTop
            val isPositionedInRow = home && horizontal?.getBoolean(view) != true &&
                centerVertically?.getBoolean(view) != true
            val xSpan = if (isPositionedInRow) spanX(view) else 1
            val ySpan = if (isPositionedInRow) spanY(view) else 1
            val margin = if (home) view.resources.displayMetrics.density * 2f else 0f
            val row = if (isPositionedInRow && xSpan > 1 && ySpan == 1) row(view, height) else null
            val footprint = LauncherGridIconScale.footprint(nativeTop, native, width / xSpan, height / ySpan,
                requested, margin)
            var adjusted = row?.size ?: footprint.size
            if (dock != null && adjusted > native && width > 0 && height > 0 &&
                view.isAttachedToWindow && dock.isLaidOut) {
                val left = (width - native) / 2
                val bounds = Rect(left, nativeTop, left + native, nativeTop + native)
                val limit = DockMaterial.limitIconScale(dock, view, bounds, adjusted.toFloat() / native)
                adjusted = LauncherGridIconScale.pixelSize(native, limit)
            }
            state.applied = adjusted
            state.morph = if (active && isPositionedInRow && xSpan in 1..2 && ySpan in 1..2 &&
                (xSpan != 1 || ySpan != 1) && morphBounds != null && bounds != null) {
                val rowHeight = if (ySpan == 1) adjusted else null
                val previous = state.morph
                if (previous?.width == width && previous.height == height && previous.ratio == requested &&
                    previous.rowHeight == rowHeight) previous else MorphSize(width, height, requested, rowHeight)
            } else null
            if (isPositionedInRow && width > 0 && height > 0) {
                val targetTop = if (active && ySpan == 1) {
                    row?.top ?: (nativeTop + (native - adjusted) / 2).coerceAtLeast(0)
                } else nativeTop
                if (targetTop != view.paddingTop) {
                    state.nativeTop = nativeTop
                    state.appliedTop = targetTop
                    if (view.isPaddingRelative) view.setPaddingRelative(view.paddingStart, targetTop, view.paddingEnd, view.paddingBottom)
                    else view.setPadding(view.paddingLeft, targetTop, view.paddingRight, view.paddingBottom)
                }
                if (dock == null && xSpan == 1 && ySpan == 1 && view.isAttachedToWindow) {
                    rememberRow(view, LauncherGridIconScale.Footprint(targetTop, adjusted))
                }
            }
            return state
        }

        fun setSize(view: View): Size? {
            val observed = size.getInt(view)
            val result = adjust(view, observed) ?: return null
            if (result.applied != observed) size.setInt(view, result.applied)
            return result
        }

        fun refresh(view: View) {
            if (refreshInProgress.put(view, true) == true) return
            try {
                val before = size.getInt(view)
                val top = view.paddingTop
                val result = setSize(view) ?: return
                // The stock transition can replace the compound drawable with a transparent placeholder.
                val drawable = if (iconVisible?.getBoolean(view) != false) icon.get(view) as? Drawable else null
                val differs = drawable != null && result.morph != result.appliedMorph
                if (drawable != null && (before != result.applied || differs)) applyDrawable.invoke(view, drawable)
                if (before != result.applied || top != view.paddingTop || differs) {
                    view.requestLayout()
                    view.invalidate()
                }
            } finally {
                refreshInProgress.remove(view)
            }
        }

        if (morphBounds != null && bounds != null) {
            ModuleHooks.hookMethod(morphBounds, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val request = morphSize.get() ?: return
                    if (param.hasThrowable()) return
                    val columns = param.args[1] as Int
                    val rows = param.args[2] as Int
                    if ((columns == 1 && rows == 1) || columns !in 1..2 || rows !in 1..2) return
                    val native = param.result as? Rect ?: return
                    if (native.isEmpty) return
                    val width: Int
                    val height: Int
                    if (columns == 2 && rows == 1 && request.rowHeight != null) {
                        width = native.width()
                        height = request.rowHeight
                    } else {
                        if (request.width <= 0 || request.height <= 0) return
                        // Keep both axes proportional for the 1x2 and 2x2 morphs.
                        val horizontal = request.width.toFloat() / native.width()
                        val vertical = (request.height - native.top).toFloat() / native.height()
                        val ratio = minOf(request.ratio, maxOf(1f, minOf(horizontal, vertical)))
                        width = LauncherGridIconScale.pixelSize(native.width(), ratio)
                        height = LauncherGridIconScale.pixelSize(native.height(), ratio)
                    }
                    if (native.width() != width || native.height() != height) {
                        val left = native.left + (native.width() - width) / 2
                        param.result = Rect(left, native.top, left + width, native.top + height)
                    }
                }
            })
        }
        val sizeScope = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as View
                val updatingDrawable = param.method == update
                val state = if (updatingDrawable) setSize(view) else sizes[view]
                if (state == null) return
                val request = state.morph
                if (updatingDrawable) state.appliedMorph = request
                if (request == null) return
                param.setObjectExtra("cpiMorphScoped", true)
                param.setObjectExtra("cpiPriorMorphSize", morphSize.get())
                morphSize.set(request)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.getObjectExtra("cpiMorphScoped") != true) return
                val prior = param.getObjectExtra("cpiPriorMorphSize") as? MorphSize
                if (prior == null) morphSize.remove() else morphSize.set(prior)
            }
        }
        ModuleHooks.hookMethod(update, sizeScope)
        if (morphBounds != null && bounds != null) ModuleHooks.hookMethod(bounds, sizeScope)
        listOfNotNull(type, oplus).mapNotNull { owner ->
            owner.declaredMethods.firstOrNull {
                it.name == "getInitIconSize" && it.returnType == int &&
                    it.parameterTypes.contentEquals(arrayOf(TypedArray::class.java, int))
            }
        }.forEach { method ->
            ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val view = param.thisObject as View
                    param.result = adjust(view, param.result as Int, explicit = true)?.applied ?: param.result
                }
            })
        }
        oplus?.declaredMethods?.firstOrNull {
            it.name == "setIconSize" && it.parameterTypes.contentEquals(arrayOf(int))
        }?.let { method ->
            ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    val native = param.args[0] as Int
                    param.args[0] = adjust(view, native, explicit = true)?.applied ?: native
                }
            })
        }
        workspaceIconBounds = { view ->
            if (bounds == null || !type.isInstance(view) || !hasWorkspaceLabel(view) ||
                iconVisible?.getBoolean(view) == false || icon.get(view) == null) null
            else runCatching { Rect().also { bounds.invoke(view, size.getInt(view), it) } }.getOrNull()
        }
        refreshIcon = { view ->
            runCatching { refresh(view) }.onFailure {
                GlassLogger.limited("LauncherIconSize", "refresh") { "Native icon refresh unavailable: ${it.message}" }
            }
        }
        val refreshOnLayout = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val view = param.thisObject as View
                refreshIcon?.invoke(view)
                if (large && param.method.name == "onAttachedToWindow") refreshWorkspaceLabel?.invoke(view)
            }
        }
        type.declaredMethods.filter {
            (it.name == "onLayout" && it.parameterCount == 5) || (it.name == "onAttachedToWindow" && it.parameterCount == 0)
        }.forEach { ModuleHooks.hookMethod(it, refreshOnLayout) }
        installLabelHooks(type, ::hasWorkspaceLabel)
    }

    private fun installLabelHooks(type: Class<*>, workspaceLabel: (View) -> Boolean) {
        val textAlpha = type.getDeclaredMethod("setTextAlpha", Float::class.javaPrimitiveType)
        val nativeText = type.getDeclaredField("mTextAlpha").apply { isAccessible = true }
        val labelExtension = runCatching { type.getDeclaredField("mOPlusBtvExtV2").apply { isAccessible = true } }.getOrNull()
        val effectAlpha = runCatching {
            labelExtension?.type?.getMethod("setTextAlphaEntryPoint", Float::class.javaPrimitiveType)
        }.getOrNull()
        val refreshShadow = runCatching { type.getMethod("refreshShadowLayer") }.getOrNull()
        val refreshing = ThreadLocal<View>()

        fun refreshEffects(view: View, alpha: Float) {
            labelExtension?.get(view)?.let { effectAlpha?.invoke(it, alpha) }
            refreshShadow?.invoke(view)
        }

        fun apply(view: View, rebind: Boolean = false) {
            if (!type.isInstance(view)) {
                if (large) {
                    val original = labels.getOrPut(view) { view.alpha }
                    if (original != 0f) view.alpha = 0f
                } else {
                    labels.remove(view)?.let { view.alpha = it }
                }
                return
            }
            val current = nativeText.getFloat(view)
            if (!large && view !in labels) return
            val wanted = labels.getOrPut(view) { current }
            val alpha = if (large) 0f else wanted
            if (!large) labels.remove(view)
            if (!rebind && current == alpha) return
            val previous = refreshing.get()
            refreshing.set(view)
            try {
                textAlpha.invoke(view, alpha)
                if (rebind || alpha == 0f || current == 0f) refreshEffects(view, alpha)
            } finally {
                if (previous == null) refreshing.remove() else refreshing.set(previous)
            }
        }
        refreshLabel = { view -> runCatching { apply(view) } }
        refreshWorkspaceLabel = { view -> if (workspaceLabel(view)) refreshLabel?.invoke(view) }
        ModuleHooks.hookMethod(textAlpha, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as View
                if (refreshing.get() === view || !large || !workspaceLabel(view)) return
                labels[view] = param.args[0] as Float
                if (large) param.args[0] = 0f
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as View
                if (!param.hasThrowable() && refreshing.get() !== view && large && view in labels) {
                    runCatching { refreshEffects(view, 0f) }
                }
            }
        })
        type.declaredMethods.firstOrNull { it.name == "setMultiNodeEnable" && it.parameterCount == 3 }?.let { method ->
            ModuleHooks.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    if (!large || view !in labels) return
                    param.setObjectExtra("cpiRebindLabel", true)
                    param.setObjectExtra("cpiPriorLabel", refreshing.get())
                    refreshing.set(view)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.getObjectExtra("cpiRebindLabel") != true) return
                    val prior = param.getObjectExtra("cpiPriorLabel") as? View
                    if (prior == null) refreshing.remove() else refreshing.set(prior)
                    if (!param.hasThrowable()) runCatching { apply(param.thisObject as View, rebind = true) }
                }
            })
        }
    }
}
