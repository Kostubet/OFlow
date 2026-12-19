package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.widget.PopupWindow
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.OpticalSettings
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.WallpaperHelper
import de.robv.android.xposed.XC_MethodHook
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Materials for the stock COUI app shortcut menu and its submenu. */
internal object LauncherAppMenuGlass {
    private const val TAG = "LauncherAppMenuGlass"
    private const val CLEAR_BACKGROUND_SCOPE = "cpiClearAppMenuBackground"
    private const val BOUND_FRAME = "cpiAppMenuFrame"
    private const val MENU_ROOT = "cpiAppMenuRoot"
    private const val STOCK_EDGE = "cpiAppMenuStockEdge"

    private data class Material(val style: GlassStyle, val backgroundBlur: Boolean)
    private data class Frame(val bitmap: Bitmap, val area: Rect)

    @Volatile private var material: Material? = null
    private val main = Handler(Looper.getMainLooper())
    private val captures = Executors.newSingleThreadExecutor { Thread(it, "CPI app menu backdrop") }
    private val menus = WeakHashMap<View, Menu>()
    private val bindings = WeakHashMap<View, Menu>()
    private val clearBackground = ThreadLocal<Boolean>()
    private val outlinePath by lazy(::resolveOutlinePath)

    // Only used in the hooked launcher. A blocked field falls back to the COUI radius.
    @SuppressLint("SoonBlockedPrivateApi")
    private fun resolveOutlinePath() =
        runCatching { Outline::class.java.getDeclaredField("mPath").apply { isAccessible = true } }.getOrNull()

    fun update(settings: Bundle, moduleEnabled: Boolean, tone: com.cosmod.launcherglass.util.IconPalette.WallpaperTone?) {
        material = if (moduleEnabled && settings.getBoolean(FeatureSections.key("APP_MENU"))) {
            fun number(key: String) = settings.getInt(key, OpticalSettings.integers.getValue(key))
                .coerceIn(0, OpticalSettings.maximum(key))
            val scope = GlassEngineSettings.APP_MENU
            Material(
                GlassStyle(
                    liquid = number("app_menu_glass_style") == 1,
                    width = number("app_menu_glass_width"),
                    distortion = number("app_menu_glass_distortion"),
                    radius = number("app_menu_glass_blur"),
                    opacity = number("app_menu_glass_opacity"),
                    filter = null,
                    plateColor = MenuAppearance.tint(settings, "app_menu_glass_", tone),
                    menuCornerPercent = settings.getInt("app_menu_glass_corner", -1).coerceIn(-1, 50),
                    extendedLens = true,
                    surfaceScope = GlassSurface.APP_MENU,
                    dispersion = number("app_menu_glass_dispersion"),
                    newEngine = settings.getBoolean(scope) && !settings.getBoolean(GlassEngineSettings.softKey(scope)),
                    engineOptics = GlassEngineSettings.optics(settings, scope),
                ),
                backgroundBlur = settings.getBoolean("app_menu_background_blur", true),
            )
        } else null
    }

    fun install(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val container = loader.loadClass("com.android.launcher3.popup.view.COUIPopupListWindowContainer")
            val base = checkNotNull(container.superclass)
            val show = container.getDeclaredMethod("reorderAndShow")
            val getWindow = base.getDeclaredMethod("getMPopupListWindow").apply { isAccessible = true }
            val getLauncher = container.getDeclaredMethod("getMLauncher")
            check(PopupWindow::class.java.isAssignableFrom(getWindow.returnType))
            check(Activity::class.java.isAssignableFrom(getLauncher.returnType))
            val frameType = loader.loadClass("com.coui.appcompat.poplist.RoundFrameLayout")
            // COUI inflates both frames with attachToRoot=false and inserts them
            // into the popup content separately as the two menus open.
            val frameFields = generateSequence(getWindow.returnType) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .filter { it.type == frameType && !Modifier.isStatic(it.modifiers) }
                .map { it.apply { isAccessible = true } }
                .toList()
            val radius = frameType.getDeclaredMethod("getSmoothRadiusAndWeight").apply { isAccessible = true }
            val dragLayer = loader.loadClass("com.android.launcher3.OplusDragLayer")
            val blurFactory = loader.loadClass("com.android.launcher3.popup.PopupBlurView\$Companion")
                .getDeclaredMethod("getPopBlurView", Context::class.java, dragLayer)

            ModuleHooks.hookMethod(show, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val settings = material ?: return
                    param.setObjectExtra(CLEAR_BACKGROUND_SCOPE, clearBackground.get())
                    clearBackground.set(!settings.backgroundBlur)
                    val popup = getWindow.invoke(param.thisObject) as? PopupWindow
                    val root = popup?.contentView
                    val launcher = getLauncher.invoke(param.thisObject) as? Activity
                    if (root == null || launcher == null) {
                        GlassLogger.limited(TAG, "menu-content-missing") { "App menu window has no content or launcher" }
                        return
                    }
                    menus[root]?.release(root)
                    val frames = frameFields.mapNotNull { it.get(popup) as? View }.distinct()
                    if (frames.isEmpty()) {
                        GlassLogger.limited(TAG, "menu-frames-missing") { "COUI popup has no material frames" }
                        return
                    }
                    val menu = Menu(frames, DockMaterial.holdMenuGeometry(launcher.window.decorView)) { view ->
                        runCatching { (radius.invoke(view) as? FloatArray)?.firstOrNull() }
                            .getOrNull()?.takeIf { it.isFinite() && it > 0f }
                            ?: 24f * view.resources.displayMetrics.density
                    }
                    menus[root] = menu
                    frames.forEach {
                        bindings[it] = menu
                        it.addOnAttachStateChangeListener(menu)
                    }
                    param.setObjectExtra(MENU_ROOT, root)
                    root.addOnAttachStateChangeListener(menu)
                    if (root.isAttachedToWindow) menu.onViewAttachedToWindow(root)
                    GlassLogger.limited(TAG, "menu-frames-bound") { "Found ${frames.size} COUI material frames" }
                    menu.capture(launcher, root)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val previous = param.getObjectExtra(CLEAR_BACKGROUND_SCOPE) as? Boolean
                    if (previous == null) clearBackground.remove() else clearBackground.set(previous)
                    val root = param.getObjectExtra(MENU_ROOT) as? View ?: return
                    val menu = menus[root] ?: return
                    if (param.hasThrowable()) {
                        menu.release(root)
                    } else if (!root.isAttachedToWindow) {
                        main.postDelayed({
                            if (!root.isAttachedToWindow && menus[root] === menu) menu.release(root)
                        }, 1000L)
                    }
                }
            })

            ModuleHooks.hookMethod(blurFactory, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    // Keep the OEM animator, selected icon and close listeners.
                    if (clearBackground.get() == true) (param.result as? View)?.visibility = View.INVISIBLE
                }
            })

            val retainMaterial = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (bindings.isEmpty()) return
                    val view = param.thisObject as? View ?: resolveLegacyBlurTarget(param.thisObject) ?: return
                    val menu = bindings[view] ?: return
                    if (menu.frame == null || material == null) return
                    param.setObjectExtra(BOUND_FRAME, view)
                    menu.restoreBackground(view)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.getObjectExtra(BOUND_FRAME) as? View ?: return
                    if (!param.hasThrowable()) bindings[view]?.applyBackground(view)
                }
            }
            // The native builder can replace the drawable during menu morphs or theme refreshes.
            // Give it its own drawable during both calls so it never caches the CPI wrapper.
            val modern = runCatching {
                check(frameType.getDeclaredField("w").type == Float::class.javaPrimitiveType)
                frameType.getDeclaredMethod("onMaterialStateChange", Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType)
            }.getOrNull()
            if (modern != null) {
                ModuleHooks.hookMethod(modern, retainMaterial)
            } else runCatching {
                val builder = frameType.getDeclaredField("w").type
                val target = builder.getDeclaredField("b").apply { isAccessible = true }
                check(target.type == View::class.java)
                val apply = builder.getDeclaredMethod("a")
                val refresh = builder.getDeclaredMethod("e", String::class.java)
                check(apply.returnType == Void.TYPE && refresh.returnType == Void.TYPE)
                legacyBlurTarget = target
                ModuleHooks.hookMethod(apply, retainMaterial)
                ModuleHooks.hookMethod(refresh, retainMaterial)
            }
            runCatching {
                val edge = frameType.getDeclaredField(if (modern != null) "G" else "A").apply { isAccessible = true }
                check(edge.type == Boolean::class.javaPrimitiveType)
                val draw = frameType.getDeclaredMethod("onDraw", Canvas::class.java)
                ModuleHooks.hookMethod(draw, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        if ((view.background as? GlassBackground)?.drawn != true || !edge.getBoolean(view)) return
                        // CPI already draws the optical rim. Keep the native touch spotlight.
                        edge.setBoolean(view, false)
                        param.setObjectExtra(STOCK_EDGE, true)
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.getObjectExtra(STOCK_EDGE) == true) edge.setBoolean(param.thisObject, true)
                    }
                })
            }.onFailure {
                GlassLogger.limited(TAG, "menu-native-edge") { "Stock popup edge hook unavailable" }
            }
            runCatching {
                val nativeSpotlight = frameType.getDeclaredField(if (modern != null) "s" else "d").apply { isAccessible = true }
                val spotlightEnabled = frameType.getDeclaredField(if (modern != null) "F" else "z").apply { isAccessible = true }
                val spotlightFollowsTouch = frameType.getDeclaredField(if (modern != null) "H" else "B").apply { isAccessible = true }
                val dispatch = frameType.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
                ModuleHooks.hookMethod(dispatch, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        val background = view.background as? GlassBackground ?: return
                        if (!background.drawn) return
                        // Use the COUI spotlight if the native frame already draws it.
                        if (spotlightEnabled.getBoolean(view) && spotlightFollowsTouch.getBoolean(view) &&
                            nativeSpotlight.get(view) != null) return
                        (param.args[0] as? MotionEvent)?.let(background::onTouch)
                    }
                })
            }.onFailure {
                GlassLogger.limited(TAG, "menu-spotlight") { "Touch spotlight hook unavailable" }
            }
            GlassLogger.i(TAG, "App menu material available in CPI build ${BuildConfig.VERSION_CODE}")
        }.onFailure {
            GlassLogger.limited(TAG, "menu-compatibility") {
                "Using stock app menu material: ${it.javaClass.simpleName}: ${it.message}"
            }
        }
    }

    private var legacyBlurTarget: java.lang.reflect.Field? = null

    private fun resolveLegacyBlurTarget(builder: Any): View? =
        legacyBlurTarget?.takeIf { it.declaringClass.isInstance(builder) }?.get(builder) as? View

    private class Menu(
        frames: List<View>,
        private val releaseDock: () -> Unit,
        private val radius: (View) -> Float,
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val frames = frames.map { WeakReference(it) }
        private val backgrounds = WeakHashMap<View, GlassBackground>()
        private val rendered = WeakHashMap<View, Boolean>()
        private var observer: ViewTreeObserver? = null
        var frame: Frame? = null
            private set
        @Volatile private var released = false

        fun reportDraw(view: View, style: GlassStyle) {
            if (rendered.put(view, true) != null) return
            val engine = when {
                !style.liquid -> "Frosted"
                style.newEngine -> "New Engine"
                style.engineOptics.softWidth != null -> "Soft Light"
                else -> "Liquid Glass"
            }
            val panel = frames.indexOfFirst { it.get() === view } + 1
            GlassLogger.limited(TAG, "menu-rendered", 25) {
                "Rendered $engine on COUI panel $panel with ${style.radius} dp blur"
            }
        }

        fun applyBackground(view: View) {
            if (released || frame == null || material == null || !view.isAttachedToWindow) return
            val current = view.background
            val previous = backgrounds[view]
            if (previous != null && current === previous) return
            val drawable = if (previous != null && previous.original === current) previous
                else GlassBackground(view, this, current, radius(view))
            backgrounds[view] = drawable
            view.background = drawable
        }

        fun restoreBackground(view: View) {
            val drawable = backgrounds[view] ?: return
            if (view.background === drawable) view.background = drawable.original
        }

        fun capture(launcher: Activity, root: View) {
            val decor = launcher.window.decorView
            val width = decor.width
            val height = decor.height
            if (width <= 0 || height <= 0 || !decor.isAttachedToWindow) {
                GlassLogger.limited(TAG, "menu-workspace-unavailable") { "Launcher window is not ready to copy" }
                return
            }
            val location = IntArray(2).also(decor::getLocationOnScreen)
            val area = Rect(location[0], location[1], location[0] + width, location[1] + height)
            val scale = minOf(1f, 800f / width, 1560f / height)
            val captureWidth = (width * scale).roundToInt().coerceAtLeast(1)
            val captureHeight = (height * scale).roundToInt().coerceAtLeast(1)
            val context = launcher.applicationContext
            val rootReference = WeakReference(root)
            val workspace = Bitmap.createBitmap(captureWidth, captureHeight, Bitmap.Config.ARGB_8888)
            fun submit(workspaceFrame: Bitmap?) {
                captures.execute {
                    if (released) {
                        workspaceFrame?.recycle()
                        return@execute
                    }
                    val bitmap = runCatching {
                        composeBackdrop(context, area, captureWidth, captureHeight, workspaceFrame)
                    }.onFailure { error ->
                        GlassLogger.limited(TAG, "menu-backdrop-composite") {
                            "Could not combine wallpaper and launcher window: ${error.javaClass.simpleName}"
                        }
                    }.getOrNull() ?: workspaceFrame
                    if (bitmap !== workspaceFrame) workspaceFrame?.recycle()
                    if (bitmap == null) {
                        GlassLogger.limited(TAG, "menu-backdrop-missing") { "No backdrop for the app menu" }
                        return@execute
                    }
                    bitmap.prepareToDraw()
                    main.post {
                        val target = rootReference.get()
                        if (target == null || menus[target] !== this || material == null) {
                            bitmap.recycle()
                        } else {
                            frame = Frame(bitmap, area)
                            frames.forEach { reference -> reference.get()?.let(::applyBackground) }
                            target.invalidate()
                        }
                    }
                }
            }
            // The menu has its own window. Only copy the launcher's window, before
            // ColorOS adds the full-screen blur view to it.
            @Suppress("DEPRECATION")
            try {
                PixelCopy.request(launcher.window, workspace, { result ->
                    if (result == PixelCopy.SUCCESS) submit(workspace)
                    else {
                        workspace.recycle()
                        submit(null)
                    }
                }, main)
            } catch (_: IllegalArgumentException) {
                workspace.recycle()
                submit(null)
            }
        }

        override fun onViewAttachedToWindow(view: View) {
            if (menus[view] === this) {
                observer = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            } else if (bindings[view] === this) {
                view.post { applyBackground(view) }
            }
        }

        override fun onPreDraw(): Boolean {
            backgrounds.forEach { (view, background) ->
                if (view.background !== background) applyBackground(view)
                else if (background.updateTransform(view)) view.invalidate()
            }
            return true
        }

        override fun onViewDetachedFromWindow(view: View) {
            if (menus[view] === this) {
                release(view)
            } else if (bindings[view] === this) {
                restoreBackground(view)
                backgrounds.remove(view)?.stopSpotlight()
                AlertGlassLens.forget(view)
            }
        }

        fun release(root: View) {
            released = true
            releaseDock()
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
            if (menus[root] === this) menus.remove(root)
            root.removeOnAttachStateChangeListener(this)
            frames.forEach { reference ->
                val view = reference.get() ?: return@forEach
                view.removeOnAttachStateChangeListener(this)
                restoreBackground(view)
                if (bindings[view] === this) bindings.remove(view)
                AlertGlassLens.forget(view)
            }
            backgrounds.values.forEach(GlassBackground::stopSpotlight)
            backgrounds.clear()
            frame = null
        }
    }

    private fun composeBackdrop(context: Context, area: Rect, width: Int, height: Int, workspace: Bitmap?): Bitmap? {
        if (workspace != null && !workspace.hasAlpha()) return workspace
        val snapshot = WallpaperHelper.readSystemSnapshot(context, maxSide = 1560)
            ?: return workspace
        var wallpaper = snapshot
        try {
            if (snapshot.config == Bitmap.Config.HARDWARE) {
                wallpaper = snapshot.copy(Bitmap.Config.ARGB_8888, false) ?: return workspace
            }
            // PixelCopy's destination already has the required size and color space.
            // Fill its transparent background in-place to avoid a second full bitmap.
            val result = workspace ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            val dest = RectF(0f, 0f, width.toFloat(), height.toFloat())
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            if (workspace != null) paint.blendMode = BlendMode.DST_OVER
            val source = WallpaperFootprint.source(wallpaper, area.right, area.bottom, RectF(area))
            val sx = width / source.width()
            val sy = height / source.height()
            paint.shader = GlassGeometry.wallpaperShader(wallpaper).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(sx, sy)
                    postTranslate(-source.left * sx, -source.top * sy)
                })
            }
            canvas.drawRect(dest, paint)
            return result
        } finally {
            if (wallpaper !== snapshot) wallpaper.recycle()
            snapshot.recycle()
        }
    }

    private class GlassBackground(
        view: View,
        private val menu: Menu,
        val original: Drawable?,
        private val radius: Float,
    ) : Drawable() {
        private val owner = WeakReference(view)
        private val shape = AlertContour.Shape()
        private val previousBounds = Rect()
        private val nativeOutline = Outline()
        private val outlineBounds = Rect()
        private val transform = Matrix()
        private val previousTransform = Matrix()
        private val windowLocation = IntArray(2)
        private var windowX = Int.MIN_VALUE
        private var windowY = Int.MIN_VALUE
        private var inputStyle: GlassStyle? = null
        private var themedStyle: GlassStyle? = null
        private var nightMode = false
        private var opacity = 255
        private val spotlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val spotlightMatrix = Matrix()
        private val spotlight by lazy {
            RadialGradient(0f, 0f, 1f, intArrayOf(Color.WHITE, 0x55ffffff, 0x00ffffff),
                floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP)
        }
        private var spotlightAnimator: ValueAnimator? = null
        private var spotlightAlpha = 0
        private var pointer = MotionEvent.INVALID_POINTER_ID
        private var spotlightX = 0f
        private var spotlightY = 0f

        fun onTouch(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    spotlightX = event.x
                    spotlightY = event.y
                    pointer = event.getPointerId(0)
                    fadeSpotlight(34, 95L)
                }
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(pointer)
                    if (index < 0) return
                    spotlightX = event.getX(index)
                    spotlightY = event.getY(index)
                    invalidateSelf()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releaseSpotlight()
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == pointer) releaseSpotlight()
                }
            }
        }

        private fun releaseSpotlight() {
            pointer = MotionEvent.INVALID_POINTER_ID
            fadeSpotlight(0, 190L)
        }

        private fun fadeSpotlight(alpha: Int, durationMs: Long) {
            spotlightAnimator?.cancel()
            spotlightAnimator = ValueAnimator.ofInt(spotlightAlpha, alpha).apply {
                duration = durationMs
                addUpdateListener {
                    spotlightAlpha = it.animatedValue as Int
                    invalidateSelf()
                }
                start()
            }
        }

        fun stopSpotlight() {
            spotlightAnimator?.cancel()
            spotlightAnimator = null
            pointer = MotionEvent.INVALID_POINTER_ID
            spotlightAlpha = 0
        }

        private fun drawSpotlight(canvas: Canvas, shape: AlertContour.Shape) {
            if (spotlightAlpha == 0) return
            val reach = minOf(shape.bounds.width(), shape.bounds.height()) * .42f
            spotlightMatrix.setScale(reach, reach)
            spotlightMatrix.postTranslate(spotlightX, spotlightY)
            spotlight.setLocalMatrix(spotlightMatrix)
            spotlightPaint.shader = spotlight
            spotlightPaint.alpha = spotlightAlpha * opacity / 255
            canvas.drawPath(shape.path, spotlightPaint)
        }
        var drawn = false
            private set

        fun updateTransform(view: View): Boolean {
            // Scale and translation can change on the RenderNode alone while the
            // background display list keeps sampling its first screen position.
            transform.reset()
            view.transformMatrixToGlobal(transform)
            view.getLocationOnScreen(windowLocation)
            if (transform == previousTransform && windowX == windowLocation[0] && windowY == windowLocation[1]) return false
            previousTransform.set(transform)
            windowX = windowLocation[0]
            windowY = windowLocation[1]
            return true
        }

        private var lastCorner = -2

        private fun contour(view: View, percent: Int): AlertContour.Shape {
            if (previousBounds == bounds && lastCorner == percent) return shape
            lastCorner = percent
            previousBounds.set(bounds)
            nativeOutline.setEmpty()
            view.outlineProvider?.getOutline(view, nativeOutline)
            shape.radius = radius
            shape.bounds.set(bounds)
            shape.path.rewind()
            if (nativeOutline.getRect(outlineBounds) && !outlineBounds.isEmpty) {
                shape.bounds.set(outlineBounds)
                if (nativeOutline.radius > 0f) shape.radius = nativeOutline.radius
            } else {
                val path = runCatching { outlinePath?.get(nativeOutline) as? Path }.getOrNull()
                if (path != null && !path.isEmpty) {
                    path.computeBounds(shape.bounds, true)
                    shape.path.set(path)
                }
            }
            if (percent >= 0) {
                shape.path.rewind()
                shape.radius = minOf(shape.bounds.width(), shape.bounds.height()) * percent / 100f
            }
            shape.radius = shape.radius.coerceAtMost(minOf(shape.bounds.width(), shape.bounds.height()) * .5f)
            if (shape.path.isEmpty) shape.path.addRoundRect(shape.bounds, shape.radius, shape.radius, Path.Direction.CW)
            shape.revision++
            return shape
        }

        private fun withDarkening(style: GlassStyle, dark: Boolean): GlassStyle {
            if (style.opacity == 0) return style
            val cached = themedStyle
            if (cached != null && inputStyle === style && nightMode == dark) return cached
            // Shade the sampled backdrop before the lens adds reflections. Keep
            // some backdrop detail readable through the glass at 100% darkening.
            val amount = style.opacity * .0075f
            val gain = 1f - amount
            val tint = style.plateColor ?: if (dark) 0xff121212.toInt() else 0xfffcfcfc.toInt()
            val filter = ColorMatrixColorFilter(floatArrayOf(
                gain, 0f, 0f, 0f, amount * android.graphics.Color.red(tint),
                0f, gain, 0f, 0f, amount * android.graphics.Color.green(tint),
                0f, 0f, gain, 0f, amount * android.graphics.Color.blue(tint),
                0f, 0f, 0f, 1f, 0f,
            ))
            return style.copy(filter = filter).also {
                inputStyle = style
                themedStyle = it
                nightMode = dark
            }
        }

        override fun draw(canvas: Canvas) {
            drawn = false
            val view = owner.get()
            val frame = menu.frame
            val style = material?.style
            if (Build.VERSION.SDK_INT >= 33 && view != null && frame != null && style != null &&
                canvas.isHardwareAccelerated && !bounds.isEmpty) {
                val dark = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
                drawn = runCatching {
                    AlertGlassLens.renderMenu(canvas, view, frame.bitmap, frame.area, contour(view, style.menuCornerPercent), opacity,
                        withDarkening(style, dark))
                }.onFailure { error ->
                    GlassLogger.limited(TAG, "menu-render-error") {
                        "App menu glass render failed: ${error.javaClass.simpleName}: ${error.message}"
                    }
                }.getOrDefault(false)
                if (drawn) {
                    EdgeLight.drawPath(canvas, shape.path, shape.bounds, view, opacity / 255f, com.cosmod.launcherglass.ui.EdgeSettings.appMenu)
                    drawSpotlight(canvas, shape)
                    menu.reportDraw(view, style)
                    return
                }
            }
            original?.let {
                it.bounds = bounds
                it.draw(canvas)
            }
        }

        override fun setAlpha(alpha: Int) {
            opacity = alpha
            invalidateSelf()
        }
        override fun getAlpha() = opacity
        override fun setColorFilter(colorFilter: ColorFilter?) {
            original?.colorFilter = colorFilter
            invalidateSelf()
        }
        @Suppress("DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun getOutline(outline: Outline) {
            if (original != null) {
                original.bounds = bounds
                original.getOutline(outline)
            } else {
                outline.setRoundRect(bounds, radius)
            }
        }
        override fun getPadding(padding: Rect) = original?.getPadding(padding) ?: false
    }
}
