package com.cosmod.launcherglass.xposed

import android.graphics.Rect
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.util.WeakHashMap

internal object FolderPresentation {
    private val centeredFolders = WeakHashMap<View, Boolean>()

    fun install(loader: ClassLoader, folderType: Class<*>) {
        val paramsType = XposedHelpers.findClassIfExists(
            "com.android.launcher3.views.BaseDragLayer\$LayoutParams", loader,
        ) ?: return
        val y = XposedHelpers.findFieldIfExists(paramsType, "y")
            ?.takeIf { it.type == Int::class.javaPrimitiveType } ?: return
        ModuleHooks.hookAllMethods(folderType, "centerAboutIcon", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val folder = param.thisObject as? View ?: return
                centeredFolders.remove(folder)
                if (!FolderSettings.centered || param.hasThrowable() || !folderType.isInstance(folder)) return
                runCatching {
                    if (NativeIconAccess.field(folder, "mDragInProgress") == true) return
                    val info = NativeIconAccess.field(folder, "mInfo") ?: return
                    val container = (NativeIconAccess.field(info, "container") as? Number)?.toInt()
                    if (container != -100 && container != -101) return

                    val params = folder.layoutParams as? FrameLayout.LayoutParams ?: return
                    if (!paramsType.isInstance(params) || params.height <= 0) return
                    val launcher = NativeIconAccess.call(folder, "getLauncher") ?: return
                    val dragLayer = NativeIconAccess.call(launcher, "getDragLayer") as? View ?: return
                    val nativeInsets = NativeIconAccess.call(dragLayer, "getInsets") as? Rect
                    val safeInsets = dragLayer.rootWindowInsets?.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                    )
                    val top = maxOf(nativeInsets?.top ?: 0, safeInsets?.top ?: 0)
                    val bottom = maxOf(nativeInsets?.bottom ?: 0, safeInsets?.bottom ?: 0)
                    val available = dragLayer.height - top - bottom
                    if (available < params.height) return
                    val panel = NativeIconAccess.field(folder, "mFolderContentRoot") as? View
                    val panelCenter = panel?.takeIf { it.height > 0 }?.let { it.top + it.height / 2 }
                        ?: params.height / 2
                    val nextY = (top + available / 2 - panelCenter).coerceIn(top, top + available - params.height)

                    // The native animator reads the destination from these layout params.
                    val oldY = y.getInt(params)
                    y.setInt(params, nextY)
                    centeredFolders[folder] = true
                    GlassLogger.limited("FolderPresentation", "centered-folder") { "Native folder destination y=$oldY -> $nextY" }
                }.onFailure { error ->
                    GlassLogger.limited("FolderPresentation", "placement") { "Centering unavailable: $error" }
                }
            }
        })

        val manager = XposedHelpers.findClassIfExists(
            "com.android.launcher3.folder.OplusFolderAnimationManager", loader,
        ) ?: return
        ModuleHooks.hookAllMethods(manager, "getFullFolderAnimatorSet", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!FolderSettings.centered || param.hasThrowable()) return
                runCatching {
                    val animator = param.thisObject ?: return
                    val folder = NativeIconAccess.field(animator, "mColorFolder") as? View ?: return
                    if (centeredFolders[folder] != true || NativeIconAccess.field(folder, "mDragInProgress") == true) return
                    val opening = NativeIconAccess.field(animator, "mIsOpening") as? Boolean ?: return
                    val springs = NativeIconAccess.field(animator, "mRtSpringAnimatorMap") as? Map<*, *> ?: return
                    val bounce = if (opening) .16f else .07f
                    val response = if (opening) .41f else .34f
                    var tuned = 0
                    for ((tag, spring) in springs) {
                        if (tag !is String || spring == null) continue
                        if (tag.startsWith("child-transXAnim-") || tag.startsWith("child-transYAnim-") ||
                            tag.startsWith("child-scaleAnim-")
                        ) {
                            XposedHelpers.callMethod(spring, "setBounceAndResponse", bounce, response)
                            tuned++
                        }
                    }
                    GlassLogger.limited("FolderPresentation", "centered-folder-springs") { "Native springs tuned=$tuned opening=$opening" }
                }.onFailure { error ->
                    GlassLogger.limited("FolderPresentation", "spring") { "Folder spring tuning unavailable: $error" }
                }
            }
        })
    }
}
