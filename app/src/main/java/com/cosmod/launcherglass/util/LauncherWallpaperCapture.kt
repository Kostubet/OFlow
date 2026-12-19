package com.cosmod.launcherglass.util

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import android.os.SystemClock
import android.app.WallpaperManager
import com.cosmod.launcherglass.xposed.PrefsHelper
import com.cosmod.launcherglass.ui.SettingsProvider
import java.lang.reflect.Method

/** One-shot use of the launcher's native behind-window bitmap factory. */
object LauncherWallpaperCapture {
    private data class CaptureApi(val type: Class<*>,val callback: Class<*>,val frameMethod: String,
        val start: Method,val stop: Method)
    private var captureApi: CaptureApi? = null
    private var apiResolved = false

    private fun isValidCaptureClass(type: Class<*>?): Boolean {
        if (type == null) return false
        val hasConstructor = type.declaredConstructors.any { c ->
            c.parameterTypes.size == 2 &&
                Context::class.java.isAssignableFrom(c.parameterTypes[0]) &&
                c.parameterTypes[1].name.contains("SurfaceControl")
        }
        if (!hasConstructor) return false

        val hasStartMethod = type.declaredMethods.any { method ->
            method.parameterTypes.size == 1 && method.parameterTypes[0].isInterface &&
                method.parameterTypes[0].methods.any { callback -> callback.parameterTypes.any { it == Bitmap::class.java } }
        }
        if (!hasStartMethod) return false

        val hasStopMethod = type.declaredMethods.any { method ->
            method.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) &&
                method.returnType == java.lang.Void.TYPE
        }
        return hasStopMethod
    }

    private fun findCaptureClass(context: Context): Class<*>? {
        val loader = context.classLoader

        // 1. Resolve from MaterialBlurAnimHelper factory field
        try {
            val helperClass = XposedHelpers.findClassIfExists(
                "com.android.launcher3.uioverrides.states.blurdrawable.MaterialBlurAnimHelper", loader
            )
            if (helperClass != null) {
                for (field in helperClass.declaredFields) {
                    if (field.name == "mStaticWallpaperBlurFactory" || field.name.endsWith("Factory", ignoreCase = true)) {
                        val cls = field.type
                        if (isValidCaptureClass(cls)) return cls
                    }
                }
            }
        } catch (_: Throwable) {}

        // 2. Resolve from ClockWallpaperObserver factory field
        try {
            val clockClass = XposedHelpers.findClassIfExists(
                "com.android.launcher3.inspirationclock.ClockWallpaperObserver", loader
            )
            if (clockClass != null) {
                for (field in clockClass.declaredFields) {
                    if (field.name.contains("Factory", ignoreCase = true)) {
                        val cls = field.type
                        if (isValidCaptureClass(cls)) return cls
                    }
                }
            }
        } catch (_: Throwable) {}

        // 3. Known obfuscated candidates across ColorOS launcher builds (e.g. un.c on 17.3.12, tn.c on 17.3.9)
        for (name in listOf("un.c", "tn.c", "vn.c", "wn.c", "sn.c", "rn.c")) {
            try {
                val cls = XposedHelpers.findClassIfExists(name, loader) ?: continue
                if (isValidCaptureClass(cls)) return cls
            } catch (_: Throwable) {}
        }
        return null
    }

    @Synchronized private fun api(context: Context): CaptureApi? {
        if(apiResolved)return captureApi
        apiResolved=true
        return try {
            val type = findCaptureClass(context) ?: error("Wallpaper factory class unavailable")
            val start=type.declaredMethods.firstOrNull { method ->
                method.parameterTypes.size==1 && method.parameterTypes[0].isInterface &&
                    method.parameterTypes[0].methods.any { callback -> callback.parameterTypes.any { it==Bitmap::class.java } }
            } ?: error("Wallpaper bitmap callback unavailable")
            val callback=start.parameterTypes[0]
            val frame=callback.methods.first { method -> method.parameterTypes.any { it==Bitmap::class.java } }
            val stop=type.declaredMethods.first { method ->
                method.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) &&
                    method.returnType==Void.TYPE
            }
            start.isAccessible=true;stop.isAccessible=true
            CaptureApi(type,callback,frame.name,start,stop).also {
                captureApi=it
                GlassLogger.i("WallpaperCapture","Resolved native capture callback: ${callback.name} in ${type.name}")
            }
        } catch(t:Throwable) {
            GlassLogger.i("WallpaperCapture","Native capture API unavailable on this launcher: ${t.message}")
            null
        }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var isLiveWallpaper: Boolean? = null
    @Volatile private var mirrorUnavailable = false
    private var wallpaperExchange: WallpaperFrameExchange.Source? = null
    @Volatile private var window: WeakReference<View>? = null
    private var focusListener:android.view.ViewTreeObserver.OnWindowFocusChangeListener?=null
    @Volatile private var motionFactory: Any? = null
    private var motionState = WallpaperMotionState()
    private var motionFrames: LiveFrameQueue<Bitmap>? = null
    @Volatile private var lastFrameMs = 0L
    private var watchStartedMs = 0L
    private var surfaceRetries = 0
    private var rateOwner: WeakReference<View>? = null
    private var previousRate = 0f

    private const val BLUR_FREQUENCY_120FPS = 1
    private const val BLUR_FREQUENCY_60FPS = 2
    @Volatile private var boostedFactory: Any? = null
    @Volatile private var frequencyBoostSent = false
    @Volatile private var loggedFrequencyBoost = false

    // Launcher 17.5.5 copies manager.k into each new drawable registration.
    // Sending only a binder request before registration can leave 48 ms pacing.
    private class LauncherRate(
        val manager: Any, val field: java.lang.reflect.Field,
        val setter: Method, val context: Context
    ) {
        private val frequency = WallpaperFrequency()
        fun update(stop: Boolean = false): Boolean =
            runCatching {
                val current = field.getInt(manager)
                val next = if (stop) frequency.restore(current) else frequency.request(current)
                if (next != null) {
                    setter.invoke(null, next, context)
                    GlassLogger.i("WallpaperCapture", "Launcher frequency $current -> ${field.getInt(manager)}")
                }
                val actual = field.getInt(manager)
                if (stop && actual != 1) frequency.clear()
                !stop && actual == 1
            }.getOrElse {
                GlassLogger.e("WallpaperCapture", "Launcher rate update failed", it)
                false
            }
    }

    private var launcherRate: LauncherRate? = null

    private fun launcherRateFor(factory: Class<*>, context: Context): LauncherRate? = runCatching {
        if (factory.name != "tr0" || context.packageName != "com.android.launcher" ||
            context.packageManager.getPackageInfo(context.packageName, 0).versionName != "17.5.5") return null
        val loader = factory.classLoader ?: return null
        val managerType = loader.loadClass("com.oplus.posteffect.manager.b")
        val companionField = managerType.getDeclaredField("n")
        if (!java.lang.reflect.Modifier.isStatic(companionField.modifiers)) return null
        companionField.isAccessible = true
        val companion = companionField.get(null) ?: return null
        val getter = companion.javaClass.getDeclaredMethod("n", Context::class.java)
        if (getter.returnType != managerType) return null
        getter.isAccessible = true
        val manager = getter.invoke(companion, context.applicationContext) ?: return null
        val field = managerType.getDeclaredField("k")
        if (field.type != Integer.TYPE || java.lang.reflect.Modifier.isStatic(field.modifiers)) return null
        field.isAccessible = true
        val setter = loader.loadClass("ib0")
            .getDeclaredMethod("R", Integer.TYPE, Context::class.java)
        if (!java.lang.reflect.Modifier.isStatic(setter.modifiers) || setter.returnType != Void.TYPE) return null
        setter.isAccessible = true
        LauncherRate(manager, field, setter, context)
    }.getOrNull()

    private fun implementsInterface(cls: Class<*>?, targetName: String): Boolean {
        var cur = cls
        while (cur != null) {
            if (cur.interfaces.any { it.name == targetName || implementsInterface(it, targetName) }) return true
            cur = cur.superclass
        }
        return false
    }

    private fun extractBlurServicePair(connector: Any): Pair<Any, Any>? {
        var connection: Any? = null
        var service: Any? = null
        for (field in connector.javaClass.declaredFields) {
            if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
            field.isAccessible = true
            val v = field.get(connector) ?: continue
            if (connection == null && implementsInterface(v.javaClass, "com.oplus.blur.session.IBlurConnection")) {
                connection = v
            }
            if (service == null && implementsInterface(v.javaClass, "com.oplus.blur.session.IBlurService")) {
                service = v
            }
        }
        return if (connection != null && service != null) connection to service else null
    }

    private fun applyBlurFrequency(factory: Any?, frequency: Int): Boolean {
        if (factory == null) return false
        return runCatching {
            val manager = factory.javaClass.declaredFields.firstNotNullOfOrNull { field ->
                if (java.lang.reflect.Modifier.isStatic(field.modifiers)) null
                else {
                    field.isAccessible = true
                    field.get(factory)?.takeIf { it.javaClass.name.startsWith("com.oplus.posteffect.manager.") }
                }
            } ?: return@runCatching false

            val directSet = runCatching {
                manager.javaClass.getMethod("setBlurFrequency", Int::class.javaPrimitiveType)
            }.getOrNull()
            if (directSet != null) {
                directSet.isAccessible = true
                directSet.invoke(manager, frequency)
                if (frequency == BLUR_FREQUENCY_120FPS && !loggedFrequencyBoost) {
                    loggedFrequencyBoost = true
                    GlassLogger.i("WallpaperCapture", "Boosted ColorOS BlurService capture cadence to 120 FPS")
                }
                return@runCatching true
            }

            // Do not guess an unrelated integer field on unknown firmware.
            val freqField = runCatching { manager.javaClass.getDeclaredField("windowBlurFrequency") }
                .getOrNull()?.takeIf { it.type == Int::class.javaPrimitiveType && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            if (freqField != null) {
                freqField.isAccessible = true
                freqField.setInt(manager, frequency)
            }

            // Prefer zero-arg method returning a manager.* ServiceConnector, then fall back to Lazy fields.
            var pair: Pair<Any, Any>? = null
            for (method in manager.javaClass.declaredMethods) {
                if (method.parameterCount != 0) continue
                val rName = method.returnType.name
                if (!rName.startsWith("com.oplus.posteffect.manager.") || rName == manager.javaClass.name) continue
                method.isAccessible = true
                val connector = runCatching { method.invoke(manager) }.getOrNull() ?: continue
                val candidate = extractBlurServicePair(connector)
                if (candidate != null) {
                    pair = candidate
                    break
                }
            }
            if (pair == null) {
                for (field in manager.javaClass.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                    field.isAccessible = true
                    val raw = field.get(manager) ?: continue
                    val connector = if (raw.javaClass.name.startsWith("com.oplus.posteffect.manager.")) {
                        raw
                    } else {
                        val getValue = runCatching { raw.javaClass.getMethod("getValue") }.getOrNull()
                        if (getValue != null) runCatching { getValue.invoke(raw) }.getOrNull() else null
                    } ?: continue
                    if (!connector.javaClass.name.startsWith("com.oplus.posteffect.manager.")) continue
                    val candidate = extractBlurServicePair(connector)
                    if (candidate != null) {
                        pair = candidate
                        break
                    }
                }
            }
            if (pair == null) return@runCatching false

            val (connection, service) = pair
            val aidlSet = service.javaClass.methods.firstOrNull { m ->
                m.name == "setBlurFrequency" &&
                    m.parameterTypes.size == 2 &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType
            } ?: return@runCatching false
            aidlSet.isAccessible = true
            aidlSet.invoke(service, connection, frequency)
            if (frequency == BLUR_FREQUENCY_120FPS && !loggedFrequencyBoost) {
                loggedFrequencyBoost = true
                GlassLogger.i("WallpaperCapture", "Boosted ColorOS BlurService capture cadence to 120 FPS")
            }
            true
        }.getOrDefault(false)
    }

    private fun releaseRate() {
        val owner = rateOwner?.get()
        rateOwner = null
        if (android.os.Build.VERSION.SDK_INT >= 35 && owner != null && owner.requestedFrameRate == 120f) {
            owner.requestedFrameRate = previousRate
        }
    }

    private var interactionUntil = 0L
    private val finishInteraction = object : Runnable {
        override fun run() {
            val left = interactionUntil - SystemClock.uptimeMillis()
            if (left > 0) main.postDelayed(this, left)
            else if (motionFactory == null) releaseRate()
        }
    }

    /** Static wallpaper needs high refresh during a swipe, without a capture session. */
    fun onWorkspaceInteraction() {
        (motionFactory as? WallpaperMirrorCapture)?.let { setMirrorIdle(it, false) }
        if (android.os.Build.VERSION.SDK_INT < 35 || motionFactory != null ||
            !PrefsHelper.enabled || !PrefsHelper.wallpaperEffectsEnabled) return
        val now = SystemClock.uptimeMillis()
        if (interactionUntil <= now) {
            main.removeCallbacks(finishInteraction)
            main.postDelayed(finishInteraction, 350L)
        }
        interactionUntil = now + 350L
        updateRate()
    }

    private fun updateRate() {
        if (android.os.Build.VERSION.SDK_INT < 35) return
        val root = window?.get()
        if (root == null || !root.isAttachedToWindow ||
            (motionFactory == null && interactionUntil <= SystemClock.uptimeMillis()) ||
            !LiveBlurEngine.isResumed || LiveBlurEngine.isAppLaunchInProgress ||
            LiveBlurEngine.drawerOccludesWorkspace || LiveBlurEngine.isWorkspaceBlurSuspended ||
            PerformancePolicy.wallpaperTargetFps() < 120 ||
            (motionFactory as? WallpaperMirrorCapture)?.idle == true) {
            launcherRate?.let { frequencyBoostSent = it.update(stop = true) }
            releaseRate()
            return
        }
        launcherRate?.let { frequencyBoostSent = it.update() }
        if (rateOwner?.get() === root) return
        releaseRate()
        val rate = root.requestedFrameRate
        if (rate >= 120f) return
        previousRate = rate
        rateOwner = WeakReference(root)
        root.requestedFrameRate = 120f
    }
    fun onScreenOff() {
        GlassLogger.i("WallpaperCapture","Screen off -> pause capture")
        LiveBlurEngine.clearUnlockMotion()
        stopMotionWatch()
    }
    fun onUserPresent() {
        GlassLogger.i("WallpaperCapture","User present -> resume live wallpaper sampling")
        surfaceRetries = 0
        val root=window?.get()
        if(root?.hasWindowFocus()==true || LiveBlurEngine.isResumed) {
            LiveBlurEngine.onHomeReturnStarted()
            startMotionWatch()
        }
    }
    private val settleCheck = object : Runnable {
        override fun run() {
            if (motionFactory == null) return
            val now = SystemClock.uptimeMillis()
            if (now - watchStartedMs > 2500L && lastFrameMs < watchStartedMs) {
                val mirror = motionFactory as? WallpaperMirrorCapture
                if (mirror != null) fallbackFromMirror(mirror) else stopMotionWatch()
                return
            }
            if (lastFrameMs >= watchStartedMs && now - lastFrameMs > 500L) {
                launcherRate?.let { frequencyBoostSent = it.update(stop = true) }
                releaseRate()
            } else updateRate()
            main.postDelayed(this, if (lastFrameMs < watchStartedMs) 100L else 500L)
        }
    }

    fun onWallpaperChanged() {
        isLiveWallpaper = null
        mirrorUnavailable = false
        if (motionFactory is WallpaperMirrorCapture) stopMotionWatch()
    }

    fun setWindow(view: View) {
        if (window?.get() !== view && (motionFactory != null || rateOwner != null)) stopMotionWatch()
        if(window?.get()!==view || focusListener==null) {
            window?.get()?.viewTreeObserver?.takeIf {it.isAlive}?.let {old -> focusListener?.let {old.removeOnWindowFocusChangeListener(it)} }
            val weak=WeakReference(view)
            focusListener=android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if(focused && weak.get()!=null){
                    LiveBlurEngine.onActivityResumed()
                    com.cosmod.launcherglass.xposed.PhotoWidgetMaterial.onLauncherFocused()
                }
            }.also {view.viewTreeObserver.addOnWindowFocusChangeListener(it)}
        }
        window = WeakReference(view)
        surfaceRetries = 0
        startMotionWatch()
    }
    fun onModuleDisabled(){
        stopMotionWatch()
        window?.get()?.viewTreeObserver?.takeIf {it.isAlive}?.let {observer -> focusListener?.let {observer.removeOnWindowFocusChangeListener(it)}}
        focusListener=null
    }
    fun onModuleEnabled(){if(focusListener==null)window?.get()?.let {setWindow(it)}}

    private fun isReadySurface(surface: Any, context: Context): Boolean {
        if (XposedHelpers.callMethod(surface, "isValid") != true) return false
        // The OEM factory parses this name without checking substring bounds.
        // A transition can expose a valid placeholder surface with no delimiter.
        val delimiter = try {
            val manager = XposedHelpers.findClass("com.oplus.posteffect.manager.BlurDrawableManager", context.classLoader)
            if (XposedHelpers.getStaticIntField(manager, "o") >= 40) '#' else ')'
        } catch (_:Throwable) { null }
        val name=surface.toString()
        return if(delimiter!=null) name.indexOf(delimiter)>=13 else
            name.indexOf('#')>=13 || name.indexOf(')')>=13
    }

    fun stopMotionWatch() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { stopMotionWatch() }
            return
        }
        interactionUntil = 0L
        main.removeCallbacks(finishInteraction)
        releaseRate()
        wallpaperExchange?.latest = null
        wallpaperExchange = null
        motionFrames?.close()
        motionFrames = null
        main.removeCallbacks(settleCheck)
        val owner = launcherRate
        launcherRate = null
        owner?.update(stop = true)
        motionFactory?.let {
            if (owner == null && boostedFactory === it) {
                applyBlurFrequency(it, BLUR_FREQUENCY_60FPS)
            }
            if (it is WallpaperMirrorCapture) {
                it.close()
            } else {
                runCatching { captureApi?.stop?.invoke(it, true) }
            }
            GlassLogger.i("WallpaperCapture", "Live wallpaper stopped -> frame capture paused")
        }
        boostedFactory = null
        frequencyBoostSent = false
        motionFactory = null
        LiveBlurEngine.onWallpaperMotion(false)
    }

    fun startMotionWatch() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { startMotionWatch() }
            return
        }
        val context = WallpaperHelper.appContext ?: return
        if (!PrefsHelper.enabled || !PrefsHelper.wallpaperEffectsEnabled ||
            (!LiveBlurEngine.isResumed && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active) ||
            (LiveBlurEngine.isAppLaunchInProgress && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active) ||
            LiveBlurEngine.isWorkspaceBlurSuspended ||
            PrefsHelper.blurMode != SettingsProvider.BLUR_MODE_LIVE) {
            return
        }
        // Static glass already has a wallpaper sample. Capturing its window
        // transform here would move the texture separately from the icon's RenderNode.
        val live = isLiveWallpaper ?: runCatching {
            WallpaperManager.getInstance(context).wallpaperInfo != null
        }.getOrDefault(false).also { isLiveWallpaper = it }
        if (!live) {
            if (motionFactory != null) stopMotionWatch()
            return
        }
        val now = SystemClock.uptimeMillis()
        val api=api(context) ?: return
        if (motionFactory != null) {
            motionState.wake(now)
            (motionFactory as? WallpaperMirrorCapture)?.let { setMirrorIdle(it, false) }
            return
        }
        val root = window?.get() ?: return
        if (!root.isAttachedToWindow) return
        try {
            val impl = XposedHelpers.callMethod(root, "getViewRootImpl") ?: return
            val surface = XposedHelpers.callMethod(impl, "getSurfaceControl") ?: return
            if (!isReadySurface(surface, context)) {
                if (surfaceRetries++ < 5) main.postDelayed({ startMotionWatch() }, 100L)
                return
            }
            surfaceRetries = 0
            val type = api.type
            val callback = api.callback
            val frames = LiveFrameQueue<Bitmap>({ it.recycle() }, ::submitLiveFrame)
            motionFrames = frames
            watchStartedMs = now
            lastFrameMs = 0L
            motionState = WallpaperMotionState().apply { wake(now) }
            WallpaperHelper.resetLiveFrameSignature()
            val pacing = WallpaperCadence()
            val want120Fps = PerformancePolicy.wallpaperTargetFps() >= 120
            var nextBoostRetry = 0L
            val isCurrent = { frames.isOpen }
            val onSignature: (Long?) -> Unit = { handleLiveSignature(frames, it) }
            if (!mirrorUnavailable && startMirror(root, isCurrent, onSignature)) return
            var liveFramesWindow = 0
            var liveWindowStartMs = now
            lateinit var instanceRef: Any
            val listener = Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "CosmodWallpaperMotion"
                    api.frameMethod -> {
                        val frame = args?.firstOrNull { it is Bitmap } as? Bitmap
                        val time = SystemClock.uptimeMillis()
                        if (frames.isOpen && frame != null && !frame.isRecycled &&
                            pacing.ready(System.nanoTime(), PerformancePolicy.wallpaperCaptureFps(), PerformancePolicy.wallpaperPacingHz)) {
                            if(lastFrameMs==0L)GlassLogger.i("WallpaperCapture","First motion frame received in ${time-watchStartedMs}ms")
                            lastFrameMs = time
                            liveFramesWindow++
                            if (want120Fps && !frequencyBoostSent && boostedFactory === instanceRef &&
                                launcherRate == null && time >= nextBoostRetry) {
                                nextBoostRetry = time + 2000L
                                frequencyBoostSent = applyBlurFrequency(instanceRef, BLUR_FREQUENCY_120FPS)
                            }
                            val handledDirect = WallpaperHelper.publishRawLiveFrame(
                                frame,
                                LiveBlurEngine.hasUserOrTransitionMotion,
                                isCurrent,
                                onSignature,
                            )
                            if (liveFramesWindow >= 240) {
                                val elapsed = (time - liveWindowStartMs).coerceAtLeast(1L)
                                val measuredFps = (liveFramesWindow * 1000f / elapsed).toInt()
                                GlassLogger.i("WallpaperCapture", "Live capture: ${frame.width}x${frame.height} @ $measuredFps FPS (direct=$handledDirect, boost=$frequencyBoostSent)")
                                liveFramesWindow = 0
                                liveWindowStartMs = time
                            }
                            if (!handledDirect) {
                                // Own a separate reference before ColorOS recycles the callback bitmap.
                                // Hardware buffers can be shared without a synchronous GPU copy.
                                val shared = if (frame.config == Bitmap.Config.HARDWARE) runCatching {
                                    frame.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, frame.colorSpace) }
                                }.getOrNull() else null
                                val copy = shared ?: runCatching { frame.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
                                if (copy != null) frames.offer(copy)
                            }
                        }
                        null
                    }
                    else -> null
                }
            }
            // The ColorOS factory registers in its constructor. Set the rate first
            // so the initial registration carries it even before the service binds.
            launcherRate = if (PerformancePolicy.wallpaperTargetFps() >= 120 && android.os.Build.VERSION.SDK_INT >= 35)
                launcherRateFor(type, context) else null
            frequencyBoostSent = launcherRate?.update() == true
            val instance = XposedHelpers.newInstance(type, context, surface)
            instanceRef = instance
            motionFactory = instance
            boostedFactory = if (want120Fps) instance else null
            updateRate()
            api.start.invoke(instance,listener)
            if (want120Fps && launcherRate == null && !frequencyBoostSent) {
                frequencyBoostSent = applyBlurFrequency(instance, BLUR_FREQUENCY_120FPS)
            }
            LiveBlurEngine.onWallpaperMotion(true)
            GlassLogger.i("WallpaperCapture", "Live wallpaper frame capture active")
            main.postDelayed(settleCheck, 100L)
        } catch (t: Throwable) {
            stopMotionWatch()
            GlassLogger.e("WallpaperCapture", "Failed to watch live wallpaper", t)
        }
    }

    private fun startMirror(root: View, isCurrent: () -> Boolean, onSignature: (Long?) -> Unit): Boolean {
        if (!PerformancePolicy.wallpaperHighResolution || !WallpaperHelper.canUseDirectRawLiveBackdrop()) return false
        val display = root.display ?: return false
        val metrics = root.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val rotation = display.rotation
        val rootRef = WeakReference(root)
        val context = root.context.applicationContext ?: root.context
        val exchange = if (context.packageName == WallpaperFrameExchange.LAUNCHER) {
            WallpaperFrameExchange.Source(context, idle = { (motionFactory as? WallpaperMirrorCapture)?.idle == true }) {
                isCurrent() && PrefsHelper.enabled && LiveBlurEngine.isResumed &&
                    !LiveBlurEngine.isAppLaunchInProgress && !LiveBlurEngine.isWorkspaceBlurSuspended &&
                    rootRef.get()?.windowVisibility == View.VISIBLE
            }
        } else null
        var sampleCount = 0
        var windowStart = 0L
        val mirror = WallpaperMirrorCapture.open(
            display.displayId, screenWidth, screenHeight,
            onFrame = { frame ->
                val width = frame.width
                val height = frame.height
                val capturedAt = SystemClock.uptimeMillis()
                val accepted = WallpaperHelper.publishRawLiveFrame(
                    frame, LiveBlurEngine.hasUserOrTransitionMotion, isCurrent, onSignature, takeOwnership = true,
                )
                if (accepted && isCurrent() && !frame.isRecycled) {
                    exchange?.offer(WallpaperFrameExchange.SourceFrame(
                        frame, screenWidth, screenHeight, rotation, capturedAt,
                    ))
                    val now = SystemClock.uptimeMillis()
                    if (lastFrameMs == 0L) {
                        GlassLogger.i("WallpaperCapture", "First mirror frame received in ${now - watchStartedMs}ms")
                    }
                    lastFrameMs = now
                    if ((motionFactory as? WallpaperMirrorCapture)?.idle == true) {
                        sampleCount = 0
                    } else {
                        if (sampleCount == 0) windowStart = now
                        sampleCount++
                    }
                    if (sampleCount == 120) {
                        val fps = (119_000L / (now - windowStart).coerceAtLeast(1L)).toInt()
                        GlassLogger.i("WallpaperCapture", "Live mirror: ${width}x${height} @ $fps FPS")
                        sampleCount = 0
                    }
                }
                accepted
            },
            onUnavailable = ::fallbackFromMirror,
        ) ?: return false
        motionFactory = mirror
        wallpaperExchange = exchange
        updateRate()
        mirror.start()
        LiveBlurEngine.onWallpaperMotion(true)
        main.postDelayed(settleCheck, 100L)
        return true
    }

    private fun setMirrorIdle(mirror: WallpaperMirrorCapture, idle: Boolean) {
        if (mirror.idle == idle) return
        mirror.setIdleSampling(idle)
        LiveBlurEngine.onWallpaperMotion(!idle)
        updateRate()
    }

    private fun fallbackFromMirror(mirror: WallpaperMirrorCapture) {
        if (motionFactory !== mirror) return
        GlassLogger.i("WallpaperCapture", "Wallpaper mirror unavailable, resuming factory capture")
        mirrorUnavailable = true
        stopMotionWatch()
        startMotionWatch()
    }

    private fun handleLiveSignature(frames: LiveFrameQueue<Bitmap>, signature: Long?) {
        if (signature != null) main.post {
            if (!frames.isOpen || motionFactory == null) return@post
            val now = SystemClock.uptimeMillis()
            val mirror = motionFactory as? WallpaperMirrorCapture
            val moving = if (mirror != null) LiveBlurEngine.hasUserOrTransitionMotion else LiveBlurEngine.hasRecentMotion
            if (moving) motionState.wake(now)
            motionState.observe(signature, now)
            val settled = (PrefsHelper.idlePause || PerformancePolicy.economy) && !moving && motionState.isSettled(now)
            if (mirror != null) setMirrorIdle(mirror, settled)
            else if (settled) stopMotionWatch()
        }
    }

    private fun submitLiveFrame(copy: Bitmap, frames: LiveFrameQueue<Bitmap>) {
        WallpaperHelper.processLiveFrame(copy, LiveBlurEngine.hasUserOrTransitionMotion, { frames.isOpen }) { signature ->
            frames.finished()
            handleLiveSignature(frames, signature)
        }
    }

    fun capture(context: Context): Bitmap? {
        if (Looper.myLooper() == Looper.getMainLooper() || !LiveBlurEngine.isResumed ||
            LiveBlurEngine.isAppLaunchInProgress) return null
        val root = window?.get() ?: return null
        val api=api(context) ?: return null
        val finished = AtomicBoolean(false)
        val resultLock = Any()
        var bitmap:Bitmap? = null
        val factory = AtomicReference<Any?>()
        val ready = CountDownLatch(1)
        main.post {
            if (finished.get() || !root.isAttachedToWindow) {
                ready.countDown()
                return@post
            }
            try {
                val impl = XposedHelpers.callMethod(root, "getViewRootImpl") ?: error("No launcher root")
                val surface = XposedHelpers.callMethod(impl, "getSurfaceControl") ?: error("No launcher surface")
                if (!isReadySurface(surface, context)) {
                    ready.countDown()
                    return@post
                }
                val type = api.type
                val callback = api.callback
                val listener = Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { proxy, method, args ->
                    when (method.name) {
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.firstOrNull()
                        "toString" -> "CosmodWallpaperCapture"
                        api.frameMethod -> {
                            if (!finished.get() && synchronized(resultLock){bitmap==null}) {
                                val source = args?.firstOrNull { it is Bitmap } as? Bitmap
                                if (source != null && !source.isRecycled) {
                                    val copy = source.copy(Bitmap.Config.HARDWARE, false)
                                    if(copy!=null)synchronized(resultLock){
                                        if(finished.get() || bitmap!=null)copy.recycle()
                                        else bitmap=copy
                                    }
                                    ready.countDown()
                                }
                            }
                            null
                        }
                        else -> null
                    }
                }
                val instance = XposedHelpers.newInstance(type, context, surface)
                factory.set(instance)
                api.start.invoke(instance,listener)
            } catch (t: Throwable) {
                GlassLogger.e("WallpaperCapture", "Native wallpaper capture failed", t)
                ready.countDown()
            }
        }
        try {
            ready.await(1200L, TimeUnit.MILLISECONDS)
        } finally {
            synchronized(resultLock){finished.set(true)}
            main.post {
                factory.get()?.let {
                    try { api.stop.invoke(it,true) } catch (_: Throwable) {}
                }
            }
        }
        return synchronized(resultLock){bitmap}
    }
}
