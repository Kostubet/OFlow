package com.cosmod.launcherglass.xposed

import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.graphics.Rect
import android.view.View
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member
import java.util.WeakHashMap

/** Adjusts the stock blur proxy when ColorOS binds a tile background or a setting changes. */
internal class ShadeTileNativeBlur(loader: ClassLoader) {
    private val wrapper = loader.loadClass("com.oplus.systemui.qs.base.res.drawable.TileDrawableWrapper")
    private val auto = loader.loadClass("com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable")
    private val getProxy = auto.gridMethod("getViewBlurProxy")
    private val proxy = getProxy.returnType
    private val getView = proxy.gridMethod("getView")
    private val getConfig = proxy.gridMethod("getBlurConfig")
    private val getRadius = getConfig.returnType.gridMethod("getBlurRadius")
    private val setRadius = getConfig.returnType.gridMethod("setBlurRadius", Int::class.javaPrimitiveType!!)
    private val applyConfig = proxy.gridMethod("applyBlurConfig")
    private val mixDrawables = listOf(
        "com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable",
        "com.oplus.systemui.plugins.drawable.MixColorPluginDrawable",
    ).mapNotNull { name ->
        runCatching { loader.loadClass(name).getDeclaredField("autoBlurDrawable").apply { isAccessible = true } }
            .getOrNull()?.takeIf { auto.isAssignableFrom(it.type) }
    }

    private val resizeableTile = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.OplusQSResizeableTileView")
    private val tileBg = resizeableTile.gridMethod("getBg")
    private val unifiedBackgrounds = listOf(
        "com.oplus.systemui.qs.base.tile.OplusQSTileBaseView",
        "com.oplus.systemui.qs.base.tile.OplusQSHighlightTileView",
    ).mapNotNull { name ->
        runCatching { loader.loadClass(name).getDeclaredField("mBg").apply { isAccessible = true } }.getOrNull()
    }
    private val mediaBackground = runCatching {
        val media = loader.loadClass("com.oplus.systemui.qs.media.OplusQsBaseMediaPanelView")
        val tags = loader.loadClass("com.oplus.systemui.qs.base.res.util.ViewTagUtils")
        media.gridMethod("getBg") to tags.gridMethod("getSepQSViewTag", View::class.java)
    }.getOrNull()

    private class Radius(var stock: Int, var effective: Int)
    private val proxies = WeakHashMap<Any, Radius>()
    private var percent = ShadeGlassSettings.NATIVE_TILE_BLUR_DEFAULT

    init {
        check(mixDrawables.isNotEmpty())
        XposedBridge.hookMethod(wrapper.gridMethod("setDrawable", Drawable::class.java), object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val leaf = param.args[0] as? Drawable ?: return
                val mix = mixDrawables.firstOrNull { it.declaringClass.isInstance(leaf) } ?: return
                val holder = param.thisObject as DrawableWrapper
                val background = (holder.callback as? LayerDrawable) ?: holder
                val host = background.callback as? View ?: return
                if (host.background !== background) return
                runCatching {
                    if (!ownedBackground(host)) return
                    val target = getProxy.invoke(mix.get(leaf)) ?: return
                    if (getView.invoke(target) !== host) return
                    apply(target)
                }.onFailure { error ->
                    GlassLogger.limited("ShadeGlass", "native-tile-bind") { "Native tile blur binding: $error" }
                }
            }
        })
        runCatching { installSliderBindings(loader) }.onFailure { error ->
            GlassLogger.limited("ShadeGlass", "native-slider-blur") { "Native slider blur contract: $error" }
        }
    }

    private fun installSliderBindings(loader: ClassLoader) {
        val seekBar = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar")
        val controls = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout")
        val qsRoot = loader.loadClass("com.oplus.systemui.plugins.qs.OplusQSRootView")
        val combined = loader.loadClass("com.oplus.systemui.plugins.qs.widget.OplusQsBrightnessVolumeLayout")
        val manager = loader.loadClass("com.oplus.systemui.qs.base.util.QsSeekBarBlurManager")
        val flags = Boolean::class.javaPrimitiveType!!
        val float = Float::class.javaPrimitiveType!!
        val binding = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val host = param.args[0] as? View ?: return
                val drawable = param.result?.takeIf(auto::isInstance) ?: return
                if (!seekBar.isInstance(host)) return
                var parent = host.parent as? View
                var foundToggle = false
                while (parent != null && !qsRoot.isInstance(parent) && !combined.isInstance(parent)) {
                    if (controls.isInstance(parent)) foundToggle = true
                    parent = parent.parent as? View
                }
                if (parent == null || !foundToggle) return
                runCatching {
                    val target = getProxy.invoke(drawable) ?: return
                    if (getView.invoke(target) === host) apply(target)
                }.onFailure { error ->
                    GlassLogger.limited("ShadeGlass", "native-slider-bind") { "Native slider blur binding: $error" }
                }
            }
        }
        runCatching {
            val deoptimize = XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
            seekBar.declaredMethods.filter { it.name == "onDraw" || it.name == "drawActiveMixColorTrack" }
                .forEach { deoptimize.invoke(null, it) }
        }
        for (name in listOf("getSeekBarBackground", "getSeekBarActiveDrawable")) {
            runCatching {
                XposedBridge.hookMethod(manager.gridMethod(name, View::class.java, Rect::class.java,
                    float, float, flags, flags, float), binding)
            }.onFailure { error ->
                GlassLogger.limited("ShadeGlass", name) { "Native slider blur contract for $name: $error" }
            }
        }
    }

    fun update(next: Int) {
        val level = next.coerceIn(ShadeGlassSettings.nativeTileBlurRange)
        if (percent == level) return
        percent = level
        for (target in proxies.keys.toList()) runCatching { apply(target) }.onFailure { error ->
            GlassLogger.limited("ShadeGlass", "native-tile-update") { "Native tile blur update: $error" }
        }
    }

    fun diagnostics() = "native tile blur=$percent%, targets=${proxies.size}"

    private fun ownedBackground(host: View): Boolean {
        var view = host.parent as? View
        while (view != null) {
            if (resizeableTile.isInstance(view)) return tileBg.invoke(view) === host
            for (field in unifiedBackgrounds) {
                if (field.declaringClass.isInstance(view)) return field.get(view) === host
            }
            val media = mediaBackground
            if (media != null && media.first.declaringClass.isInstance(view)) {
                return media.first.invoke(view) === host && media.second.invoke(null, view) == true
            }
            view = view.parent as? View
        }
        return false
    }

    private fun apply(target: Any) {
        val config = getConfig.invoke(target) ?: return
        val current = getRadius.invoke(config) as Int
        val radius = proxies.getOrPut(target) { Radius(current, current) }
        if (current != radius.effective) radius.stock = current
        val effective = ShadeGlassSettings.nativeTileBlurRadius(radius.stock, percent)
        if (current != effective) {
            setRadius.invoke(config, effective)
            try {
                applyConfig.invoke(target)
            } catch (error: ReflectiveOperationException) {
                setRadius.invoke(config, current)
                throw error
            }
            (getView.invoke(target) as? View)?.postInvalidateOnAnimation()
        }
        radius.effective = effective
    }
}
