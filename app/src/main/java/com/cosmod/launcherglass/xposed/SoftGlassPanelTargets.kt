// Native drawable ownership follows the ONextBox panel adapter.
// SPDX-License-Identifier: GPL-3.0-only
package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Looper
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/** Carries the native track identity through the wrapper that draws its material. */
internal class SoftGlassPanelTargets(
    private val active: (Kind) -> Boolean,
    private val notificationHost: (View) -> Boolean,
    private val selectedEnabled: () -> Boolean,
    private val drawStandaloneTiles: () -> Boolean,
    private val drawSelected: (Canvas, Drawable, Owner, Int, Float, ColorFilter?, Drawable?) -> Boolean,
    private val fallback: (Canvas, Drawable, Owner) -> Unit
) {
    enum class Kind(val role: Float) {
        SEEK_TRACK(9f), VOLUME_PANEL(2f), VOLUME_MORE(6f), FILL(-1f), CONTROL_TILE(1f), NOTIFICATION(0f)
    }

    class Owner(val kind: Kind, host: View?, val radius: Float, private val contour: Method? = null,
        val tile: Boolean = false, private val contourField: Field? = null, val nativeMask: Boolean = false,
        private val radiusGetter: Method? = null) {
        fun path(drawable: Drawable) = (contour?.invoke(drawable) ?: contourField?.get(drawable)) as? Path
        fun cornerRadius(drawable: Drawable) = (radiusGetter?.invoke(drawable) as? Number)?.toFloat() ?: radius
        val view = WeakReference(host)
    }

    private val owners = Collections.synchronizedMap(WeakHashMap<Drawable, Owner>())
    private val tileOwners = Collections.synchronizedMap(WeakHashMap<Drawable, Owner>())
    private val tileSelections = WeakHashMap<Drawable, ControlTileFill>()
    private val renderedTileTypes = HashSet<Class<*>>()
    private data class TileFlags(val active: Int, val inactive: Int, val unavailable: Int, val inoperable: Int)
    private var tileFlags: TileFlags? = null
    private class Draw(val owner: Owner, val nested: Draw?, var rendered: Boolean = false)
    private val drawing = ThreadLocal<Draw>()
    private val hooked = mutableSetOf<Method>()
    var supportsVolume = false
        private set

    fun invalidateChanged(changed: (Kind) -> Boolean) {
        val affected = synchronized(owners) {
            owners.entries.filter { changed(it.value.kind) }.map { it.key to it.value.view }
        }
        val tiles = if (changed(Kind.CONTROL_TILE)) synchronized(tileOwners) {
            tileOwners.entries.map { it.key to it.value.view }
        } else emptyList()
        for ((drawable, view) in affected + tiles) {
            drawable.invalidateSelf()
            if (drawable.callback == null) view.get()?.invalidate()
        }
    }

    fun current() = drawing.get()?.owner

    fun isTile(drawable: Drawable, host: View?): Boolean = tileSelection(drawable, host) != null

    private fun tileSelection(drawable: Drawable, host: View?): Boolean? {
        val flags = tileFlags ?: return null
        tileSelection(drawable.state, flags)?.let { return it }
        var view = host
        repeat(8) {
            val parent = view ?: return null
            tileSelection(parent.drawableState, flags)?.let { return it }
            view = parent.parent as? View
        }
        return null
    }

    private fun tileSelection(state: IntArray, flags: TileFlags): Boolean? = when {
        flags.active in state -> true
        flags.inactive in state || flags.unavailable in state || flags.inoperable in state -> false
        else -> null
    }
    fun nativeDrawn(owner: Owner) {
        var current = drawing.get()
        while (current != null && current.owner.sameTrack(owner)) {
            current.rendered = true
            current = current.nested
        }
    }

    private fun Owner.sameTrack(other: Owner): Boolean =
        this === other || (kind == other.kind && view.get()?.let { it === other.view.get() } == true)

    fun owner(drawable: Drawable): Owner? {
        var link: Drawable? = drawable
        repeat(12) {
            val node = link ?: return current()
            owners[node]?.let { return it }
            link = node.callback as? Drawable
        }
        return current()
    }

    fun install(loader: ClassLoader, legacyControl: Boolean = false) {
        val qs = find(loader, "com.oplus.systemui.qs.base.util.QsSeekBarBlurManager")
        qs?.declaredMethods?.forEach { method ->
            val kind = when (method.name) {
                "getSeekBarBackground", "applySeekBarBgBlurConfig" -> Kind.SEEK_TRACK
                "getSeekBarActiveDrawable", "applySeekBarActiveBlurConfig" -> Kind.FILL
                else -> return@forEach
            }
            val factory = Drawable::class.java.isAssignableFrom(method.returnType)
            val arg = method.parameterTypes.indexOfFirst { Drawable::class.java.isAssignableFrom(it) }
            if (!factory && arg < 0) return@forEach
            hook(method, resolve = { param ->
                val old = if (factory) null else (param.args[arg] as? Drawable)?.let(owners::get)
                val view = param.args.firstOrNull { it is View } as? View ?: old?.view?.get()
                val target = Owner(kind, view, (param.args.getOrNull(2) as? Float) ?: old?.radius ?: 0f)
                if (!factory) (param.args[arg] as? Drawable)?.let { owners[it] = target }
                target
            }, remember = factory)
        }
        val factory = if (legacyControl) null else find(loader, "com.oplus.systemui.volume.utils.material.VolumeSurfaceFactory")
        val create = factory?.declaredMethods?.singleOrNull {
            it.name == "createContent" && it.parameterCount == 1 && Drawable::class.java.isAssignableFrom(it.returnType)
        }
        if (create != null) {
            val request = create.parameterTypes[0]
            val kind = request.getMethod("getKind")
            val corner = request.getMethod("getCorner")
            val radius = corner.returnType.getMethod("getCornerRadius")
            val host = request.methods.firstOrNull { it.name == "getHost" && it.parameterCount == 0 &&
                View::class.java.isAssignableFrom(it.returnType) }
            hook(create, resolve = { param ->
                val spec = param.args[0] ?: return@hook null
                val name = (kind.invoke(spec) as? Enum<*>)?.name
                val view = host?.invoke(spec) as? View
                val role = when (name) {
                    "BAR_PROGRESS" -> Kind.FILL
                    "BAR_BACKGROUND", "PANEL_BACKGROUND", "SETTINGS_BUTTON" -> Kind.VOLUME_PANEL
                    "SIDE_ACCESSORY" -> if (view != null && view.id > 0 &&
                        view.resources.getResourceEntryName(view.id) == "more_row_stream_ll") Kind.VOLUME_MORE else Kind.VOLUME_PANEL
                    else -> return@hook null
                }
                Owner(role, view, (radius.invoke(corner.invoke(spec)) as Number).toFloat())
            }, remember = true)
            supportsVolume = true
        }
        installShadeTargets(loader, legacyControl)
        if (supportsVolume) {
            hookDraw(LayerDrawable::class.java.getDeclaredMethod("draw", Canvas::class.java))
            hookDraw(android.graphics.drawable.GradientDrawable::class.java.getDeclaredMethod("draw", Canvas::class.java))
        }
    }

    private fun installShadeTargets(loader: ClassLoader, legacyControl: Boolean) {
        runCatching {
            val flags = loader.loadClass("com.oplus.systemui.qs.base.res.model.TileViewFlag")
            val attr = flags.getDeclaredMethod("getAttr")
            fun flag(name: String) = (attr.invoke(flags.getDeclaredField(name).get(null)) as Int).also { check(it > 0) }
            tileFlags = TileFlags(flag("Active"), flag("Inactive"), flag("Unavailable"), flag("Inoperable"))
        }.onFailure { GlassLogger.limited("SoftGlass", "tileFlags") { "Tile flags unavailable: ${it.javaClass.simpleName}" } }
        val proxy = find(loader, "com.oplusos.systemui.common.blurability.ViewBlurProxy") ?: return
        val view = proxy.getDeclaredMethod("getView")
        val config = proxy.getDeclaredMethod("getBlurConfig")
        val radius = config.returnType.getDeclaredMethod("getCornerRadius")
        val auto = find(loader, "com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable")
        if (auto != null) {
            val getProxy = auto.getDeclaredMethod("getViewBlurProxy")
            hook(auto.getDeclaredMethod("draw", Canvas::class.java), drawingMethod = true, resolve = { param ->
                val drawable = param.thisObject as Drawable
                val known = owners[drawable]
                if (known != null) return@hook known.takeIf { active(it.kind) }
                if (!active(Kind.CONTROL_TILE)) return@hook null
                val native = getProxy.invoke(drawable) ?: return@hook null
                val host = view.invoke(native) as? View ?: return@hook null
                var parent: View? = host
                while (parent != null && !parent.javaClass.name.startsWith("com.oplus.systemui.qs.")) {
                    parent = parent.parent as? View
                }
                if (parent == null) return@hook null
                val tile = isTile(drawable, host)
                if (legacyControl && !tile) return@hook null
                Owner(Kind.CONTROL_TILE, host, radius.invoke(config.invoke(native)) as Float, tile = tile).also {
                    owners[drawable] = it
                }
            })
        }

        val fluid = find(loader, "com.oplus.systemui.qs.base.res.drawable.FluidGlassTileDrawable")
        val builder = find(loader, "com.oplus.systemui.qs.base.res.drawable.FluidGlassTileDrawable\$Builder")
        val gradient = find(loader, "com.oplus.systemui.qs.base.res.drawable.GradientTileDrawable")
        if (fluid != null && builder != null && gradient != null) {
            val build = builder.getDeclaredMethod("build", View::class.java, Boolean::class.javaPrimitiveType, Int::class.javaObjectType)
            val fill = fluid.declaredFields.single { it.type == gradient }.apply { isAccessible = true }
            val corner = gradient.getMethod("getCornerRadius")
            val path = gradient.getMethod("getPath")
            XposedBridge.hookMethod(build, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val drawable = param.result?.takeIf(fluid::isInstance) ?: return
                    val host = param.args[0] as? View ?: return
                    val background = fill.get(drawable) as? Drawable ?: return
                    owners[background] = Owner(Kind.CONTROL_TILE, host, corner.invoke(background) as Float, path,
                        tile = true, radiusGetter = corner)
                }
            })
        }
        if (gradient != null) {
            // Only the fill is replaced. FluidGlass draws its contour and highlight separately.
            val draw = gradient.getDeclaredMethod("draw", Canvas::class.java)
            hook(draw, drawingMethod = true, resolve = { param ->
                val drawable = param.thisObject as Drawable
                val owner = owners[drawable] ?: if (drawStandaloneTiles()) tileOwners[drawable] else null
                owner?.takeIf { active(it.kind) }
            })
            installSelectedFill(loader, gradient, draw, isGradient = true, legacyControl, config)
        }
        find(loader, "com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable")?.let {
            installSelectedFill(loader, it, it.getDeclaredMethod("draw", Canvas::class.java), isGradient = false,
                legacyControl, config)
        }

        if (legacyControl) return
        val backends = listOf(
            "com.oplusos.systemui.common.blurability.platformblur.PlatformBlurDrawable",
            "com.oplusos.systemui.common.blurability.wallpaper.BlendWallpaperBlurDrawable",
            "com.oplusos.systemui.common.blurability.staticblur.StaticBlurDrawable",
        ).mapNotNull { find(loader, it) }
        if (backends.isEmpty()) return
        backends.forEach { hookDraw(it.getDeclaredMethod("draw", Canvas::class.java)) }
        XposedBridge.hookMethod(proxy.getDeclaredMethod("getBlurDrawable", Drawable::class.java), object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val drawable = param.result as? Drawable ?: return
                if (owners.containsKey(drawable) || backends.none { it.isInstance(drawable) }) return
                val host = view.invoke(param.thisObject) as? View ?: return
                if (!notificationHost(host)) return
                owners[drawable] = Owner(Kind.NOTIFICATION, host, radius.invoke(config.invoke(param.thisObject)) as Float)
            }
        })
    }

    private fun installSelectedFill(loader: ClassLoader, type: Class<*>, draw: Method, isGradient: Boolean,
        legacyControl: Boolean, blurConfig: Method) {
        runCatching {
            val animator = type.getDeclaredField("animator").apply { isAccessible = true }
            val deforming = type.getMethod("isDeforming")
            val gradientColor = if (isGradient) type.getDeclaredField("colorDrawable").apply { isAccessible = true } else null
            val targetColor = if (isGradient) type.getDeclaredField("currentColor").apply { isAccessible = true } else null
            val maskColor = if (isGradient) null else type.getDeclaredField("maskColor").apply { isAccessible = true }
            val nativePath = if (legacyControl) null else type.getMethod("getPath")
            val pathField = if (legacyControl) type.getDeclaredField("path").apply { isAccessible = true } else null
            val corner = type.getMethod("getCornerRadius")
            val mixConfig = if (isGradient) null else type.getDeclaredField("currentConfig").apply { isAccessible = true }
            val mixTargetColor = mixConfig?.type?.getMethod("getSecond")
            val mixChildProxy = if (isGradient) null else type.getDeclaredField("autoBlurDrawable").type
                .getDeclaredMethod("getViewBlurProxy")
            val platformMix = if (isGradient) null else blurConfig.returnType.getDeclaredMethod("getPlatformMixConfig")
            val noMix = if (isGradient) null else loader.loadClass("${platformMix!!.returnType.name}\$None")
                .getDeclaredField("INSTANCE").get(null)
            val builder = find(loader, type.name + "\$Builder")
            builder?.declaredMethods?.singleOrNull { it.name == "build" && it.returnType == type }?.let { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.args[0] as? View ?: return
                        val drawable = param.result as? Drawable ?: return
                        tileOwners[drawable] = Owner(Kind.CONTROL_TILE, view, corner.invoke(drawable) as Float,
                            nativePath, tile = true, contourField = pathField, nativeMask = !isGradient,
                            radiusGetter = corner)
                    }
                })
            }
            XposedBridge.hookMethod(draw, object : XC_MethodHook(PRIORITY_HIGHEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!selectedEnabled() || Looper.myLooper() != Looper.getMainLooper()) return
                    val drawable = param.thisObject as Drawable
                    val owner = owners[drawable] ?: tileOwners[drawable] ?: run {
                        val host = tileHost(drawable) ?: return
                        Owner(Kind.CONTROL_TILE, host, corner.invoke(drawable) as Float, nativePath,
                            tile = true, contourField = pathField, nativeMask = !isGradient, radiusGetter = corner)
                            .also { tileOwners[drawable] = it }
                    }
                    val host = owner.view.get() ?: return
                    val activeState = tileSelection(drawable, host) ?: return
                    val existing = tileSelections[drawable]
                    if (!activeState && existing?.hasSelection != true) {
                        if (existing == null) tileSelections[drawable] = ControlTileFill(initiallyActive = false)
                        return
                    }
                    runCatching {
                        val nativeAnimation = animator.get(drawable) as ValueAnimator
                        val progress = if (nativeAnimation.isRunning) nativeAnimation.animatedFraction else null
                        val fill = existing ?: ControlTileFill(initiallyActive = activeState)
                            .also { tileSelections[drawable] = it }
                        val selection = fill.selection(activeState, progress)
                        if (selection <= 0f) {
                            return
                        }
                        if (!isGradient && deforming.invoke(drawable) == true) return
                        val useTarget = activeState && !fill.toggling
                        val stock = gradientColor?.get(drawable) as? ColorDrawable
                        val color = if (stock != null) {
                            if (useTarget) applyTileAlpha(targetColor!!.getInt(drawable), drawable.alpha) else stock.color
                        } else {
                            val mask = if (useTarget) {
                                mixTargetColor!!.invoke(mixConfig.get(drawable)) as Int
                            } else maskColor!!.getInt(drawable)
                            applyTileAlpha(mask, drawable.alpha)
                        }
                        val canvas = param.args[0] as Canvas
                        // The native child keeps its blur and stroke. Only the animated color mask is replaced.
                        val underlay = if (!isGradient && (progress != null || Color.alpha(color) == 0)) {
                            val child = (drawable as DrawableWrapper).drawable
                            val native = child?.let { mixChildProxy!!.invoke(it) }
                            child?.takeIf { native != null && platformMix!!.invoke(blurConfig.invoke(native)) !== noMix }
                        } else null
                        if (drawSelected(canvas, drawable, owner, color, selection, stock?.colorFilter, underlay)) {
                            param.result = null
                            if (renderedTileTypes.add(type)) {
                                GlassLogger.i("SoftGlass", "Selected control tile fill applied: ${type.simpleName}")
                            }
                        }
                    }.onFailure { error ->
                        GlassLogger.limited("SoftGlass", "selectedTile") { "Native tile fill retained: ${error.javaClass.simpleName}" }
                    }
                }
            })
        }.onFailure { error ->
            GlassLogger.limited("SoftGlass", "tileFillContract") { "Tile fill contract unavailable: ${error.javaClass.simpleName}" }
        }
    }

    private fun tileHost(drawable: Drawable): View? {
        var callback = drawable.callback
        repeat(8) {
            val host = callback as? View
            if (host != null) {
                var parent: View? = host
                repeat(5) {
                    val current = parent ?: return null
                    if (current.javaClass.name.startsWith("com.oplus.systemui.qs.")) return host
                    parent = current.parent as? View
                }
                return null
            }
            callback = (callback as? Drawable)?.callback ?: return null
        }
        return null
    }

    private fun applyTileAlpha(color: Int, alpha: Int): Int {
        val effectiveAlpha = (Color.alpha(color) * (alpha + (alpha shr 7))) shr 8
        return (color and 0x00ffffff) or (effectiveAlpha shl 24)
    }

    private fun hookDraw(method: Method) = hook(method, drawingMethod = true, resolve = { param ->
        owners[param.thisObject as Drawable]?.takeIf { active(it.kind) }
    })

    private fun hook(method: Method, resolve: (XC_MethodHook.MethodHookParam) -> Owner?,
        remember: Boolean = false, drawingMethod: Boolean = false) {
        if (!hooked.add(method)) return
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val owner = runCatching { resolve(param) }.onFailure { error ->
                    GlassLogger.limited("SoftGlass", "panelTarget") { "Stock slider target retained: ${error.javaClass.simpleName}" }
                }.getOrNull() ?: return
                val draw = Draw(owner, drawing.get())
                param.setObjectExtra("softPanelDraw", draw)
                drawing.set(draw)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val draw = param.getObjectExtra("softPanelDraw") as? Draw ?: return
                val previous = draw.nested
                if (previous == null) drawing.remove() else drawing.set(previous)
                if (param.hasThrowable()) return
                if (remember) (param.result as? Drawable)?.let { owners[it] = draw.owner }
                if (drawingMethod && !draw.rendered && draw.owner.kind != Kind.FILL && previous == null) {
                    runCatching { fallback(param.args[0] as Canvas, param.thisObject as Drawable, draw.owner) }
                        .onFailure { error -> GlassLogger.limited("SoftGlass", "sliderFallback") {
                            "Native track retained: ${error.javaClass.simpleName}" } }
                }
            }
        })
    }

    private fun find(loader: ClassLoader, name: String) = runCatching { loader.loadClass(name) }.getOrNull()
}
