package com.cosmod.launcherglass.xposed

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member

/** Keeps the background at normal scale while ColorOS opens the shade. */
internal class ShadeBackdropScale(context: Context, loader: ClassLoader) {
    var disabled = false
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var lastLockCheck = -100L
    private var unlocked = false
    private val float = Float::class.javaPrimitiveType!!

    init {
        install("panel mirror") {
            val utility = loader.loadClass("com.oplusos.systemui.common.util.NotifiAndQsPlatformBlurExKt")
            val proxy = loader.loadClass("com.oplusos.systemui.common.blurability.ViewBlurProxy")
            val mirror = utility.gridMethod("applyPanelMirrorScale", Boolean::class.javaPrimitiveType!!, float, proxy)
            runCatching {
                val scrim = loader.loadClass("com.oplus.systemui.scrim.ScrimViewExImp")
                val deoptimize = XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
                for (name in listOf("setScaleAmount", "setBlurAndScaleAmount")) {
                    deoptimize.invoke(null, scrim.gridMethod(name, float, String::class.java))
                }
            }
            XposedBridge.hookMethod(mirror, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (suppress()) param.args[1] = 0f
                }
            })
        }
        install("wallpaper and launcher") {
            val depth = loader.loadClass("com.oplus.systemui.statusbar.NotificationShadeDepthControllerExImp")
            val update = depth.gridMethod("access\$updateWallpaperZoom", depth)
            val zoom = depth.getDeclaredField("mCurrentZoomOut").apply { isAccessible = true }
            val iconZoom = depth.getDeclaredField("currentIconZoomOut").apply { isAccessible = true }
            val wallpaper = depth.getDeclaredField("wallpaperController").apply { isAccessible = true }
            val setWallpaperZoom = wallpaper.type.gridMethod("setNotificationShadeZoom", float)
            val overview = depth.getDeclaredField("overviewProxyService").apply { isAccessible = true }
            val getLauncher = overview.type.getMethod("getProxy")
            val setIconZoom = getLauncher.returnType.getMethod("iconPaperZoomOut", float)
            XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!suppress()) return
                    runCatching {
                        val owner = param.args[0]
                        if (zoom.getFloat(owner) != 0f) {
                            setWallpaperZoom.invoke(wallpaper.get(owner), 0f)
                            zoom.setFloat(owner, 0f)
                        }
                        if (iconZoom.getFloat(owner) != 0f) {
                            getLauncher.invoke(overview.get(owner))?.let { setIconZoom.invoke(it, 0f) }
                            iconZoom.setFloat(owner, 0f)
                        }
                        param.result = null
                    }.onFailure { error ->
                        GlassLogger.limited("ShadeGlass", "backdrop-zoom-reset") { "Native background zoom: $error" }
                    }
                }
            })
        }
        install("shade depth") {
            val depth = loader.loadClass("com.android.systemui.statusbar.NotificationShadeDepthController")
            for (name in listOf("zoomOutAsScale", "onZoomOutChanged")) {
                val method = depth.declaredMethods.singleOrNull { it.name == name && it.parameterCount == 1 &&
                    it.parameterTypes[0] == float } ?: continue
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (suppress()) param.args[0] = 0f
                    }
                })
            }
        }
    }

    private fun suppress(): Boolean {
        if (!disabled) return false
        val now = SystemClock.uptimeMillis()
        if (now - lastLockCheck >= 100L) {
            lastLockCheck = now
            unlocked = keyguard?.isKeyguardLocked == false
        }
        return unlocked
    }

    private fun install(name: String, bind: () -> Unit) {
        runCatching(bind).onFailure { error ->
            GlassLogger.limited("ShadeGlass", "backdrop-zoom-$name") { "Native background zoom contract for $name: $error" }
        }
    }
}
