package com.cosmod.launcherglass.xposed

import android.view.SurfaceControl
import com.cosmod.launcherglass.util.Ba31kGenieMotion
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Ramps the native launcher backdrop command as part of its own surface transaction. */
internal object Ba31kTransitionBackdrop {
    private data class Frame(val amount: Double, val time: Long)
    private data class Target(val surface: SurfaceControl, val setter: Method, val amount: Double)
    @Volatile private var frame: Frame? = null
    @Volatile private var available = false
    private val scope = ThreadLocal<Target>()

    fun publish(openFraction: Double, opening: Boolean, time: Long) {
        if (available) frame = Frame(Ba31kGenieMotion.backdrop(openFraction,opening),time)
    }

    fun install(loader: ClassLoader) {
        if (available) return
        val surface = runCatching {
            val depth = loader.loadClass("com.android.launcher3.statehandlers.DepthController")
            depth.getDeclaredField("mSurface").apply {
                check(type == SurfaceControl::class.java)
                isAccessible = true
            }
        }.getOrElse {
            GlassLogger.limited("Ba31kTransitionBackdrop", "app-depth") { "Native blur retained: $it" }
            return
        }
        val float = Float::class.javaPrimitiveType
        val boolean = Boolean::class.javaPrimitiveType
        val platform = bind("platform blur") {
            val dispatch = surface.declaringClass.declaredMethods.single {
                it.name == "dispatchTransactionSurface" &&
                    ((it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(float))) ||
                        (it.returnType == boolean && it.parameterTypes.contentEquals(arrayOf(float, boolean))))
            }
            val setter = SurfaceControl.Transaction::class.java.getMethod("setBackgroundBlurRadius",
                SurfaceControl::class.java, Int::class.javaPrimitiveType)
            installPath(dispatch, surface, setter, 0, 1, it)
        }
        val oplus = bind("Oplus blur") {
            val controller = loader.loadClass("com.android.launcher3.uioverrides.states.OplusDepthController")
            val setBlur = controller.getDeclaredMethod("setBlur", float, boolean)
            check(surface.declaringClass.isAssignableFrom(controller) && setBlur.returnType == boolean)
            val parameter = loader.loadClass("com.oplus.graphics.OplusBlurParam")
            val manager = loader.loadClass("com.oplus.graphics.OplusBlurManager")
            val setter = manager.getDeclaredMethod("setBackgroundBlurRadius", SurfaceControl.Transaction::class.java,
                SurfaceControl::class.java, Int::class.javaPrimitiveType, parameter)
            check(java.lang.reflect.Modifier.isStatic(setter.modifiers))
            installPath(setBlur, surface, setter, 1, 2, it)
        }
        available = platform || oplus
    }

    private fun installPath(dispatch: Method, surface: Field, setter: Method, surfaceIndex: Int, radiusIndex: Int,
                            hooks: MutableList<XC_MethodHook.Unhook>) {
        hooks += XposedBridge.hookMethod(dispatch, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                p.setObjectExtra("cpiPreviousAppDepth", scope.get())
                scope.remove()
                val current = frame ?: return
                if (Ba31kAppTransitions.config?.backdrop != true || !PrefsHelper.enabled ||
                    System.nanoTime() - current.time !in 0L..70_000_000L) return
                runCatching {
                    val leash = surface.get(p.thisObject) as? SurfaceControl ?: return
                    if (leash.isValid) scope.set(Target(leash, setter, current.amount))
                }
            }

            override fun afterHookedMethod(p: MethodHookParam) {
                val previous = p.getObjectExtra("cpiPreviousAppDepth") as? Target
                if (previous == null) scope.remove() else scope.set(previous)
            }
        })
        hooks += XposedBridge.hookMethod(setter, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val current = scope.get() ?: return
                if (current.setter != setter || p.args[surfaceIndex] != current.surface) return
                val nativeRadius = p.args[radiusIndex] as? Int ?: return
                // A zero native radius can be the launcher's support or scrim veto.
                if (nativeRadius > 0) p.args[radiusIndex] = (nativeRadius * current.amount).toInt()
            }
        })
    }

    private inline fun bind(name: String, register: (MutableList<XC_MethodHook.Unhook>) -> Unit): Boolean {
        val hooks = ArrayList<XC_MethodHook.Unhook>(2)
        return runCatching { register(hooks) }.onFailure { error ->
            hooks.forEach { it.unhook() }
            GlassLogger.limited("Ba31kTransitionBackdrop", name) { "Native blur retained: $error" }
        }.isSuccess
    }
}
