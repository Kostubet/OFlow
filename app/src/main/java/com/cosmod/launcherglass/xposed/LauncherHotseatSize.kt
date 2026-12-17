package com.cosmod.launcherglass.xposed

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference

/** The phone dock fits a variable number of items. Let its own helper choose the final size. */
internal class LauncherHotseatSize(loader: ClassLoader) {
    private val hotseat = loader.loadClass("com.android.launcher3.OplusHotseat")
    private val helper = loader.loadClass("com.android.launcher3.hotseat.animations.HotseatResizeHelper")
    private val folder = loader.loadClass("com.android.launcher3.folder.FlexibleFolderIcon")
    private val int = Int::class.javaPrimitiveType!!
    private val getDock = loader.loadClass("com.android.launcher3.Launcher").getMethod("getHotseat")
    private val getHelper = hotseat.getDeclaredMethod("getHotseatResizeHelper")
    private val update = helper.getDeclaredMethod("updateBarPhoneIcon", int, int)
    private val expanded = helper.getDeclaredMethod("updateHotseat", int, int)
    private val setFolder = folder.getDeclaredMethod("setMHotseatIconSize", int)
    private val getSize = runCatching { helper.getDeclaredMethod("getHotseatIconSize") }.getOrElse {
        loader.loadClass("${helper.name}\$Companion").getDeclaredMethod("getHotseatIconSize")
    }
    private var phone = WeakReference<Any>(null)
    private var count = 0
    private var dividers = 0

    init {
        check(getDock.returnType == hotseat && getHelper.returnType == helper &&
            update.returnType == Void.TYPE && expanded.returnType == Void.TYPE &&
            setFolder.returnType == Void.TYPE && getSize.returnType == int &&
            java.lang.reflect.Modifier.isStatic(getSize.modifiers))
        // Remember the launcher's own counts, even if OFlow is enabled after the first layout.
        // Never run the phone calculation for an expanded foldable or a tablet layout.
        val observer = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                if (param.method == expanded) {
                    if (phone.get() === param.thisObject) phone.clear()
                    return
                }
                if (phone.get() !== param.thisObject) phone = WeakReference(param.thisObject)
                count = param.args[0] as Int
                dividers = param.args[1] as Int
            }
        }
        XposedBridge.hookMethod(expanded, observer)
        XposedBridge.hookMethod(update, observer)
    }

    fun refresh(owner: Activity): Int = runCatching {
        val dock = getDock.invoke(owner) as? ViewGroup ?: return 0
        val resize = getHelper.invoke(dock) ?: return 0
        if (phone.get() !== resize || count <= 0) return 0
        update.invoke(resize, count, dividers)
        dock.requestLayout()
        getSize.invoke(null) as Int
    }.onFailure {
        GlassLogger.limited("LauncherIconSize", "dock") { "Native dock update unavailable: ${it.message}" }
    }.getOrDefault(0)

    fun resizeFolder(view: View, size: Int) {
        if (size > 0 && folder.isInstance(view)) setFolder.invoke(view, size)
    }
}
