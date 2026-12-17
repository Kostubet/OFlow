package com.cosmod.launcherglass.xposed

import android.app.Activity
import android.content.Context
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.LauncherGridIconScale
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** A private DeviceProfile for the launcher activity. Leave the IDP cache and UX settings alone. */
internal class LauncherIconProfile(loader: ClassLoader) {
    private val launcher = loader.loadClass("com.android.launcher3.Launcher")
    private val idp = loader.loadClass("com.android.launcher3.InvariantDeviceProfile")
    private val profile = loader.loadClass("com.android.launcher3.DeviceProfile")
    private val init = launcher.getDeclaredMethod("initDeviceProfile", idp)
    private val select = idp.getDeclaredMethod("getDeviceProfile", Context::class.java)
    private val current = launcher.getMethod("getDeviceProfile")
    private val dispatch = launcher.getDeclaredMethod("dispatchDeviceProfileChanged")
    private val copy = profile.getDeclaredMethod("copy", Context::class.java)
    private val fields = LauncherProfileFields(profile)
    private var activity = WeakReference<Activity>(null)
    private var invariant = WeakReference<Any>(null)
    private var refreshing = false
    private val selecting = ThreadLocal<Activity>()
    private val building = ThreadLocal<Resize>()

    private class Resize(val original: Any, val width: Int, val height: Int, val gap: Int) {
        var appliedTo: Any? = null
        var target = 0
        var drawerTarget = 0
    }

    init {
        check(init.returnType == Void.TYPE && listOf(select, current, dispatch, copy).all { it.returnType == profile })
    }

    fun install(onProfileChanged: (Activity) -> Unit) {
        // Both versions publish layout_icon_size BEFORE this call and build the cell, hotseat,
        // drawer and folder parameters AFTER it. Only touch the fresh IconParam inside our copy.
        ModuleHooks.hookMethod(fields.prepare, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val request = building.get() ?: return
                val icon = param.thisObject
                if (request.appliedTo != null || icon === request.original) return
                // A copy may itself have a resized source. Its newly constructed IconParam
                // has just read LauncherIconConfig, so this is always the unscaled UX value.
                val stock = fields.size.getInt(icon)
                val label = fields.labelHeight.getInt(icon) + fields.labelPadding.getInt(icon)
                fun target(appearance: Int) = LauncherGridIconScale.pixelSize(
                    stock, LauncherIconSize.percent, appearance, request.width, request.height, label, request.gap,
                )
                request.drawerTarget = target(100)
                request.target = if (LauncherIconSize.large) target(DesktopAppearance.LARGE_ICON_PERCENT)
                    else request.drawerTarget
                fields.size.setInt(icon, request.target)
                request.appliedTo = icon
            }
        })
        // ColorOS can also assign copy(activity) directly on a configuration change or
        // when leaving multi-window. These paths bypass Launcher.initDeviceProfile.
        ModuleHooks.hookMethod(copy, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (building.get() != null || !LauncherIconSize.active) return
                val owner = activity.get() ?: return
                if (param.args[0] !== owner || owner.isInMultiWindowMode) return
                val request = request(owner, param.thisObject) ?: return
                param.setObjectExtra("externalCopy", request)
                building.set(request)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val request = param.getObjectExtra("externalCopy") as? Resize ?: return
                building.remove()
                if (param.hasThrowable()) return
                val result = param.result ?: return
                val owner = param.args[0] as Activity
                runCatching { finish(request, result) }.onSuccess {
                    owner.window.decorView.post {
                        if (!owner.isDestroyed && runCatching { current.invoke(owner) === result }.getOrDefault(false)) {
                            onProfileChanged(owner)
                        }
                    }
                }.onFailure { failure("copy", it) }
            }
        })
        ModuleHooks.hookMethod(select, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val owner = selecting.get() ?: return
                if (param.hasThrowable() || param.args[0] !== owner || building.get() != null ||
                    !LauncherIconSize.active || owner.isInMultiWindowMode) return
                val stock = param.result ?: return
                runCatching { resize(owner, stock) }.onSuccess { resized ->
                    if (resized != null) param.result = resized
                }.onFailure { failure("copy", it) }
            }
        })
        // Keep only weak lifecycle references while the module is disabled so that the first
        // change after enabling it can rebind the launcher that is already on screen.
        XposedBridge.hookMethod(init, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject as Activity
                param.setObjectExtra("previousSelector", selecting.get())
                selecting.set(owner)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val previous = param.getObjectExtra("previousSelector") as? Activity
                if (previous == null) selecting.remove() else selecting.set(previous)
                if (param.hasThrowable()) return
                val owner = param.thisObject as Activity
                val existing = activity.get() === owner
                activity = WeakReference(owner)
                invariant = WeakReference(param.args[0])
                if (existing && !refreshing && LauncherIconSize.active) onProfileChanged(owner)
            }
        })
    }

    private fun request(owner: Activity, stock: Any): Resize? {
        val icon = fields.icons.get(stock) ?: return null
        val cells = fields.cells.get(stock) ?: return null
        val width = fields.width.getInt(cells)
        val height = fields.height.getInt(cells)
        if (width <= 0 || height <= 0) return null
        val gap = owner.resources.displayMetrics.density.roundToInt()
        return Resize(icon, width, height, gap)
    }

    private fun resize(owner: Activity, stock: Any): Any? {
        val request = request(owner, stock) ?: return null
        val result = try {
            building.set(request)
            copy.invoke(stock, owner)
        } finally {
            building.remove()
        } ?: return null
        check(result !== stock)
        finish(request, result)
        return result
    }

    private fun finish(request: Resize, result: Any) {
        check(request.appliedTo != null && request.appliedTo === fields.icons.get(result))
        check(fields.size.getInt(request.appliedTo) == request.target)
        // The large, label-free appearance is specific to the desktop.
        if (request.drawerTarget != request.target) {
            fields.drawerSize.setInt(fields.drawer.get(result), request.drawerTarget)
        }
    }

    fun refresh(): Activity? {
        val owner = activity.get()?.takeUnless { it.isDestroyed || it.isFinishing } ?: return null
        val source = invariant.get() ?: return null
        if (refreshing) return null
        refreshing = true
        try {
            init.invoke(owner, source)
            dispatch.invoke(owner)
        } catch (error: Throwable) {
            failure("refresh", error)
        } finally {
            refreshing = false
        }
        return owner
    }

    fun owns(owner: Activity): Boolean = activity.get() === owner

    fun size(owner: Activity, drawer: Boolean): Int {
        val dp = current.invoke(owner)
        return if (drawer) fields.drawerSize.getInt(fields.drawer.get(dp))
        else fields.size.getInt(fields.icons.get(dp))
    }

    private fun failure(step: String, error: Throwable) {
        GlassLogger.limited("LauncherIconSize", step) { "Profile $step unavailable: ${error.cause ?: error}" }
    }
}

/** Match all three layout classes together before touching obfuscated ColorOS fields. */
internal class LauncherProfileFields(profile: Class<*>) {
    val icons: Field = profile.getDeclaredField("mIconParam")
    val cells: Field = profile.getDeclaredField("mCellLayoutParam")
    val drawer: Field = profile.getDeclaredField("mAllAppsParam")
    private val prepareName = when (Triple(icons.type.name, cells.type.name, drawer.type.name)) {
        Triple("com.android.launcher.layoutparam.IconParam", "com.android.launcher.layoutparam.CellLayoutParam",
            "com.android.launcher.layoutparam.AllAppsParam") -> "updateDrawablePaddingAndCell" // 16.6.20
        Triple("j4.j", "j4.e", "j4.a") -> "o" // 17.3.12
        Triple("ip4", "p02", "jd") -> "l" // 17.5.5
        else -> error("Unknown IconParam ${icons.type.name}")
    }
    private val compact = prepareName.length == 1

    private fun Field.number(name: String, shortName: String): Field =
        type.getDeclaredField(if (compact) shortName else name).apply {
            check(type == Int::class.javaPrimitiveType)
            isAccessible = true
        }

    val size = icons.number("iconSizePx", "d")
    val labelHeight = icons.number("mIconTextHeight", "i")
    val labelPadding = icons.number("iconDrawablePaddingPx", "k")
    val width = cells.number("cellWidthPx", "e")
    val height = cells.number("cellHeightPx", "f")
    val drawerSize = drawer.number("allAppsIconSizePx", "l")
    val prepare: Method = icons.type.getDeclaredMethod(prepareName)
        .apply { check(returnType == Void.TYPE) }
}
