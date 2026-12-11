package com.cosmod.launcherglass.xposed

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.SparseBooleanArray
import android.view.Gravity
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.cosmod.launcherglass.ui.StatusBarBlurSettings
import com.cosmod.launcherglass.ui.StatusBarBlurSettings.Control
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.util.IdentityHashMap
import java.util.function.Consumer
import kotlin.math.roundToInt

internal object ProgressiveStatusBarBlur {
    private const val TAG = "ProgressiveStatusBarBlur"
    private const val STATUS_BAR_WINDOW = 1
    private const val WINDOW_HIDDEN = 2
    private const val SHADE = 0
    private const val DEFAULT_DISPLAY = 0
    private const val MAX_BLUR_REGIONS = 32

    private val bars = IdentityHashMap<ViewGroup, StatusBar>()
    private val hiddenDisplays = SparseBooleanArray()
    @Volatile private var profile: StatusBarBlurProfile? = null
    private var installed = false
    private var shadeOpen = false
    private var keyguard = false

    // This contract runs inside the LSPosed-injected SystemUI process.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    fun install(loader: ClassLoader) {
        if (installed) return
        val hooks = mutableListOf<XC_MethodHook.Unhook>()
        runCatching {
            val bar = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowView")
            val stateCallback = loader.loadClass(
                "com.android.systemui.statusbar.window.StatusBarWindowStateController\$commandQueueCallback\$1"
            )
            val fromCallback = stateCallback.getDeclaredField("this\$0").apply { isAccessible = true }
            val windowState = fromCallback.type.getDeclaredField("windowState").apply { isAccessible = true }
            val displayId = fromCallback.type.getDeclaredField("thisDisplayId").apply { isAccessible = true }
            val statusStateController = loader.loadClass("com.android.systemui.statusbar.StatusBarStateControllerImpl")
            val getStatusState = statusStateController.getDeclaredMethod("getState").apply { isAccessible = true }
            val shade = loader.loadClass("com.oplus.systemui.shade.OplusShadeExpansionStateManagerExImpl")
            val aggregate = shade.getDeclaredField("panelExpansionState").apply { isAccessible = true }
            val function = loader.loadClass("kotlin.jvm.functions.Function1")
            val int = Int::class.javaPrimitiveType!!
            val boolean = Boolean::class.javaPrimitiveType!!

            hooks += XposedBridge.hookMethod(bar.getDeclaredMethod("onAttachedToWindow"), after { p ->
                val root = p.thisObject as ViewGroup
                bars.getOrPut(root) { StatusBar(root) }.update()
            })
            hooks += XposedBridge.hookMethod(bar.getDeclaredMethod("onDetachedFromWindow"), after { p ->
                bars.remove(p.thisObject as ViewGroup)?.dispose()
            })
            hooks += XposedBridge.hookMethod(stateCallback.getDeclaredMethod("setWindowState", int, int, int), after { p ->
                if (p.args[1] != STATUS_BAR_WINDOW) return@after
                val display = p.args[0] as Int
                val controller = fromCallback.get(p.thisObject) ?: return@after
                if (displayId.getInt(controller) != display) return@after
                val hidden = windowState.getInt(controller) == WINDOW_HIDDEN
                if (hiddenDisplays.get(display) == hidden) return@after
                if (hidden) hiddenDisplays.put(display, true) else hiddenDisplays.delete(display)
                refreshBars()
            })
            hooks += XposedBridge.hookMethod(statusStateController.getDeclaredMethod("setState", int, boolean), after { p ->
                val locked = getStatusState.invoke(p.thisObject) != SHADE
                if (keyguard == locked) return@after
                keyguard = locked
                refreshBars()
            })
            hooks += XposedBridge.hookMethod(
                shade.getDeclaredMethod("updateStateInternal", aggregate.type, int, function, function),
                after { p ->
                    val open = p.args[1] != 0
                    if (shadeOpen == open || p.args[0] !== aggregate.get(p.thisObject)) return@after
                    shadeOpen = open
                    refreshBars()
                },
            )
            // The stand-alone transparent window may reuse its BLAST buffer. Submit the OEM
            // region payload itself so its initial state cannot wait for a size/buffer change.
            val viewRoot = Class.forName("android.view.ViewRootImpl")
            val getView = viewRoot.getDeclaredMethod("getView")
            val getSurface = viewRoot.getDeclaredMethod("getSurfaceControl")
            val regions = Array<FloatArray>::class.java
            val setRegions = SurfaceControl.Transaction::class.java.getDeclaredMethod(
                "setBlurRegions", SurfaceControl::class.java, regions,
            )
            hooks += XposedBridge.hookMethod(
                viewRoot.getDeclaredMethod("dispatchBlurRegions", regions, Long::class.javaPrimitiveType),
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (profile == null) return
                        val layer = getView.invoke(param.thisObject) as? BlurLayer ?: return
                        runCatching {
                            val surface = getSurface.invoke(param.thisObject) as SurfaceControl
                            if (!surface.isValid) return
                            SurfaceControl.Transaction().use { transaction ->
                                setRegions.invoke(transaction, surface, param.args[0])
                                transaction.apply()
                            }
                            param.result = null
                            if ((param.args[0] as Array<*>).isNotEmpty()) layer.regionsSubmitted()
                        }.onFailure {
                            GlassLogger.limited(TAG, "regionDispatch") { "Status bar region delivery unavailable: $it" }
                        }
                    }
                },
            )
            installed = true
        }.onFailure {
            hooks.asReversed().forEach(XC_MethodHook.Unhook::unhook)
            GlassLogger.e(TAG, "Status bar contract unavailable", it)
        }
    }

    fun configure(prefs: Bundle, enabled: Boolean, loader: ClassLoader? = null) {
        val active = enabled && prefs.getBoolean(StatusBarBlurSettings.ENABLED)
        if (active && !installed && loader != null) install(loader)
        val next = if (installed && active) {
            StatusBarBlurProfile(
                intensity = StatusBarBlurSettings.read(prefs, Control.INTENSITY),
                height = StatusBarBlurSettings.read(prefs, Control.HEIGHT),
                smoothness = StatusBarBlurSettings.read(prefs, Control.SMOOTHNESS),
                dimming = StatusBarBlurSettings.read(prefs, Control.DIMMING),
            )
        } else null
        if (profile == next) return
        profile = next
        refreshBars()
    }

    fun diagnostics(): String = "status bar blur installed=$installed, enabled=${profile != null}, " +
        "windows=${bars.size}, regions=${bars.values.sumOf { it.regionCount }}"

    private fun after(callback: (XC_MethodHook.MethodHookParam) -> Unit) = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (!param.hasThrowable()) callback(param)
        }
    }

    private fun refreshBars() {
        for (bar in bars.values) bar.update()
    }

    private class StatusBar(private val root: ViewGroup) {
        private var windowManager: WindowManager? = null
        private var crossWindowBlur = false
        private var blurWindow: BlurWindow? = null
        private var clearLayer: View? = null
        private var unavailable = false
        private val onRootLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
        private val blurListener = Consumer<Boolean> { enabled ->
            if (windowManager != null && crossWindowBlur != enabled) {
                crossWindowBlur = enabled
                update()
            }
        }
        val regionCount get() = blurWindow?.layer?.regionCount ?: 0

        fun update() {
            val settings = profile
            if (settings == null) {
                dispose()
                unavailable = false
                return
            }
            val display = root.display ?: return
            val container = root.findViewById<View>(
                root.resources.getIdentifier("status_bar_container", "id", root.context.packageName)
            ) as? FrameLayout ?: return
            if (windowManager == null) {
                val manager = root.context.getSystemService(WindowManager::class.java) ?: return
                windowManager = manager
                crossWindowBlur = manager.isCrossWindowBlurEnabled
                root.addOnLayoutChangeListener(onRootLayout)
                manager.addCrossWindowBlurEnabledListener(root.context.mainExecutor, blurListener)
            }
            val headerOwnedByShade = display.displayId == DEFAULT_DISPLAY && (keyguard || shadeOpen)
            // The height in the actual status-bar LayoutParams includes the display cutout.
            // During status-bar launches stock temporarily owns a full-screen window instead.
            val nativeHeight = root.layoutParams?.height ?: 0
            val visible = nativeHeight > 0 && root.isShown && root.windowVisibility == View.VISIBLE &&
                crossWindowBlur && !hiddenDisplays.get(display.displayId) && !headerOwnedByShade
            if (!visible) {
                blurWindow?.layer?.visibility = View.INVISIBLE
                clearLayer?.visibility = View.INVISIBLE
                return
            }
            if (unavailable) return
            val effectHeight = settings.heightPixels(nativeHeight)
            runCatching {
                val window = blurWindow ?: createWindow(effectHeight).also { blurWindow = it }
                window.update(settings, effectHeight)
                if (clearLayer == null) {
                    val layer = BackgroundClear(container.context) {
                        if (windowManager != null) update()
                    }
                    clearLayer = layer
                    container.addView(layer, 0, FrameLayout.LayoutParams(-1, -1))
                }
                window.layer.visibility = View.VISIBLE
                if (window.layer.isComposited) clearLayer?.visibility = View.VISIBLE
            }.onFailure {
                unavailable = true
                removeWindow()
                GlassLogger.e(TAG, "Could not open the status bar blur window", it)
            }
        }

        private fun createWindow(height: Int): BlurWindow {
            val type = WindowManager.LayoutParams.TYPE_SYSTEM_DIALOG
            val context = root.context.createWindowContext(checkNotNull(root.display), type, null)
            val manager = checkNotNull(context.getSystemService(WindowManager::class.java))
            val params = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "CPIStatusBarBlur"
            }
            // The window is below the status glyphs and must pass through all application input.
            XposedHelpers.callMethod(params, "setTrustedOverlay")
            val layer = BlurLayer(context) { ready ->
                clearLayer?.visibility = if (ready) View.VISIBLE else View.INVISIBLE
            }
            manager.addView(layer, params)
            return BlurWindow(manager, params, layer)
        }

        fun dispose() {
            val manager = windowManager
            windowManager = null
            manager?.removeCrossWindowBlurEnabledListener(blurListener)
            root.removeOnLayoutChangeListener(onRootLayout)
            removeWindow()
        }

        private fun removeWindow() {
            blurWindow?.let { it.manager.removeViewImmediate(it.layer) }
            blurWindow = null
            clearLayer?.let { (it.parent as? ViewGroup)?.removeView(it) }
            clearLayer = null
        }
    }

    private class BlurWindow(
        val manager: WindowManager,
        private val params: WindowManager.LayoutParams,
        val layer: BlurLayer,
    ) {
        fun update(profile: StatusBarBlurProfile, height: Int) {
            layer.update(profile)
            if (params.height != height) {
                params.height = height
                manager.updateViewLayout(layer, params)
            }
        }
    }

    private class BackgroundClear(context: Context, private val onWindowVisibility: () -> Unit) : View(context) {
        private val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

        init {
            visibility = INVISIBLE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            onWindowVisibility()
        }

        override fun onDraw(canvas: Canvas) {
            if (canvas.isHardwareAccelerated) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            }
        }
    }

    private class BlurLayer(context: Context, private val onReady: (Boolean) -> Unit) : View(context) {
        private data class Geometry(val width: Int, val barHeight: Int, val density: Float, val profile: StatusBarBlurProfile)

        private val groups = ArrayList<Drawable>(MAX_BLUR_REGIONS)
        private val dimPaint = Paint()
        private var settings: StatusBarBlurProfile? = null
        private var geometry: Geometry? = null
        private var regionBridgeFailed = false
        private var firstFramePending = true
        private var activeRegions = 0
        private var drawBarHeight = 0
        private var dimHeight = 0
        @Volatile var isComposited = false
            private set
        val regionCount get() = if (isComposited) activeRegions else 0

        fun regionsSubmitted() {
            if (isComposited) return
            isComposited = true
            post {
                if (isComposited && drawBarHeight > 0 && isShown) onReady(true)
            }
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setWillNotDraw(false)
        }

        fun update(profile: StatusBarBlurProfile) {
            if (settings == profile) return
            settings = profile
            updateGeometry()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            firstFramePending = true
            updateGeometry()
        }

        override fun onDetachedFromWindow() {
            setBlurVisible(false)
            groups.clear()
            activeRegions = 0
            geometry = null
            super.onDetachedFromWindow()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateGeometry()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            updateGeometry()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            updateGeometry()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            updateGeometry()
        }

        private fun updateGeometry() {
            val current = settings
            if (current == null || firstFramePending || regionBridgeFailed || !isAttachedToWindow ||
                !isHardwareAccelerated || !isShown || windowVisibility != VISIBLE || width <= 0 || height < 2
            ) {
                setBlurVisible(false)
                return
            }
            val barHeight = height
            val density = resources.displayMetrics.density
            val previous = geometry
            if (previous == null || previous.width != width || previous.barHeight != barHeight ||
                previous.density != density || previous.profile != current
            ) {
                val next = Geometry(width, barHeight, density, current)
                if (!updateRegions(next)) return
                geometry = next
            }
            setBlurVisible(true)
        }

        private fun updateRegions(next: Geometry): Boolean = runCatching {
            val effectHeight = next.barHeight
            val count = effectHeight.coerceAtMost(MAX_BLUR_REGIONS)
            val radius = next.profile.radiusPixels(next.density)
            if (groups.size < count - 1) {
                val viewRoot = XposedHelpers.callMethod(this, "getViewRootImpl")
                while (groups.size < count - 1) {
                    val drawable = XposedHelpers.callMethod(viewRoot, "createBackgroundBlurDrawable") as Drawable
                    drawable.setVisible(false, false)
                    groups.add(drawable)
                }
            }
            // Each band mixes native blur over the live content. The last slice is fully clear.
            activeRegions = (count - 1).coerceAtLeast(0)
            for (index in groups.indices) {
                val drawable = groups[index]
                if (index >= activeRegions) {
                    drawable.setVisible(false, false)
                    continue
                }
                drawable.setBounds(0, effectHeight * index / count, next.width, effectHeight * (index + 1) / count)
                val strength = next.profile.coverage(index.toFloat() / (count - 1))
                XposedHelpers.callMethod(drawable, "setBlurRadius", next.profile.bandRadius(radius, strength))
                drawable.alpha = (255 * strength).roundToInt()
            }
            updateDimming(next.profile, effectHeight)
            // Geometry changes can update bounds or alpha with no visibility change.
            if (drawBarHeight > 0) {
                for (index in 0 until activeRegions) groups[index].setVisible(true, false)
                invalidate()
            }
            true
        }.getOrElse {
            regionBridgeFailed = true
            setBlurVisible(false)
            groups.forEach { drawable -> drawable.setVisible(false, false) }
            groups.clear()
            activeRegions = 0
            GlassLogger.e(TAG, "Could not create cross-window blur regions", it)
            false
        }

        private fun updateDimming(profile: StatusBarBlurProfile, effectHeight: Int) {
            dimHeight = if (profile.dimming > 0) effectHeight else 0
            if (dimHeight <= 0) {
                dimPaint.shader = null
                return
            }
            val samples = 9
            val colors = IntArray(samples) { index ->
                val alpha = profile.coverage(index.toFloat() / (samples - 1)) * profile.dimming / 100f
                Color.argb((255 * alpha).roundToInt(), 0, 0, 0)
            }
            dimPaint.shader = LinearGradient(0f, 0f, 0f, effectHeight.toFloat(), colors, null, Shader.TileMode.CLAMP)
        }

        private fun setBlurVisible(visible: Boolean) {
            val nextHeight = if (visible && activeRegions > 0) geometry?.barHeight ?: 0 else 0
            val wasVisible = drawBarHeight > 0
            drawBarHeight = nextHeight
            if (wasVisible != (nextHeight > 0)) {
                if (nextHeight == 0) {
                    isComposited = false
                    onReady(false)
                }
                for (index in 0 until activeRegions) groups[index].setVisible(nextHeight > 0, false)
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (!canvas.isHardwareAccelerated) return
            if (firstFramePending) {
                firstFramePending = false
                // Some builds make the root's hardware state available only on the first traversal.
                post(::updateGeometry)
            }
            if (drawBarHeight <= 0) return
            for (index in 0 until activeRegions) groups[index].draw(canvas)
            if (dimHeight > 0) canvas.drawRect(0f, 0f, width.toFloat(), dimHeight.toFloat(), dimPaint)
        }
    }
}
