package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.LauncherGridIconScale
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** The OEM preview and resize code use these same untransformed layout dimensions. */
internal object LauncherContainerSize {
    private const val FOLDER = "com.android.launcher3.folder.FolderIcon"
    private const val SHORTCUT = "com.android.launcher3.viewcontainer.ShortcutContainer"
    private const val PREVIEW = "com.android.launcher3.folder.OplusPreviewBackground"
    private const val SPACING = "com.android.launcher3.folder.big.SizeSpacingConfig"
    private val folders = WeakHashMap<View, Boolean>()
    private val shortcuts = WeakHashMap<View, Boolean>()
    private var folderType: Class<*>? = null
    private var shortcutType: Class<*>? = null
    private var relayoutShortcut: ((View) -> Unit)? = null
    private var folderBounds: ((View) -> Rect?)? = null

    fun span(item: Any?, getter: String, field: String): Int = item?.let {
        ((NativeIconAccess.call(it, getter) ?: NativeIconAccess.field(it, field)) as? Number)
            ?.toInt()?.coerceAtLeast(1)
    } ?: 1

    fun isNestedIcon(view: View): Boolean {
        var parent = view.parent as? View
        while (parent != null) {
            if (folderType?.isInstance(parent) == true || shortcutType?.isInstance(parent) == true) return true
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

    fun views(): List<View> = folders.keys.weakSnapshot() + shortcuts.keys.weakSnapshot()

    fun animationBounds(view: View): Rect? {
        if (view in folders && inWorkspace(view)) {
            return folderBounds?.invoke(view)
        }
        if (view in shortcuts && inWorkspace(view)) {
            val bounds = NativeIconAccess.call(view, "getBackgroundBounds") as? Rect ?: return null
            return Rect(bounds)
        }
        return null
    }

    fun refresh(parent: ViewGroup? = null) {
        folders.keys.weakSnapshot().forEach { view ->
            if (!view.isAttachedToWindow || (parent != null && view.parent !== parent) ||
                NativeIconAccess.call(view, "isResizeFrameActive") == true) return@forEach
            runCatching {
                val manager = NativeIconAccess.call(view, "getPreviewItemManager")
                if (manager != null) NativeIconAccess.call(manager, "forceRecomputePreviewDrawingParams")
                view.invalidate()
            }
        }
        shortcuts.keys.weakSnapshot().forEach { view ->
            if (view.isAttachedToWindow && (parent == null || view.parent === parent) &&
                NativeIconAccess.call(view, "isResizeFrameActive") != true) {
                runCatching { relayoutShortcut?.invoke(view) }
            }
        }
    }

    fun install(loader: ClassLoader) {
        folderType = runCatching { loader.loadClass(FOLDER) }.getOrNull()
        shortcutType = runCatching { loader.loadClass(SHORTCUT) }.getOrNull()
        runCatching { installFolders(loader) }.onFailure {
            GlassLogger.limited("LauncherIconSize", "folders") { "Native folder sizing unavailable: ${it.message}" }
        }
        runCatching { installShortcuts(loader) }.onFailure {
            GlassLogger.limited("LauncherIconSize", "shortcuts") { "Native shortcut sizing unavailable: ${it.message}" }
        }
    }

    private fun installFolders(loader: ClassLoader) {
        val folder = folderType ?: return
        val preview = loader.loadClass(PREVIEW)
        val activity = loader.loadClass("com.android.launcher3.views.ActivityContext")
        val int = Int::class.javaPrimitiveType!!
        val prepare = preview.getDeclaredMethod("updateParamsBeforeSetup", Context::class.java, activity,
            View::class.java, int, int, int, int, IntArray::class.java)
        val groupBounds = preview.getDeclaredMethod("getGroupViewBounds", activity, View::class.java, Rect::class.java)
        val getBounds = preview.getMethod("getBounds", Rect::class.java)
        folderBounds = { view ->
            runCatching {
                val background = NativeIconAccess.call(view, "getPreviewBackground") ?: return@runCatching null
                Rect().also { getBounds.invoke(background, it) }
            }.getOrNull()
        }
        fun field(name: String) = XposedHelpers.findField(preview, name)
        val width = field("mPreviewSizeX")
        val height = field("mPreviewSizeY")
        val left = field("basePreviewOffsetX")
        val top = field("basePreviewOffsetY")
        val square = field("previewSize")
        val padding = field("mBgPaddingRect")
        val icons = field("mIconsRect")
        val radius = field("mRadius")
        val adjusted = WeakHashMap<Any, WeakReference<View>>()

        ModuleHooks.hookMethod(prepare, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                adjusted.remove(param.thisObject)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val view = param.args[2] as? View ?: return
                if (!folder.isInstance(view) || !inWorkspace(view)) return
                val background = param.thisObject
                folders[view] = true
                LauncherIconSize.updateContainerLabel(NativeIconAccess.call(view, "getFolderName") as? View)
                if (!LauncherIconSize.active || param.args[7] != null) return
                val w = width.getInt(background)
                val h = height.getInt(background)
                val x = left.getInt(background)
                val y = top.getInt(background)
                val slotWidth = param.args[3] as Int
                val slotHeight = param.args[4] as Int
                if (w <= 0 || h <= 0 || slotWidth <= 0 || slotHeight <= 0) return
                val columns = span(view.tag, "getSpanX", "spanX")
                val rows = span(view.tag, "getSpanY", "spanY")
                val ratio = LauncherIconSize.workspaceRatio
                val gap = view.resources.displayMetrics.density * 2f
                val reference = if (rows == 1) LauncherIconSize.row(view, slotHeight) else null
                val nativeSquare = square.getInt(background).takeIf { it > 0 } ?: minOf(w, h)
                val vertical = if (rows == 1) {
                    reference ?: LauncherGridIconScale.footprint(y, if (columns == 1) h else nativeSquare,
                        slotWidth / columns, slotHeight, ratio, gap)
                } else {
                    val scale = LauncherGridIconScale.fitAxis(ratio, 1f, slotHeight, y + h / 2f, h.toFloat(), gap)
                    val newHeight = LauncherGridIconScale.pixelSize(h, scale)
                    LauncherGridIconScale.Footprint(y + (h - newHeight) / 2, newHeight)
                }
                val newWidth = when {
                    rows == 1 && columns > 1 -> w
                    rows == 1 -> vertical.size
                    else -> LauncherGridIconScale.pixelSize(w,
                        LauncherGridIconScale.fitAxis(ratio, 1f, slotWidth, x + w / 2f, w.toFloat(), gap))
                }
                val nativePadding = padding.get(background) as RectF
                val newLeft = if (nativePadding.left != nativePadding.right) {
                    if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) x + w - newWidth else x
                } else x + (w - newWidth) / 2
                val newTop = vertical.top
                val newHeight = vertical.size
                if (newWidth == w && newHeight == h && newLeft == x && newTop == y) return

                width.setInt(background, newWidth)
                height.setInt(background, newHeight)
                left.setInt(background, newLeft)
                top.setInt(background, newTop)
                if (columns == 1 && rows == 1) square.setInt(background, newWidth)
                nativePadding.set(nativePadding.left + newLeft - x, nativePadding.top + newTop - y,
                    nativePadding.right + x + w - newLeft - newWidth,
                    nativePadding.bottom + y + h - newTop - newHeight)
                val previewIcons = icons.get(background) as RectF
                if (columns != 1 || rows != 1 || !previewIcons.isEmpty) {
                    previewIcons.set(newLeft.toFloat(), newTop.toFloat(),
                        (newLeft + newWidth).toFloat(), (newTop + newHeight).toFloat())
                }
                val shortSide = minOf(newWidth, newHeight)
                radius.setFloat(background, (radius.getFloat(background) * shortSide / minOf(w, h))
                    .coerceIn(0f, shortSide / 2f))
                if (adjusted[background]?.get() !== view) adjusted[background] = WeakReference(view)
            }
        })
        ModuleHooks.hookMethod(groupBounds, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (adjusted[param.thisObject]?.get() !== param.args[1] || !LauncherIconSize.active) return
                val view = param.args[1] as View
                if (span(view.tag, "getSpanX", "spanX") != 1 || span(view.tag, "getSpanY", "spanY") != 1) return
                getBounds.invoke(param.thisObject, param.args[2])
                param.result = null
            }
        })
    }

    private fun installShortcuts(loader: ClassLoader) {
        val shortcut = shortcutType ?: return
        val spacing = loader.loadClass(SPACING)
        val int = Int::class.javaPrimitiveType!!
        val boolean = Boolean::class.javaPrimitiveType!!
        val context = Context::class.java
        val top = spacing.getDeclaredMethod("getBgPaddingTopBySpan", context, int, int)
        val bottom = spacing.getDeclaredMethod("getBgPaddingBottomBySpan", context, int, int)
        val horizontalMethods = spacing.declaredMethods.filter {
            it.name == "getBgHorizontalBySpan" && it.returnType == int && it.parameterCount in 3..4 &&
                it.parameterTypes.firstOrNull() == context && it.parameterTypes.drop(1).all { type -> type == int }
        }
        val iconSize = spacing.getMethod("getBubbleIconSize")
        val getBounds = shortcut.getDeclaredMethod("getBackgroundBounds")
        val update = shortcut.declaredMethods.firstOrNull {
            it.parameterCount == 0 && it.returnType == Void.TYPE &&
                (it.name == "updateLayoutParams" || it.name == "updateLayoutParams\$1")
        }?.apply { isAccessible = true } ?: return
        val init = shortcut.declaredMethods.firstOrNull {
            it.name == "initViews" && it.parameterCount in 3..4 && it.parameterTypes.firstOrNull() == context &&
                it.parameterTypes.drop(2).all { type -> type == boolean }
        } ?: return
        data class Scope(val view: View, val item: Any?)
        val scoped = ThreadLocal<Scope>()

        fun row(param: XC_MethodHook.MethodHookParam, scope: Scope, nativeTop: Int): LauncherGridIconScale.Footprint {
            val view = scope.view
            val cellWidth = param.args[1] as Int
            val cellHeight = param.args[2] as Int
            val rowCount = span(view.tag ?: scope.item, "getSpanY", "spanY")
            if (rowCount > 1) {
                // The native accessors return insets from a single cell, while the preview spans rows.
                val total = cellHeight * rowCount
                val nativeBottom = try {
                    scoped.remove()
                    XposedBridge.invokeOriginalMethod(bottom, param.thisObject, param.args) as Int
                } finally {
                    scoped.set(scope)
                }
                val nativeHeight = total - nativeTop - nativeBottom
                if (nativeHeight <= 0) return LauncherGridIconScale.Footprint(nativeTop, nativeHeight)
                val gap = view.resources.displayMetrics.density * 2f
                val scale = LauncherGridIconScale.fitAxis(LauncherIconSize.workspaceRatio, 1f, total,
                    nativeTop + nativeHeight / 2f, nativeHeight.toFloat(), gap)
                val height = LauncherGridIconScale.pixelSize(nativeHeight, scale)
                return LauncherGridIconScale.Footprint(nativeTop + (nativeHeight - height) / 2, height)
            }
            LauncherIconSize.row(view, cellHeight)?.let { return it }
            val nativeSize = iconSize.invoke(param.thisObject) as Int
            return LauncherGridIconScale.footprint(nativeTop, nativeSize, cellWidth, cellHeight,
                LauncherIconSize.workspaceRatio, view.resources.displayMetrics.density * 2f)
        }

        val scope = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as View
                val item = if (param.method == init) param.args[1] else view.tag
                if (!inWorkspace(view, item)) return
                if (param.method == init || param.method == update) {
                    shortcuts[view] = true
                    LauncherIconSize.updateContainerLabel(NativeIconAccess.call(view, "getMContainerName") as? View)
                }
                if (!LauncherIconSize.active || scoped.get()?.view === view) return
                param.setObjectExtra("cpiShortcutScope", true)
                param.setObjectExtra("cpiPriorShortcut", scoped.get())
                scoped.set(Scope(view, item))
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.getObjectExtra("cpiShortcutScope") != true) return
                val prior = param.getObjectExtra("cpiPriorShortcut") as? Scope
                if (prior == null) scoped.remove() else scoped.set(prior)
            }
        }

        ModuleHooks.hookMethod(top, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val scope = scoped.get() ?: return
                if (param.hasThrowable()) return
                param.result = row(param, scope, param.result as Int).top
            }
        })
        ModuleHooks.hookMethod(bottom, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val scope = scoped.get() ?: return
                val view = scope.view
                val rows = span(view.tag ?: scope.item, "getSpanY", "spanY")
                val nativeTop = XposedBridge.invokeOriginalMethod(top, param.thisObject, param.args) as Int
                param.result = ((param.args[2] as Int) * rows - row(param, scope, nativeTop).bottom).coerceAtLeast(0)
            }
        })
        val horizontalHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val scope = scoped.get() ?: return
                val view = scope.view
                if (param.hasThrowable()) return
                val columns = span(view.tag ?: scope.item, "getSpanX", "spanX")
                val rows = span(view.tag ?: scope.item, "getSpanY", "spanY")
                if (columns > 1 && rows == 1) return
                val slotWidth = (param.args[1] as Int) * columns
                val inset = param.result as Int
                val nativeWidth = slotWidth - inset * 2
                if (nativeWidth <= 0) return
                val gap = view.resources.displayMetrics.density * 2f
                val ratio = LauncherGridIconScale.fitAxis(LauncherIconSize.workspaceRatio, 1f,
                    slotWidth, slotWidth / 2f, nativeWidth.toFloat(), gap)
                param.result = ((slotWidth - nativeWidth * ratio) / 2f).roundToInt().coerceAtLeast(0)
            }
        }
        horizontalMethods.forEach { ModuleHooks.hookMethod(it, horizontalHook) }
        listOf(init, update, getBounds).plus(shortcut.declaredMethods.filter {
            (it.name == "getLastItemRectInDragLayer" && it.parameterCount == 0 && it.returnType == Rect::class.java) ||
                (it.name == "updateItemIconLayout" && it.parameterCount == 2 &&
                    it.parameterTypes.firstOrNull() == Float::class.javaPrimitiveType)
        }).forEach { ModuleHooks.hookMethod(it, scope) }
        relayoutShortcut = { view ->
            update.invoke(view)
            view.requestLayout()
            view.invalidate()
        }
    }
}
