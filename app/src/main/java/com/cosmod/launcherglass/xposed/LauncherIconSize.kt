package com.cosmod.launcherglass.xposed

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.util.WeakHashMap

/** New icons take their size directly from ColorOS. Rebind only views cached across a profile change. */
internal object LauncherIconSize {
    private val labels = WeakHashMap<View, Float>()
    private var refreshLabel: ((View) -> Unit)? = null
    private var profile: LauncherIconProfile? = null
    private var rebind: ((Activity, Boolean) -> Unit)? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    internal var percent = 100
        private set
    internal var large = false
        private set
    internal val active get() = percent != 100 || large

    fun onSettingsChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(::onSettingsChanged)
            return
        }
        val nextPercent = if (PrefsHelper.enabled) PrefsHelper.launcherIconSize else 100
        val nextLarge = PrefsHelper.enabled && PrefsHelper.desktopLargeIcons
        if (percent == nextPercent && large == nextLarge) return
        val animate = PrefsHelper.enabled && large != nextLarge
        percent = nextPercent
        large = nextLarge
        val owner = profile?.refresh() ?: return
        rebind?.invoke(owner, animate)
    }

    internal fun updateContainerLabel(view: View?) {
        if (view != null) refreshLabel?.invoke(view)
    }

    fun install(loader: ClassLoader) {
        val bubble = XposedHelpers.findClassIfExists("com.android.launcher3.BubbleTextView", loader) ?: return
        LauncherContainerSize.install(loader)
        runCatching {
            val contract = LauncherIconProfile(loader)
            val hotseat = runCatching { LauncherHotseatSize(loader) }.onFailure {
                GlassLogger.limited("LauncherIconSize", "dockContract") { "Using stock dock: ${it.message}" }
            }.getOrNull()
            installBubbleSize(bubble, contract, hotseat)
            contract.install { owner ->
                owner.window.decorView.post {
                    if (!owner.isDestroyed && !owner.isFinishing && active) rebind?.invoke(owner, false)
                }
            }
            profile = contract
            GlassLogger.i("LauncherIconSize", "Native ColorOS icon profile loaded")
        }.onFailure {
            GlassLogger.e("LauncherIconSize", "Launcher icon profile unavailable", it)
        }
    }

    private fun installBubbleSize(type: Class<*>, contract: LauncherIconProfile, hotseat: LauncherHotseatSize?) {
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val display = field("mDisplay")
        val activity = field("mActivity")
        val size = field("mIconSize")
        val icon = field("mIcon")
        val iconVisible = field("mIsIconVisible")
        val workspace = XposedHelpers.getStaticIntField(type, "DISPLAY_WORKSPACE")
        val drawer = XposedHelpers.getStaticIntField(type, "DISPLAY_ALL_APPS")
        val applyDrawable = type.getMethod("applyCompoundDrawables", Drawable::class.java)
        val bounds = type.getDeclaredMethod("getIconBounds", Int::class.javaPrimitiveType, Rect::class.java)
        val attached = type.getDeclaredMethod("onAttachedToWindow")
        val resized = WeakHashMap<View, Boolean>()

        fun isWorkspace(view: View): Boolean =
            display.getInt(view) == workspace && !LauncherContainerSize.isNestedIcon(view)

        fun sync(view: View, owner: Activity, dockSize: Int?) {
            if (activity.get(view) !== owner) return
            val inDrawer = display.getInt(view) == drawer
            if (!inDrawer && !isWorkspace(view)) return
            if (!inDrawer) refreshLabel?.invoke(view)
            val inDock = !inDrawer && DockMaterial.containingDock(view) != null
            // Dock animations own the transient size. Only update it on an explicit profile rebind.
            val target = if (inDock) dockSize ?: return else contract.size(owner, inDrawer)
            if (target <= 0) return
            if (active) resized[view] = true else resized.remove(view)
            if (size.getInt(view) != target) {
                size.setInt(view, target)
                // Never replace the transparent placeholder used during a launch animation.
                if (iconVisible.getBoolean(view)) {
                    (icon.get(view) as? Drawable)?.let { applyDrawable.invoke(view, it) }
                }
                view.requestLayout()
                view.invalidate()
            }
        }

        fun collect(view: View, items: MutableList<View>) {
            if (type.isInstance(view) || LauncherContainerSize.isContainer(view)) {
                items.add(view)
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i), items)
            }
        }

        rebind = { owner, animate ->
            val root = owner.window.decorView
            val items = ArrayList<View>()
            collect(root, items)
            val transition = if (animate) LauncherSizeTransition.capture(items) { view ->
                runCatching {
                    if (!type.isInstance(view)) LauncherContainerSize.animationBounds(view)
                    else if (!isWorkspace(view) || !iconVisible.getBoolean(view) || icon.get(view) == null) null
                    else Rect().also { bounds.invoke(view, size.getInt(view), it) }
                }.getOrNull()
            } else null
            if (!large) labels.keys.weakSnapshot().forEach { refreshLabel?.invoke(it) }
            val dockSize = hotseat?.refresh(owner) ?: 0
            items.forEach { view ->
                runCatching {
                    if (type.isInstance(view)) sync(view, owner, dockSize)
                    else {
                        if (DockMaterial.containingDock(view) != null) hotseat?.resizeFolder(view, dockSize)
                        LauncherContainerSize.refresh(view)
                    }
                }.onFailure {
                    GlassLogger.limited("LauncherIconSize", "refresh") { "Native icon refresh unavailable: ${it.message}" }
                }
            }
            root.requestLayout()
            transition?.let(LauncherSizeTransition::start)
        }
        ModuleHooks.hookMethod(attached, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val view = param.thisObject as View
                if (!active && view !in resized && view !in labels) return
                val owner = activity.get(view) as? Activity ?: return
                if (!contract.owns(owner)) return
                runCatching { sync(view, owner, null) }
            }
        })
        installLabelHooks(type, ::isWorkspace)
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
