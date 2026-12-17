package com.cosmod.launcherglass.xposed

import android.animation.Animator
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook

/** Keep ColorOS in charge of the wallpaper, workspace and cleanup. Only change
 * the destination of the blur animator while it is being built for a folder. */
internal object FolderWorkspaceBlur {
    private val opening = ThreadLocal<Float>()

    fun target(percent: Int): Float = percent.coerceIn(0, 100) / 100f

    fun install(loader: ClassLoader) {
        runCatching {
            val util = loader.loadClass("com.android.launcher3.anim.light.FolderAnimUtil")
            val launcher = loader.loadClass("com.android.launcher.Launcher")
            val build = util.getDeclaredMethod("getLauncherContentAnim", launcher, Boolean::class.javaPrimitiveType)
            check(build.returnType.name == "kotlin.Pair")
            val controller = loader.loadClass("com.android.launcher3.uioverrides.states.OplusDepthController")
            // ColorOS 17.5.5 uses b for blur + mirror scale and c for blur alone.
            val depth = controller.getMethod("getDepthAnimImpl").returnType
            check(depth.name == "hs2")
            val range = loader.loadClass("ef")
            val end = range.getDeclaredField("b").apply { isAccessible = true }
            check(end.type == Float::class.javaPrimitiveType)
            val methods = listOf(depth.getDeclaredMethod("b", range, FloatArray::class.java),
                depth.getDeclaredMethod("c", range))
            check(methods.all { it.returnType == Animator::class.java })
            val light = loader.loadClass(util.name + "\$getLightLauncherContentAnim\$3")
            val finalBlur = light.getDeclaredField("\$toBlur").apply { isAccessible = true }
            check(finalBlur.type == Float::class.javaPrimitiveType)
            val closing = light.getDeclaredField("\$folderClose").apply { isAccessible = true }
            check(closing.type == Boolean::class.javaPrimitiveType)
            val finish = light.getDeclaredMethod("onAnimationEnd", Animator::class.java)
            val adjust = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val value = opening.get() ?: return
                    val spec = param.args[0] ?: return
                    if (end.getFloat(spec) == 1f) end.setFloat(spec, value)
                }
            }
            methods.forEach { ModuleHooks.hookMethod(it, adjust) }
            ModuleHooks.hookMethod(build, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.setObjectExtra("previousBlur", opening.get())
                    val percent = FolderSettings.workspaceBlur
                    if (param.args[1] == false && percent < 100) opening.set(target(percent))
                    else opening.remove()
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val prior = param.getObjectExtra("previousBlur") as? Float
                    if (prior == null) opening.remove() else opening.set(prior)
                }
            })
            // The light path resets blur at the end. Its start callback uses the
            // inverse of the stock target, so leave that callback untouched.
            ModuleHooks.hookMethod(finish, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val listener = param.thisObject
                    val percent = FolderSettings.workspaceBlur
                    if (percent < 100 && !closing.getBoolean(listener) && finalBlur.getFloat(listener) == 1f) {
                        finalBlur.setFloat(listener, target(percent))
                    }
                }
            })
        }.onFailure {
            GlassLogger.limited("FolderMaterial", "blur") { "Using native folder blur: ${it.message}" }
        }
    }
}
