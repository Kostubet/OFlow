package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Rect
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook

/** Folder and stretched shortcut geometry comes from the same DeviceProfile as ordinary icons. */
internal object LauncherContainerSize {
    private const val FOLDER = "com.android.launcher3.folder.FolderIcon"
    private const val SHORTCUT = "com.android.launcher3.viewcontainer.ShortcutContainer"
    private const val PREVIEW = "com.android.launcher3.folder.OplusPreviewBackground"
    private var folderType: Class<*>? = null
    private var shortcutType: Class<*>? = null
    private var relayoutShortcut: ((View) -> Unit)? = null
    private var folderBounds: ((View) -> Rect?)? = null

    fun isContainer(view: View): Boolean =
        folderType?.isInstance(view) == true || shortcutType?.isInstance(view) == true

    fun span(item: Any?, getter: String, field: String): Int = item?.let {
        ((NativeIconAccess.call(it, getter) ?: NativeIconAccess.field(it, field)) as? Number)
            ?.toInt()?.coerceAtLeast(1)
    } ?: 1

    fun isNestedIcon(view: View): Boolean {
        var parent = view.parent as? View
        while (parent != null) {
            if (isContainer(parent)) return true
            parent = parent.parent as? View
        }
        return false
    }

    private fun inWorkspace(view: View, item: Any? = view.tag): Boolean {
        if (item == null) return false
        val container = (NativeIconAccess.field(item, "container") as? Number)?.toInt()
        // LauncherSettings.Favorites workspace and hotseat containers.
        return container == -100 || container == -101
    }

    fun animationBounds(view: View): Rect? {
        if (!inWorkspace(view)) return null
        if (folderType?.isInstance(view) == true) return folderBounds?.invoke(view)
        if (shortcutType?.isInstance(view) != true) return null
        return (NativeIconAccess.call(view, "getBackgroundBounds") as? Rect)?.let { Rect(it) }
    }

    private fun updateLabel(view: View) {
        val getter = if (folderType?.isInstance(view) == true) "getFolderName" else "getMContainerName"
        LauncherIconSize.updateContainerLabel(NativeIconAccess.call(view, getter) as? View)
    }

    fun refresh(view: View) {
        if (!inWorkspace(view) || NativeIconAccess.call(view, "isResizeFrameActive") == true) return
        if (folderType?.isInstance(view) == true) {
            val manager = NativeIconAccess.call(view, "getPreviewItemManager")
            if (manager != null) NativeIconAccess.call(manager, "forceRecomputePreviewDrawingParams")
        } else {
            relayoutShortcut?.invoke(view)
        }
        updateLabel(view)
        view.requestLayout()
        view.invalidate()
    }

    fun install(loader: ClassLoader) {
        folderType = runCatching { loader.loadClass(FOLDER) }.getOrNull()
        shortcutType = runCatching { loader.loadClass(SHORTCUT) }.getOrNull()
        runCatching {
            val preview = loader.loadClass(PREVIEW)
            val bounds = preview.getMethod("getBounds", Rect::class.java)
            folderBounds = { view ->
                val background = NativeIconAccess.call(view, "getPreviewBackground")
                if (background == null) null else Rect().also { bounds.invoke(background, it) }
            }
            val int = Int::class.javaPrimitiveType!!
            val setup = preview.getDeclaredMethod("updateParamsBeforeSetup", Context::class.java,
                loader.loadClass("com.android.launcher3.views.ActivityContext"), View::class.java,
                int, int, int, int, IntArray::class.java)
            ModuleHooks.hookMethod(setup, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || !LauncherIconSize.large) return
                    val view = param.args[2] as? View ?: return
                    if (folderType?.isInstance(view) == true && inWorkspace(view)) updateLabel(view)
                }
            })
        }.onFailure {
            GlassLogger.limited("LauncherIconSize", "folders") { "Folder preview unavailable: ${it.message}" }
        }
        val shortcut = shortcutType ?: return
        runCatching {
            val update = shortcut.declaredMethods.single {
                it.parameterCount == 0 && it.returnType == Void.TYPE &&
                    (it.name == "updateLayoutParams" || it.name == "updateLayoutParams\$1")
            }.apply { isAccessible = true }
            relayoutShortcut = { view -> update.invoke(view) }
            ModuleHooks.hookMethod(shortcut.getDeclaredMethod("onAttachedToWindow"), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || !LauncherIconSize.large) return
                    val view = param.thisObject as View
                    if (inWorkspace(view)) updateLabel(view)
                }
            })
        }.onFailure {
            GlassLogger.limited("LauncherIconSize", "shortcuts") { "Shortcut preview unavailable: ${it.message}" }
        }
    }
}
