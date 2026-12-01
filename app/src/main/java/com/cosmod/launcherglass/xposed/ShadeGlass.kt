package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/** Tunes the original control-center background independently of the optical material. */
internal object ShadeGlass {
    private var background: ShadeGlassSettings.Profile? = null
    private var installed = false
    private var nativeBlur: ShadeNativeBlur? = null
    private var rootDiscovery: XC_MethodHook.Unhook? = null

    fun diagnostics() = "Control center backdrop: enabled=${background != null}, hooks=$installed, ${nativeBlur?.diagnostics()}"

    fun configure(context: Context, loader: ClassLoader?, bundle: Bundle, master: Boolean) {
        if (Build.VERSION.SDK_INT != 37 || loader == null) return
        val next = ShadeGlassSettings.controlBackground(
            master && bundle.getBoolean(FeatureSections.key("SHADE"), true) &&
                bundle.getBoolean(ShadeGlassSettings.CONTROL_BACKGROUND),
            bundle.getBoolean(ShadeGlassSettings.Panel.CONTROL.highRefresh),
        ) { key -> bundle.getInt(key, ShadeGlassSettings.integers.getValue(key)) }.takeIf { it.enabled }
        val changed = background != next
        background = next
        if (next == null) stopRootDiscovery()
        if (changed) nativeBlur?.refresh()
        if (installed && (!changed || next == null || nativeBlur?.hasRoot() == true)) return
        val root = loader.loadClass("com.oplus.systemui.plugins.qs.OplusQSRootView")
        val native = nativeBlur ?: ShadeNativeBlur(context, loader) { background }.also { nativeBlur = it }
        if (!installed) {
            val observeRoot = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    native.observe(param.thisObject as View, visibilityChanged = true)
                    stopRootDiscovery()
                }
            }
            XposedBridge.hookMethod(root.getDeclaredMethod("onFinishInflate"), observeRoot)
            XposedBridge.hookMethod(root.getDeclaredMethod("setAlpha", Float::class.javaPrimitiveType), observeRoot)
            installed = true
            GlassLogger.i("ShadeGlass", "Native control-center backdrop adapter installed")
        }
        if (next == null || native.hasRoot() || rootDiscovery != null) return
        // Discover a panel that was already inflated when the module attached.
        val draw = ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java)
        rootDiscovery = XposedBridge.hookMethod(draw, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!root.isInstance(param.thisObject)) return
                native.observe(param.thisObject as View)
                stopRootDiscovery()
            }
        })
    }

    private fun stopRootDiscovery() {
        rootDiscovery?.unhook()
        rootDiscovery = null
    }
}
