package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Tunes the original control-center background independently of the optical material. */
internal object ShadeGlass {
    private var background: ShadeGlassSettings.Profile? = null
    private var installed = false
    private var nativeBlur: ShadeNativeBlur? = null
    private var tileBlur: ShadeTileNativeBlur? = null
    private var backdropScale: ShadeBackdropScale? = null
    private var rootDiscovery: XC_MethodHook.Unhook? = null
    private var tileToneInstalled = false
    private var tileTone = Color.TRANSPARENT
    private var elementOutline: ShadeGlassSettings.Outline? = null
    private var activeTileFlag = 0
    private val regularTiles = WeakHashMap<Drawable, Boolean>()
    private val outlinedViews = WeakHashMap<View, Boolean>()
    private val tileTonePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val main = Handler(Looper.getMainLooper())
    private val refreshTilesRunnable = Runnable {
        regularTiles.keys.toList().forEach(Drawable::invalidateSelf)
        outlinedViews.keys.toList().forEach(View::postInvalidateOnAnimation)
    }

    fun diagnostics() = "Control center backdrop: enabled=${background != null}, hooks=$installed, " +
        "${nativeBlur?.diagnostics()}, ${tileBlur?.diagnostics()}"

    fun prepareTileBlur(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT !in 36..37 || tileBlur != null) return
        tileBlur = runCatching { ShadeTileNativeBlur(loader) }.onFailure { error ->
            GlassLogger.limited("ShadeGlass", "native-tile-blur") { "Native tile blur contract: $error" }
        }.getOrNull()
    }

    fun configure(context: Context, loader: ClassLoader?, bundle: Bundle, master: Boolean) {
        if (Build.VERSION.SDK_INT !in 36..37 || loader == null) return
        val enabled = master && bundle.getBoolean(FeatureSections.key("SHADE"), true)
        val read: (String) -> Int = { key -> bundle.getInt(key, ShadeGlassSettings.integers.getValue(key)) }
        tileBlur?.update(if (enabled) read(ShadeGlassSettings.CONTROL_NATIVE_TILE_BLUR)
            else ShadeGlassSettings.NATIVE_TILE_BLUR_DEFAULT)
        val disableZoom = enabled && bundle.getBoolean(ShadeGlassSettings.DISABLE_BACKDROP_ZOOM)
        if (disableZoom && backdropScale == null) backdropScale = ShadeBackdropScale(context, loader)
        backdropScale?.disabled = disableZoom
        if (Build.VERSION.SDK_INT != 37) return
        configureTileAppearance(loader,
            if (enabled) ShadeGlassSettings.tileBackground(read) else Color.TRANSPARENT,
            ShadeGlassSettings.outline(enabled && bundle.getBoolean(ShadeGlassSettings.CONTROL_OUTLINE), read),
        )
        val next = ShadeGlassSettings.controlBackground(
            enabled && bundle.getBoolean(ShadeGlassSettings.CONTROL_BACKGROUND),
            bundle.getBoolean(ShadeGlassSettings.Panel.CONTROL.highRefresh),
            read,
        ).takeIf { it.enabled }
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

    private fun configureTileAppearance(loader: ClassLoader, color: Int, outline: ShadeGlassSettings.Outline?) {
        if (tileTone != color || elementOutline != outline) {
            tileTone = color
            elementOutline = outline
            if (Looper.myLooper() == main.looper) {
                refreshTilesRunnable.run()
            } else {
                main.removeCallbacks(refreshTilesRunnable)
                main.post(refreshTilesRunnable)
            }
        }
        if (tileToneInstalled || (color == Color.TRANSPARENT && outline == null)) return
        tileToneInstalled = true
        activeTileFlag = runCatching {
            val flags = loader.loadClass("com.oplus.systemui.qs.base.res.model.TileViewFlag")
            val attr = flags.getDeclaredMethod("getAttr")
            (attr.invoke(flags.getDeclaredField("Active").get(null)) as Int).takeIf { it > 0 } ?: 0
        }.getOrDefault(0)
        runCatching {
            val baseTile = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.OplusQSResizeableTileView")
            val transition = baseTile.gridMethod("getTransitionDrawable").returnType
            val wrapper = loader.loadClass("com.oplus.systemui.qs.base.res.drawable.TileDrawableWrapper")
            val getPath = wrapper.gridMethod("getPath")
            val alpha = transition.gridMethod("getTransitionAlpha")
            XposedBridge.hookMethod(transition.gridMethod("draw", Canvas::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val overlay = tileTone
                    val stroke = elementOutline
                    if ((overlay == Color.TRANSPARENT && stroke == null) || param.hasThrowable()) return
                    val drawable = param.thisObject as LayerDrawable
                    val background = drawable.callback as? View ?: return
                    val regular = regularTiles[drawable] ?: run {
                        if (!background.isAttachedToWindow) return
                        var parent = background.parent
                        var matches = false
                        repeat(4) {
                            if (baseTile.isInstance(parent)) matches = true
                            parent = parent?.parent
                        }
                        regularTiles[drawable] = matches
                        matches
                    }
                    if (!regular) return
                    val layer = if ((alpha.invoke(drawable) as Int) >= 128) 0 else 1
                    val fill = (drawable.getDrawable(layer) as? DrawableWrapper)?.drawable
                    val path = tilePath(fill, wrapper, getPath) ?: return
                    val canvas = param.args[0] as Canvas
                    if (overlay != Color.TRANSPARENT && !isActiveTile(drawable, background)) {
                        drawTone(canvas, path, drawable, overlay)
                    }
                    if (stroke != null) drawOutline(canvas, path, background, stroke)
                }
            })
            installClassicTileAppearance(loader, wrapper, getPath)
        }.onFailure { error -> GlassLogger.e("ShadeGlass", "Native control tile tone unavailable", error) }
        installMediaAppearance(loader)
        installSpecialOutlines(loader)
    }

    private fun isActiveTile(drawable: Drawable, host: View): Boolean {
        val active = activeTileFlag
        if (active == 0) return false
        if (active in drawable.state) return true
        var current: View? = host
        repeat(6) {
            val view = current ?: return false
            if (active in view.drawableState) return true
            current = view.parent as? View
        }
        return false
    }

    private fun installClassicTileAppearance(loader: ClassLoader, wrapper: Class<*>, getPath: Method) {
        val backgrounds = listOf("OplusQSTileBaseView", "OplusQSHighlightTileView").mapNotNull { name ->
            runCatching { loader.loadClass("com.oplus.systemui.qs.base.tile.$name")
                .getDeclaredField("mBg").apply { isAccessible = true } }.getOrNull()
        }
        if (backgrounds.isEmpty()) return
        XposedBridge.hookMethod(DrawableWrapper::class.java.gridMethod("draw", Canvas::class.java), object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val color = tileTone
                val stroke = elementOutline
                if ((color == Color.TRANSPARENT && stroke == null) || param.hasThrowable() ||
                    param.thisObject.javaClass != wrapper) return
                val drawable = param.thisObject as DrawableWrapper
                val background = drawable.callback as? View ?: return
                if (background.background !== drawable || !background.isAttachedToWindow) return
                val classic = regularTiles[drawable] ?: run {
                    var owner = background.parent as? View
                    var matches = false
                    while (owner != null && !matches) {
                        matches = backgrounds.any { it.declaringClass.isInstance(owner) && it.get(owner) === background }
                        owner = owner.parent as? View
                    }
                    regularTiles[drawable] = matches
                    matches
                }
                if (!classic) return
                val path = tilePath(drawable.drawable, wrapper, getPath) ?: return
                val canvas = param.args[0] as Canvas
                if (color != Color.TRANSPARENT && !isActiveTile(drawable, background)) {
                    drawTone(canvas, path, drawable, color)
                }
                if (stroke != null) drawOutline(canvas, path, background, stroke)
            }
        })
    }

    private fun tilePath(fill: Drawable?, wrapper: Class<*>, getPath: Method): Path? {
        val plate = if (fill is LayerDrawable && fill.numberOfLayers > 0) fill.getDrawable(0) else fill
        if (!wrapper.isInstance(plate)) return null
        return (getPath.invoke(plate) as? Path)?.takeUnless(Path::isEmpty)
    }

    private fun installMediaAppearance(loader: ClassLoader) {
        runCatching {
            val player = loader.loadClass("com.oplus.systemui.qs.media.OplusQsBaseMediaPanelView")
            val media = player.gridMethod("getTransitionDrawable").returnType
            val tags = loader.loadClass("com.oplus.systemui.qs.base.res.util.ViewTagUtils")
            val isSeparateShade = tags.gridMethod("getSepQSViewTag", View::class.java)
            val getProvider = media.getMethod("getPathProvider")
            val update = getProvider.returnType.gridMethod("updatePath", Drawable::class.java, Path::class.java,
                loader.loadClass("com.oplus.graphics.OplusPath"), Any::class.java)
            val path = Path()
            val nativePath = nativePathAdapter(loader, path)
            // This draw returns to the media drawable before its stock lighting pass.
            runCatching {
                XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
                    .invoke(null, media.gridMethod("draw", Canvas::class.java))
            }
            XposedBridge.hookMethod(media.superclass.gridMethod("draw", Canvas::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val overlay = tileTone
                    val stroke = elementOutline
                    if ((overlay == Color.TRANSPARENT && stroke == null) || param.hasThrowable() ||
                        !media.isInstance(param.thisObject)) return
                    val drawable = param.thisObject as Drawable
                    val background = drawable.callback as? View ?: return
                    if (!background.isAttachedToWindow || drawable.bounds.isEmpty) return
                    val supported = outlinedViews[background] ?: run {
                        var owner: View? = background
                        while (owner != null && !player.isInstance(owner)) owner = owner.parent as? View
                        (owner != null && isSeparateShade.invoke(null, owner) == true)
                            .also { outlinedViews[background] = it }
                    }
                    if (!supported) return
                    val provider = getProvider.invoke(drawable) ?: return
                    path.rewind()
                    update.invoke(provider, drawable, path, null, nativePath)
                    if (path.isEmpty) return
                    val canvas = param.args[0] as Canvas
                    if (overlay != Color.TRANSPARENT) drawTone(canvas, path, drawable, overlay)
                    if (stroke != null) drawOutline(canvas, path, background, stroke)
                }
            })
        }.onFailure { error ->
            GlassLogger.limited("ShadeGlass", "media_appearance") { "Control media appearance contract: $error" }
        }
    }

    private fun installSpecialOutlines(loader: ClassLoader) {
        val frame = runCatching {
            loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.deformation.DeformationFrameLayout")
        }.getOrNull()
        for ((name, draw) in listOf(
            "com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar" to "draw",
            "com.oplus.systemui.qs.base.spotlight.SpotLightImageButton" to "dispatchDraw",
            "com.oplus.systemui.qs.base.spotlight.SpotLightFrameLayout" to "dispatchDraw",
        )) runCatching {
            val type = loader.loadClass(name)
            val update = type.gridMethod("updateSpotLightPath", Path::class.java, Any::class.java)
            val scratch = Path()
            val nativePath = nativePathAdapter(loader, scratch)
            XposedBridge.hookMethod(type.gridMethod(draw, Canvas::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val stroke = elementOutline ?: return
                    val view = param.thisObject as View
                    if (param.hasThrowable() || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
                    val supported = outlinedViews[view] ?: (belongsToControl(view, frame)).also { outlinedViews[view] = it }
                    if (!supported) return
                    scratch.rewind()
                    update.invoke(view, scratch, nativePath)
                    if (!scratch.isEmpty) drawOutline(param.args[0] as Canvas, scratch, view, stroke)
                }
            })
        }.onFailure { error ->
            GlassLogger.limited("ShadeGlass", name) { "Control outline contract for $name: $error" }
        }
    }

    private fun nativePathAdapter(loader: ClassLoader, path: Path): Any? = runCatching {
        loader.loadClass("com.oplus.graphics.OplusPathAdapter")
            .getConstructor(Path::class.java, Int::class.javaPrimitiveType).newInstance(path, 1)
    }.getOrNull()

    private fun belongsToControl(view: View, frame: Class<*>?): Boolean {
        if (view.id != View.NO_ID) {
            val id = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
            if (id == "qs_edit_button" || id == "quicksettings_settings_button_remote") return true
        }
        if (frame == null) return false
        var parent: ViewParent? = view.parent
        repeat(7) {
            val current = parent ?: return false
            if (frame.isInstance(current)) return true
            parent = current.parent
        }
        return false
    }

    private fun drawTone(canvas: Canvas, path: Path, drawable: Drawable, overlay: Int) {
        tileTonePaint.color = overlay
        tileTonePaint.alpha = Color.alpha(overlay) * drawable.alpha / 255
        canvas.drawPath(path, tileTonePaint)
    }

    private fun drawOutline(canvas: Canvas, path: Path, view: View, stroke: ShadeGlassSettings.Outline) {
        val save = canvas.save()
        try {
            canvas.clipPath(path)
            outlinePaint.color = Color.BLACK
            outlinePaint.alpha = stroke.alpha
            outlinePaint.strokeWidth = 2f * stroke.widthDp * view.resources.displayMetrics.density
            canvas.drawPath(path, outlinePaint)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun stopRootDiscovery() {
        rootDiscovery?.unhook()
        rootDiscovery = null
    }
}
