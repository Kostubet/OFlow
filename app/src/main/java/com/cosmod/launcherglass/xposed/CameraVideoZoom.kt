package com.cosmod.launcherglass.xposed

import android.animation.TypeEvaluator
import android.animation.ValueAnimator
import android.app.Application
import android.content.Context
import android.hardware.camera2.CaptureResult
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.animation.PathInterpolator
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.camera.CameraZoomSettings as Settings
import com.cosmod.launcherglass.camera.LensSwitchCropBridge
import com.cosmod.launcherglass.camera.PHOTO_ZOOM_BEZIER_X1
import com.cosmod.launcherglass.camera.PHOTO_ZOOM_BEZIER_X2
import com.cosmod.launcherglass.camera.PHOTO_ZOOM_BEZIER_Y1
import com.cosmod.launcherglass.camera.PHOTO_ZOOM_BEZIER_Y2
import com.cosmod.launcherglass.camera.PhotoZoomAnimation
import com.cosmod.launcherglass.camera.ZoomFrameWatchdog
import com.cosmod.launcherglass.camera.ZoomSmoothing
import com.cosmod.launcherglass.camera.ZoomTuning
import com.cosmod.launcherglass.camera.photoZoomDurationSeconds
import com.cosmod.launcherglass.ui.SettingsProvider
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

internal object CameraVideoZoom {
    private const val VENDOR_PATH = "Oplus ZoomPresenter · vendor and capture request"
    private const val PHOTO_PATH = "Stock Photo zoom · Bezier(0.18,0,0.06,1)"
    private enum class Input(val key: String, val gesture: Boolean) {
        PINCH(Settings.PINCH, true),
        SLIDER(Settings.SLIDER, true),
        STEP_TAP(Settings.STEPS, false),
        STEP_ANIM(Settings.STEPS, false),
    }

    fun install(loader: ClassLoader) {
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        XposedBridge.hookMethod(attach, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val app = param.thisObject as Application
                if (app.packageName != Settings.PACKAGE) return
                val runtime = Runtime(app)
                runtime.observeSettings()
                if (!compatible(app, loader)) {
                    runtime.status(Settings.STATE_UNSUPPORTED, "Unverified camera version or firmware")
                    return
                }
                runCatching { runtime.bind(loader) }.onFailure { error ->
                    if (error is UnsupportedOperationException) {
                        runtime.status(Settings.STATE_UNSUPPORTED, error.message ?: "Unverified camera controller")
                    } else {
                        runtime.status(Settings.STATE_ERROR, "Zoom presenter contract unavailable")
                    }
                }
            }
        })
    }

    private fun compatible(app: Application, loader: ClassLoader): Boolean =
        app.packageName == Settings.PACKAGE &&
            runCatching { Class.forName("com.oplus.camera.feature.zoom.ui.j", false, loader) }.isSuccess

    private class Runtime(private val app: Application) {
        private data class Config(
            val enabled: Boolean = false,
            val photoAnim: Boolean = false,
            val lensCrop: Boolean = false,
            val diagnostics: Boolean = false,
            val inputs: Set<Input> = emptySet(),
            val tuning: ZoomTuning = ZoomTuning(),
        )
        private data class Move(
            val presenter: WeakReference<Any>,
            val engine: ZoomSmoothing? = null,
            val photoEngine: PhotoZoomAnimation? = null,
            val region: Int,
            var crossesBoundary: Boolean = false,
            var startRatio: Float = 1f,
            var lastCommand: Float,
            var stockTarget: Float,
            var stockFinal: Float,
            val lower: Float,
            val upper: Float,
            val watchdog: ZoomFrameWatchdog,
        )

        private val main = Handler(Looper.getMainLooper())
        private val input = ThreadLocal<Input?>()
        private val inScaleProcess = ThreadLocal<Int>()
        private val forcedScaleForDraw = ThreadLocal<Boolean>()
        private val cropBridge = LensSwitchCropBridge()
        private val glCropHookLock = Any()
        @Volatile private var glCropHooked = false
        @Volatile private var canvasScaleHooked = false
        @Volatile private var hasHardwareRatio = false
        private val frameQueued = AtomicBoolean(false)
        @Volatile private var config = Config()
        @Volatile private var move: Move? = null
        @Volatile private var stalledPresenter: WeakReference<Any>? = null
        @Volatile private var activePresenter: WeakReference<Any>? = null
        private var reportedRatio = Float.NaN
        private var state = Settings.STATE_READY
        private var mechanism = VENDOR_PATH
        @Volatile private var lastStatus = Long.MIN_VALUE / 2
        private var stockTarget = Float.NaN
        private var stalledAt = 0L
        @Volatile private var failed = false
        private lateinit var submit: Method
        private lateinit var dispatch: Method
        private lateinit var checks: List<Method>
        private lateinit var boundaries: List<Method>
        private lateinit var currentModeName: Method
        private lateinit var sat: Method
        private var getEffectProcessor: Method? = null
        private lateinit var zoomState: java.lang.reflect.Field
        private lateinit var currentRatio: java.lang.reflect.Field
        private lateinit var zoomUi: java.lang.reflect.Field
        private lateinit var recordMin: java.lang.reflect.Field
        private lateinit var recordMax: java.lang.reflect.Field

        private val timeout = object : Runnable {
            override fun run() {
                val active = move ?: return
                val now = SystemClock.uptimeMillis()
                val remaining = active.watchdog.remaining(now)
                if (remaining > 0) main.postDelayed(this, remaining)
                else {
                    active.presenter.get()?.let { waitForPreview(it, now) }
                    finishWithStockTarget("Camera frames paused · stock zoom")
                }
            }
        }

        fun observeSettings() {
            val observer = HostSettingsReload(main, read = {
                val prefs = app.contentResolver.call(SettingsProvider.CONTENT_URI, Settings.READ, null, null)
                prefs?.let {
                    Config(
                        enabled = it.getBoolean(Settings.ENABLED),
                        photoAnim = it.getBoolean(Settings.PHOTO_ANIM),
                        lensCrop = it.getBoolean(Settings.LENS_CROP),
                        diagnostics = it.getBoolean(Settings.DIAGNOSTICS),
                        inputs = Input.entries.filter { input -> it.getBoolean(input.key) }.toSet(),
                        tuning = Settings.tuning { key -> it.getInt(key, Settings.integers.getValue(key)) },
                    )
                }
            }, apply = { next ->
                val previous = config
                config = next
                if (previous.lensCrop && !next.lensCrop) {
                    cropBridge.reset()
                }
                if ((previous.enabled && (!next.enabled || previous.inputs != next.inputs)) ||
                    (previous.photoAnim && !next.photoAnim)) {
                    finishWithStockTarget()
                }
                if (previous.diagnostics != next.diagnostics) {
                    stockTarget = Float.NaN
                    reportedRatio = Float.NaN
                    status(state, mechanism, force = true)
                }
            })
            runCatching {
                app.contentResolver.registerContentObserver(SettingsProvider.CONTENT_URI, false, observer)
            }
            observer.reloadImmediately()
        }

        fun bind(loader: ClassLoader) {
            fun type(name: String) = Class.forName(name, false, loader)
            val ui = type("com.oplus.camera.feature.zoom.ui.j")
            val presenterFieldOnUi = runCatching { ui.getDeclaredField("D0") }.getOrNull()
                ?: ui.declaredFields.firstOrNull {
                    it.type.superclass?.name == "com.oplus.camera.feature.arch.mvp.v" &&
                        it.type.declaredMethods.any { m -> m.name == "processPreviewData" }
                }
                ?: throw UnsupportedOperationException("ZoomPresenter not found")
            presenterFieldOnUi.isAccessible = true
            val presenter = presenterFieldOnUi.type
            val float = Float::class.javaPrimitiveType!!
            val bool = Boolean::class.javaPrimitiveType!!
            val resultGetClass: String
            val sliderListenerClass: String
            when (presenter.name) {
                "fm.g0" -> {
                    submit = presenter.getDeclaredMethod("l3", float, float, bool)
                    dispatch = presenter.getDeclaredMethod("X3", float, bool)
                    boundaries = listOf("x2", "Y3", "Z3", "b4", "a4").map { presenter.getDeclaredMethod(it, float) }
                    resultGetClass = "pb.w"
                    sliderListenerClass = "gm.x1"
                }
                "zl.c0" -> {
                    submit = presenter.getDeclaredMethod("k3", float, float, bool)
                    dispatch = presenter.getDeclaredMethod("V3", float, bool)
                    boundaries = listOf("w2", "X3", "Y3", "a4", "Z3").map { presenter.getDeclaredMethod(it, float) }
                    resultGetClass = "jb.t"
                    sliderListenerClass = "am.u1"
                }
                else -> throw UnsupportedOperationException("Unsupported ZoomPresenter: ${presenter.name}")
            }
            checks = listOf("isVideoRecording", "isPreviewStarted", "isAlive",
                "isPaused", "isFrontCamera", "isVideoRecordStarting", "isVideoRecordStopping",
                "isVideoRecordSwitching", "isSwitchingCamera")
                .map { presenter.getMethod(it) }
            currentModeName = presenter.getMethod("getCurrentModeName")
            sat = presenter.getMethod("getSupportFunction", String::class.java)
            getEffectProcessor = runCatching { presenter.getMethod("getIEffectProcessor") }.getOrNull()
            zoomUi = presenter.declaredFields.first { it.type == ui }
            zoomState = presenter.declaredFields.first {
                it.type.superclass?.name == "com.oplus.camera.feature.arch.mvp.b"
            }
            currentRatio = zoomState.type.getDeclaredField("i")
            recordMin = ui.getDeclaredField("z")
            recordMax = ui.getDeclaredField("A")
            val frameCallback = presenter.declaredMethods.first {
                it.name == "processPreviewData" && it.parameterTypes.size == 1
            }
            val frame = frameCallback.parameterTypes[0]
            val stage = frame.getDeclaredField("a")
            val getResult = frame.getDeclaredMethod("a")
            val resultGet = runCatching {
                type(resultGetClass).getDeclaredMethod("a", CaptureResult.Key::class.java, getResult.returnType)
            }.getOrNull()
            hasHardwareRatio = resultGet != null
            val members = listOfNotNull(zoomState, currentRatio, zoomUi, recordMin, recordMax, stage,
                getResult, resultGet, submit, dispatch, currentModeName, sat,
                getEffectProcessor) + checks + boundaries
            members.forEach { it.isAccessible = true }
            val uiCallbackClass = type("com.oplus.camera.feature.zoom.ui.i")
            val uiOnCallback = runCatching {
                uiCallbackClass.declaredFields.first { it.type == ui }.apply { isAccessible = true }
            }.getOrNull()
            val sources = mapOf(
                Input.PINCH to listOf(type("com.oplus.camera.feature.zoom.ui.j\$a")
                    .getDeclaredMethod("a", type("com.oplus.camera.feature.zoom.ui.d"))),
                Input.SLIDER to listOfNotNull(
                    runCatching { type(sliderListenerClass).getDeclaredMethod("l", float, float, bool, bool) }.getOrNull(),
                    ui.getDeclaredMethod("Z", float, float, bool, bool, bool, bool),
                ),
                Input.STEP_TAP to listOf(ui.getDeclaredMethod("Y", float, bool)),
                Input.STEP_ANIM to listOf(uiCallbackClass.getDeclaredMethod("a", float, bool, bool)),
            )
            val zoomAnimUtil = runCatching { type("com.oplus.camera.feature.zoom.ui.f") }.getOrNull()
            val zoomAnimMethod = zoomAnimUtil?.let { cls ->
                runCatching { cls.getDeclaredMethod("a", float, float, bool, bool) }.getOrNull()
            }
            val zoomAnimCallbackField = zoomAnimUtil?.let { cls ->
                runCatching {
                    cls.declaredFields.first { it.type.name == "com.oplus.camera.feature.zoom.ui.f\$b" }
                        .apply { isAccessible = true }
                }.getOrNull()
            }
            val zoomAnimValueField = zoomAnimUtil?.let { cls ->
                runCatching {
                    cls.declaredFields.first { ValueAnimator::class.java.isAssignableFrom(it.type) }
                        .apply { isAccessible = true }
                }.getOrNull()
            }
            val camCmdMethod = runCatching {
                val eventEnum = type("com.oplus.camera.CamCmdUtil\$UI_EVENT")
                type("com.oplus.camera.CamCmdUtil").getDeclaredMethod("k", eventEnum, IntArray::class.java)
            }.getOrNull()
            val pausing = presenter.getDeclaredMethod("onPause", bool)
            val sessionState = type("com.oplus.camera.protocal.event.message.deviceProtocol.deviceControlCallback.EventMessageSessionState")
            val session = presenter.getDeclaredMethod("onSessionCallback", sessionState)
            val sessionStage = sessionState.getDeclaredField("b").apply { isAccessible = true }
            val hooks = mutableListOf<XC_MethodHook.Unhook>()
            fun hook(member: Member, callback: XC_MethodHook) { hooks += XposedBridge.hookMethod(member, callback) }
            try {
                for ((kind, methods) in sources) for (method in methods) hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() != Looper.getMainLooper()) return
                        param.setObjectExtra("cpiZoomSource", input.get())
                        if (input.get() == null) input.set(kind)
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() == Looper.getMainLooper()) input.set(param.getObjectExtra("cpiZoomSource") as? Input)
                    }
                })
                hook(submit, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() != Looper.getMainLooper() || failed) return
                        runCatching { beforeSubmit(param) }.onFailure { disable() }
                    }
                })
                hook(frameCallback, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val now = SystemClock.uptimeMillis()
                        val movement = move
                        val host = param.thisObject
                        if (activePresenter?.get() !== host) activePresenter = WeakReference(host)
                        val data = param.args[0] ?: return
                        val waiting = stalledPresenter?.get() === host
                        val getter: Method? = resultGet
                        val needLiveCrop = !failed && config.lensCrop && cropBridge.isActive(now)
                        val needFrameTick = !failed && (movement != null || waiting || (config.diagnostics && now - lastStatus >= 500))
                        if (!needLiveCrop && !needFrameTick) return
                        if (runCatching { stage.getInt(data) }.getOrNull() != 1) return
                        if (needLiveCrop) {
                            val liveRatio = if (getter != null) {
                                runCatching {
                                    getter.invoke(null, CaptureResult.CONTROL_ZOOM_RATIO, getResult.invoke(data)) as? Float
                                }.getOrNull()
                            } else null
                            val ratioDouble = if (liveRatio != null && liveRatio.isFinite() && liveRatio > 0f) {
                                hasHardwareRatio = true
                                liveRatio.toDouble()
                            } else Double.NaN
                            cropBridge.onPreviewFrame(ratioDouble, now)
                        }
                        if (!needFrameTick) return
                        if (movement != null && movement.presenter.get() !== host && !waiting) return
                        if (!frameQueued.compareAndSet(false, true)) return
                        val applied = if (getter != null && config.diagnostics && now - lastStatus >= 350) {
                            runCatching {
                                getter.invoke(null, CaptureResult.CONTROL_ZOOM_RATIO, getResult.invoke(data)) as? Float
                            }.getOrNull() ?: Float.NaN
                        } else Float.NaN
                        main.post {
                            frameQueued.set(false)
                            if (stalledPresenter?.get() === host && now >= stalledAt) stalledPresenter = null
                            if (movement !== move || failed) return@post
                            if (config.diagnostics && applied.isFinite()) reportedRatio = applied
                            runCatching { onFrame(host, now) }.onFailure { disable() }
                        }
                    }
                })
                if (zoomAnimMethod != null && zoomAnimCallbackField != null &&
                    zoomAnimValueField != null && uiOnCallback != null) {
                    hook(zoomAnimMethod, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (Looper.myLooper() != Looper.getMainLooper() || failed) return
                            val settings = config
                            if (!settings.photoAnim && !settings.lensCrop) return
                            val cb = runCatching { zoomAnimCallbackField.get(param.thisObject) }.getOrNull() ?: return
                            val uiObj = runCatching { uiOnCallback.get(cb) }.getOrNull() ?: return
                            val host = runCatching { presenterFieldOnUi.get(uiObj) }.getOrNull() ?: return
                            if (activePresenter?.get() !== host) activePresenter = WeakReference(host)
                            if (!allowedForVideoMode(host)) return
                            val animator = zoomAnimValueField.get(param.thisObject) as? ValueAnimator ?: return
                            val target = param.args[0] as Float
                            val start = param.args[1] as Float
                            if (!target.isFinite() || !start.isFinite() || target <= 0f || start <= 0f ||
                                abs(target - start) < 0.001f) return
                            val durationMs = (photoZoomDurationSeconds(start.toDouble(), target.toDouble()) * 1000.0).toLong()
                            if (settings.lensCrop) {
                                ensureGlCropHook(host)
                                val animNow = SystemClock.uptimeMillis()
                                if (settings.photoAnim) {
                                    cropBridge.beginAnimatedMove(start.toDouble(), target.toDouble(), durationMs, animNow)
                                } else {
                                    cropBridge.onDiscreteLensSwitch(start.toDouble(), target.toDouble(), durationMs, animNow)
                                }
                            }
                            if (settings.photoAnim) {
                                animator.interpolator = PathInterpolator(
                                    PHOTO_ZOOM_BEZIER_X1,
                                    PHOTO_ZOOM_BEZIER_Y1,
                                    PHOTO_ZOOM_BEZIER_X2,
                                    PHOTO_ZOOM_BEZIER_Y2,
                                )
                                animator.setEvaluator(TypeEvaluator<Float> { fraction, startValue, endValue ->
                                    val s = startValue.toDouble()
                                    val e = endValue.toDouble()
                                    if (!s.isFinite() || !e.isFinite() || s <= 0.0 || e <= 0.0) {
                                        startValue + (endValue - startValue) * fraction
                                    } else {
                                        exp(ln(s) + (ln(e) - ln(s)) * fraction.toDouble()).toFloat()
                                    }
                                })
                                animator.duration = durationMs
                                status(Settings.STATE_ACTIVE, PHOTO_PATH)
                            }
                        }
                    })
                }
                if (camCmdMethod != null) {
                    hook(camCmdMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (failed || !config.photoAnim) return
                            val eventName = (param.args[0] as? Enum<*>)?.name ?: return
                            if (eventName != "TAPZOOM_DOWN" && eventName != "TAPZOOM_UP") return
                            val host = activePresenter?.get() ?: return
                            if (allowedForVideoMode(host)) {
                                // Prevent HAL's Video EXP divider from overriding our Bezier zoom timing.
                                param.result = null
                            }
                        }
                    })
                }
                fun cancel(host: Any) {
                    val movement = move?.takeIf { it.presenter.get() === host } ?: return
                    val work = Runnable {
                        if (move === movement) {
                            cropBridge.reset()
                            clear()
                            status(Settings.STATE_READY)
                        }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) work.run() else main.post(work)
                }
                hook(pausing, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) = cancel(param.thisObject)
                })
                hook(session, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val stage = runCatching { sessionStage.getInt(param.args[0]) }.getOrNull()
                        if (stage == 1 || stage == 5) cancel(param.thisObject)
                    }
                })
            } catch (failure: Throwable) {
                hooks.forEach { runCatching { it.unhook() } }
                throw failure
            }
            status(Settings.STATE_READY)
        }

        private fun beforeSubmit(param: XC_MethodHook.MethodHookParam) {
            val host = param.thisObject
            if (activePresenter?.get() !== host) activePresenter = WeakReference(host)
            val settings = config
            val source = input.get()
            val target = param.args[0] as Float
            val running = move?.takeIf { it.presenter.get() === host }
            val photoIntercept = settings.photoAnim && source == Input.STEP_TAP &&
                stalledPresenter?.get() !== host && allowedForVideoMode(host)
            val iosIntercept = !photoIntercept && settings.enabled && source in settings.inputs &&
                stalledPresenter?.get() !== host && allowed(host)
            val intercept = photoIntercept || iosIntercept
            val eligible = param.args[2] == true && source != null &&
                (intercept || settings.diagnostics && allowedForVideoMode(host))
            if (settings.diagnostics && target.isFinite() && eligible) {
                stockTarget = target
                if (running == null && SystemClock.uptimeMillis() - lastStatus >= 350) status(Settings.STATE_OBSERVING)
            }
            if (!intercept || !eligible) {
                if (settings.lensCrop && param.args[2] == true && target.isFinite() && allowedForVideoMode(host)) {
                    val cur = running?.lastCommand
                        ?: runCatching { currentRatio.getFloat(zoomState.get(host)) }.getOrNull()
                    if (cur != null && cur.isFinite() && abs(target - cur) >= 0.001f) {
                        ensureGlCropHook(host)
                        cropBridge.onDiscreteLensSwitch(
                            cur.toDouble(),
                            target.toDouble(),
                            (photoZoomDurationSeconds(cur.toDouble(), target.toDouble()) * 1000.0).toLong(),
                            SystemClock.uptimeMillis(),
                        )
                    }
                }
                if (running != null && param.args[2] == true) {
                    clear()
                    status(Settings.STATE_READY)
                }
                return
            }
            val current = running?.lastCommand ?: currentRatio.getFloat(zoomState.get(host))
            val final = param.args[1] as Float
            val controls = zoomUi.get(host) ?: return
            val rawMin = recordMin.getFloat(controls)
            val rawMax = recordMax.getFloat(controls)
            val hasValidBounds = rawMin.isFinite() && rawMax.isFinite() && rawMin > 0f && rawMax >= rawMin
            val min = if (hasValidBounds) rawMin else 0.5f
            val max = if (hasValidBounds) rawMax else 120f
            if (!current.isFinite() || !target.isFinite() || !final.isFinite() ||
                current !in min..max || target !in min..max || abs(target - current) < .001f) {
                if (running != null) {
                    clear()
                    status(Settings.STATE_READY)
                }
                return
            }
            val region = region(host, current)
            val crosses = region(host, target) != region
            if (!photoIntercept && (crosses || region == 0 && sat.invoke(host, "func_sat_camera") == true)) {
                clear()
                status(if (settings.diagnostics) Settings.STATE_OBSERVING else Settings.STATE_READY, "Lens boundary · stock zoom")
                return
            }
            val now = SystemClock.uptimeMillis()
            if (running != null && running.watchdog.remaining(now) == 0L) {
                waitForPreview(host, now)
                clear()
                status(Settings.STATE_READY, "Camera frames paused · stock zoom")
                return
            }
            if (photoIntercept) {
                if (settings.lensCrop) {
                    ensureGlCropHook(host)
                    cropBridge.beginAnimatedMove(
                        current.toDouble(),
                        target.toDouble(),
                        (photoZoomDurationSeconds(current.toDouble(), target.toDouble()) * 1000.0).toLong(),
                        now,
                    )
                }
                val active = running?.takeIf { it.photoEngine != null } ?: Move(
                    presenter = WeakReference(host),
                    photoEngine = PhotoZoomAnimation(current.toDouble()),
                    region = region,
                    crossesBoundary = crosses,
                    startRatio = current,
                    lastCommand = current,
                    stockTarget = target,
                    stockFinal = final,
                    lower = min,
                    upper = max,
                    watchdog = ZoomFrameWatchdog(now, ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS),
                )
                active.startRatio = current
                active.crossesBoundary = crosses
                active.watchdog.acceptFrame(now)
                active.photoEngine?.aim(target.toDouble(), now / 1000.0)
                active.stockTarget = target
                active.stockFinal = final
                move = active
                if (running == null || running.photoEngine == null) {
                    main.removeCallbacks(timeout)
                    main.postDelayed(timeout, ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS)
                }
                // Keep the stock UI and listeners; the preview callback alone submits the intermediate ratios.
                param.args[0] = current
                param.args[2] = false
                if (state != Settings.STATE_ACTIVE || mechanism != PHOTO_PATH) status(Settings.STATE_ACTIVE, PHOTO_PATH)
                return
            }
            val active = running?.takeIf { it.engine != null } ?: Move(
                presenter = WeakReference(host),
                engine = ZoomSmoothing(current.toDouble()),
                region = region,
                lastCommand = current,
                stockTarget = target,
                stockFinal = final,
                lower = min,
                upper = max,
                watchdog = ZoomFrameWatchdog(now),
            )
            active.engine?.aim(target.toDouble(), now / 1000.0, source.gesture)
            active.stockTarget = target
            active.stockFinal = final
            move = active
            if (running == null || running.engine == null) {
                main.removeCallbacks(timeout)
                main.postDelayed(timeout, ZoomFrameWatchdog.TIMEOUT_MS)
            }
            // Keep the stock UI and listeners; the preview callback alone submits the intermediate ratios.
            param.args[0] = current
            param.args[2] = false
            if (state != Settings.STATE_ACTIVE || mechanism != VENDOR_PATH) status(Settings.STATE_ACTIVE, VENDOR_PATH)
        }

        private fun onFrame(host: Any, time: Long) {
            val active = move
            if (active?.presenter?.get() !== host) {
                if (config.diagnostics && time - lastStatus >= 500 && allowedForVideoMode(host)) status(Settings.STATE_OBSERVING)
                return
            }
            val movement = requireNotNull(active)
            val photoEngine = movement.photoEngine
            if (photoEngine != null) {
                if (!allowedForVideoMode(host)) {
                    clear()
                    status(Settings.STATE_READY, PHOTO_PATH)
                    return
                }
                if (!config.photoAnim) {
                    finishWithStockTarget(PHOTO_PATH)
                    return
                }
                if (!movement.watchdog.acceptFrame(time)) return
                val next = photoEngine.step(time / 1000.0).toFloat().coerceIn(movement.lower, movement.upper)
                if (photoEngine.active) {
                    if (abs(next - movement.lastCommand) >= maxOf(.001f, next * .0005f)) {
                        dispatch.invoke(host, next, true)
                        movement.lastCommand = next
                        if (config.lensCrop && !hasHardwareRatio) {
                            cropBridge.onPreviewFrame(next.toDouble(), time)
                        }
                    }
                    if (config.diagnostics && time - lastStatus >= 350) status(Settings.STATE_ACTIVE, PHOTO_PATH)
                } else {
                    if (movement.crossesBoundary) {
                        finishWithStockTarget(PHOTO_PATH)
                    } else {
                        val settledTarget = movement.stockTarget.coerceIn(movement.lower, movement.upper)
                        dispatch.invoke(host, settledTarget, true)
                        movement.lastCommand = settledTarget
                        if (config.lensCrop && !hasHardwareRatio) {
                            cropBridge.onPreviewFrame(settledTarget.toDouble(), time)
                        }
                        clear()
                        status(Settings.STATE_READY, PHOTO_PATH)
                    }
                }
                return
            }
            if (!allowed(host)) {
                clear()
                status(Settings.STATE_READY)
                return
            }
            if (!config.enabled) { finishWithStockTarget(); return }
            val iosEngine = movement.engine ?: return
            if (!movement.watchdog.acceptFrame(time)) return
            val next = iosEngine.step(time / 1000.0, config.tuning).toFloat().coerceIn(movement.lower, movement.upper)
            if (region(host, next) != movement.region) {
                finishWithStockTarget()
                return
            }
            if (abs(next - movement.lastCommand) >= maxOf(.001f, next * .0005f) || !iosEngine.active) {
                dispatch.invoke(host, next, true)
                movement.lastCommand = next
            }
            if (!iosEngine.active) { clear(); status(Settings.STATE_READY) }
            else if (config.diagnostics && time - lastStatus >= 350) status(Settings.STATE_ACTIVE)
        }

        private fun allowed(host: Any): Boolean = checks.withIndex().all { (index, method) ->
            method.invoke(host) == (index < 3)
        }

        private fun allowedForVideoMode(host: Any): Boolean {
            if (checks[1].invoke(host) != true || checks[2].invoke(host) != true) return false
            for (index in 3 until checks.size) {
                if (checks[index].invoke(host) != false) return false
            }
            if (checks[0].invoke(host) == true) return true
            val mode = currentModeName.invoke(host) as? String ?: return false
            return mode == "commonVideo" || mode == "masterVideo" || mode == "movie" ||
                mode == "fastVideo" || mode == "slowVideo" || mode.contains("Video", ignoreCase = true)
        }

        private fun region(host: Any, value: Float): Int = boundaries.withIndex().fold(0) { mask, (index, method) ->
            if (method.invoke(host, value) == true) mask or (1 shl index) else mask
        }
        private fun waitForPreview(host: Any, now: Long) {
            stalledAt = now
            stalledPresenter = WeakReference(host)
        }
        private fun ensureGlCropHook(host: Any) {
            if (glCropHooked) return
            synchronized(glCropHookLock) {
                if (glCropHooked) return
                runCatching {
                    val processor = getEffectProcessor?.invoke(host) ?: return
                    val scaleMethod = processor.javaClass.declaredMethods.firstOrNull {
                        it.name == "scaleEffectProcess" && it.parameterTypes.size == 7 && !Modifier.isAbstract(it.modifiers)
                    } ?: processor.javaClass.methods.firstOrNull {
                        it.name == "scaleEffectProcess" && it.parameterTypes.size == 7 && !Modifier.isAbstract(it.modifiers)
                    } ?: run {
                        glCropHooked = true
                        return
                    }
                    scaleMethod.isAccessible = true
                    XposedBridge.hookMethod(scaleMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!failed && config.lensCrop) {
                                ensureCanvasScaleHook(param.args.getOrNull(0))
                                inScaleProcess.set(0)
                            }
                        }
                        override fun afterHookedMethod(param: MethodHookParam) {
                            inScaleProcess.remove()
                            forcedScaleForDraw.remove()
                        }
                    })
                    val isScaleMethod = processor.javaClass.declaredMethods.firstOrNull {
                        it.name == "isScaleEnable" && it.parameterTypes.isEmpty() && !Modifier.isAbstract(it.modifiers)
                    } ?: processor.javaClass.methods.firstOrNull {
                        it.name == "isScaleEnable" && it.parameterTypes.isEmpty() && !Modifier.isAbstract(it.modifiers)
                    }
                    if (isScaleMethod != null) {
                        isScaleMethod.isAccessible = true
                        XposedBridge.hookMethod(isScaleMethod, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (inScaleProcess.get() != null) return
                                val stockEnabled = param.result == true
                                val needForce = !stockEnabled && !failed && config.lensCrop &&
                                    cropBridge.currentScale(SystemClock.uptimeMillis()) > 1.0005f
                                forcedScaleForDraw.set(needForce)
                                if (needForce) {
                                    param.result = true
                                }
                            }
                        })
                    }
                    glCropHooked = true
                }.onFailure {
                    glCropHooked = true
                }
            }
        }
        private fun ensureCanvasScaleHook(canvas: Any?) {
            if (canvas == null || canvasScaleHooked) return
            synchronized(glCropHookLock) {
                if (canvasScaleHooked) return
                runCatching {
                    val floatType = Float::class.javaPrimitiveType!!
                    val cls = canvas.javaClass
                    val canvasScaleMethod = cls.declaredMethods.firstOrNull {
                        it.name == "e" && !Modifier.isAbstract(it.modifiers) &&
                            it.parameterTypes.contentEquals(arrayOf(floatType, floatType))
                    } ?: cls.methods.firstOrNull {
                        it.name == "e" && !Modifier.isAbstract(it.modifiers) &&
                            it.parameterTypes.contentEquals(arrayOf(floatType, floatType))
                    } ?: run {
                        canvasScaleHooked = true
                        return
                    }
                    canvasScaleMethod.isAccessible = true
                    XposedBridge.hookMethod(canvasScaleMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (failed || !config.lensCrop) return
                            val step = inScaleProcess.get() ?: return
                            inScaleProcess.set(step + 1)
                            if (step != 0) return
                            val sx = param.args[0] as Float
                            val sy = param.args[1] as Float
                            if (!sx.isFinite() || !sy.isFinite() || abs(sx) < 1e-4f || abs(sy) < 1e-4f) return
                            val forced = forcedScaleForDraw.get() == true
                            val baseX = if (forced) (if (sx < 0f) -1f else 1f) else sx
                            val baseY = if (forced) (if (sy < 0f) -1f else 1f) else sy
                            val cropScale = cropBridge.currentScale(SystemClock.uptimeMillis())
                            if (cropScale > 1.0005f) {
                                param.args[0] = baseX * cropScale
                                param.args[1] = baseY * cropScale
                            } else if (forced) {
                                param.args[0] = baseX
                                param.args[1] = baseY
                            }
                        }
                    })
                    canvasScaleHooked = true
                }.onFailure {
                    canvasScaleHooked = true
                }
            }
        }
        private fun clear() { move = null; main.removeCallbacks(timeout) }
        private fun finishWithStockTarget(path: String = VENDOR_PATH) {
            val active = move ?: return
            val host = active.presenter.get()
            clear()
            runCatching {
                if (host != null && allowedForVideoMode(host)) {
                    val previous = input.get()
                    input.remove()
                    try { submit.invoke(host, active.stockTarget, active.stockFinal, true) }
                    finally { input.set(previous) }
                }
            }
                .onSuccess { status(Settings.STATE_READY, path) }
                .onFailure { disable() }
        }
        private fun disable() {
            failed = true
            cropBridge.reset()
            clear()
            status(Settings.STATE_ERROR, "Zoom contract failed · stock zoom")
        }
        fun status(value: String, path: String = VENDOR_PATH, force: Boolean = false) {
            val now = SystemClock.uptimeMillis()
            if (!force && value == state && path == mechanism && now - lastStatus < 350) return
            state = value
            mechanism = path
            lastStatus = now
            val details = Bundle().apply {
                putInt("build", BuildConfig.VERSION_CODE)
                putString("state", value)
                putString("mechanism", path)
                if (config.diagnostics) {
                    putFloat("target", stockTarget)
                    putFloat("applied", reportedRatio)
                }
            }
            runCatching { app.contentResolver.call(SettingsProvider.CONTENT_URI, Settings.REPORT, null, details) }
        }
    }
}
