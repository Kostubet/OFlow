package com.cosmod.launcherglass.xposed

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CaptureResult
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.camera.CameraDefaultGallery
import com.cosmod.launcherglass.camera.CameraZoomSettings as Settings
import com.cosmod.launcherglass.camera.LensSwitchCropBridge
import com.cosmod.launcherglass.camera.LensSwitchRules
import com.cosmod.launcherglass.camera.NativeZoomAnimatorController
import com.cosmod.launcherglass.camera.PhotoInterpolatorMode
import com.cosmod.launcherglass.camera.PhotoWheelZoomAnimation
import com.cosmod.launcherglass.camera.PhotoZoomAnimation
import com.cosmod.launcherglass.camera.PhotoZoomTuning
import com.cosmod.launcherglass.camera.ZoomAnimatorHandle
import com.cosmod.launcherglass.camera.ZoomFrameWatchdog
import com.cosmod.launcherglass.camera.ZoomSmoothing
import com.cosmod.launcherglass.camera.ZoomTuning
import com.cosmod.launcherglass.camera.evaluate
import com.cosmod.launcherglass.camera.photoZoomDurationMs
import com.cosmod.launcherglass.ui.SettingsProvider
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal object CameraVideoZoom {
    private const val VENDOR_PATH = "Oplus ZoomPresenter · vendor and capture request"
    private const val PHOTO_PATH = "Photo zoom curve · camera zoom ratio"
    private enum class Input(val key: String, val gesture: Boolean) {
        PINCH(Settings.PINCH, true),
        SLIDER(Settings.SLIDER, true),
        POINT_TAP(Settings.STEPS, false),
        STEP_TAP(Settings.STEPS, false),
        STEP_ANIM(Settings.STEPS, false),
    }

    private class PhotoZoomTimeInterpolator(
        private val mode: PhotoInterpolatorMode,
    ) : TimeInterpolator {
        override fun getInterpolation(input: Float): Float = mode.evaluate(input.toDouble()).toFloat()
    }

    private class ValueAnimatorHandle(
        private val animator: ValueAnimator,
    ) : ZoomAnimatorHandle<TimeInterpolator?> {
        private var finishListener: Animator.AnimatorListener? = null

        override val key: Any get() = animator
        override val isStarted: Boolean get() = animator.isStarted
        override val repeatCount: Int get() = animator.repeatCount
        override val propertyValueCount: Int get() = animator.values?.size ?: 0
        override val initialValue: Any? get() = animator.animatedValue

        override var durationMs: Long
            get() = animator.duration
            set(value) {
                animator.duration = value
            }

        override var interpolator: TimeInterpolator?
            get() = animator.interpolator
            set(value) {
                animator.interpolator = value
            }

        override fun attachFinishListener(onFinished: () -> Unit) {
            detachFinishListener()
            val listener = object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = onFinished()
                override fun onAnimationCancel(animation: Animator) = onFinished()
            }
            finishListener = listener
            animator.addListener(listener)
        }

        override fun detachFinishListener() {
            val listener = finishListener ?: return
            finishListener = null
            animator.removeListener(listener)
        }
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
            val defaultGallery: Boolean = false,
            val diagnostics: Boolean = false,
            val inputs: Set<Input> = emptySet(),
            val tuning: ZoomTuning = ZoomTuning(),
            val photoTuning: PhotoZoomTuning = PhotoZoomTuning(),
        )
        private data class Move(
            val presenter: WeakReference<Any>,
            val engine: ZoomSmoothing? = null,
            val photoEngine: PhotoZoomAnimation? = null,
            val photoWheel: PhotoWheelZoomAnimation? = null,
            val pointTap: Boolean = false,
            var region: Int,
            val startRegion: Int = region,
            var lastCommand: Float,
            var stockTarget: Float,
            var stockFinal: Float,
            val lower: Float,
            val upper: Float,
            val watchdog: ZoomFrameWatchdog,
            val allowCrossLens: Boolean = false,
        )

        private class LensCropSession(
            presenter: Any,
            processor: Any,
        ) {
            val presenter = WeakReference(presenter)
            val processor = WeakReference(processor)
            val bridge = LensSwitchCropBridge()
        }

        private class DirectLensTap(val host: Any) {
            var started = false
            var submitted = false
        }

        private class StockZoomCall(
            val owner: Any,
            val host: Any,
            val directTap: DirectLensTap?,
            val applyPhotoCurve: Boolean,
        ) {
            var animator: ValueAnimator? = null
            var start = Float.NaN
            var target = Float.NaN
            var starting = false
        }

        private class StockPhotoRun(call: StockZoomCall, animator: ValueAnimator) {
            val host = WeakReference(call.host)
            val animator = WeakReference(animator)
            val target = call.target
        }

        private val main = Handler(Looper.getMainLooper())
        private val input = ThreadLocal<Input?>()
        private val internalSubmit = ThreadLocal<Boolean>()
        private val launchingDefaultGallery = ThreadLocal<Boolean>()
        private val directLensTap = ThreadLocal<DirectLensTap>()
        private val stockZoomCall = ThreadLocal<StockZoomCall>()
        private var hardwareRampCheck: ((Any) -> Boolean)? = null
        @Volatile private var stockPhotoRun: StockPhotoRun? = null
        private val frameCrop = ThreadLocal<Float>()
        private val glCropHookLock = Any()
        @Volatile private var cropSession: LensCropSession? = null
        private var stockSat = false
        @Volatile private var satHost: WeakReference<Any>? = null
        @Volatile private var satUntil = 0L
        @Volatile private var hookedProcessorClass: Class<*>? = null
        @Volatile private var hookedCanvasClass: Class<*>? = null
        private val frameQueued = AtomicBoolean(false)
        private val animatorHandles = WeakHashMap<ValueAnimator, WeakReference<ValueAnimatorHandle>>()
        private val nativeAnimator: NativeZoomAnimatorController<TimeInterpolator?> =
            NativeZoomAnimatorController<TimeInterpolator?>(
            isOwnInterpolator = { it is PhotoZoomTimeInterpolator },
            onRestored = ::onStockZoomRestored,
        )
        @Volatile private var config = Config()
        @Volatile private var move: Move? = null
        @Volatile private var stalledPresenter: WeakReference<Any>? = null
        @Volatile private var appliedHost: WeakReference<Any>? = null
        @Volatile private var sampleUntil = 0L
        private var appliedRatio = Float.NaN
        private var appliedAt = 0L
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

        private val expireLensCrop = Runnable { cropSession = null }

        private fun onStockZoomRestored(host: Any) {
            if (stockPhotoRun?.host?.get() === host) stockPhotoRun = null
            if (!failed && move == null && !nativeAnimator.hasActiveOverride()) {
                status(Settings.STATE_READY, PHOTO_PATH)
            }
        }

        private fun restoreStockZoom(host: Any? = null) {
            if (host == null || stockPhotoRun?.host?.get() === host) stockPhotoRun = null
            if (host == null) nativeAnimator.restoreAll() else nativeAnimator.restoreForHost(host)
            if (!failed && move == null && state == Settings.STATE_ACTIVE && mechanism == PHOTO_PATH &&
                !nativeAnimator.hasActiveOverride()) status(Settings.STATE_READY, PHOTO_PATH)
        }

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
                        defaultGallery = it.getBoolean(Settings.DEFAULT_GALLERY),
                        diagnostics = it.getBoolean(Settings.DIAGNOSTICS),
                        inputs = Input.entries.filter { input -> it.getBoolean(input.key) }.toSet(),
                        tuning = Settings.tuning { key -> it.getInt(key, Settings.integers.getValue(key)) },
                        photoTuning = Settings.photoTuning { knob -> it.getInt(knob.key, knob.default) },
                    )
                }
            }, apply = { next ->
                val previous = config
                config = next
                if (previous.lensCrop && !next.lensCrop) {
                    cropSession = null
                    satHost = null
                }
                if (previous.photoAnim && !next.photoAnim) {
                    stockPhotoRun?.animator?.get()?.cancel()
                    restoreStockZoom()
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
            val members = listOfNotNull(zoomState, currentRatio, zoomUi, recordMin, recordMax, stage,
                getResult, resultGet, submit, dispatch, currentModeName, sat,
                getEffectProcessor) + checks + boundaries
            members.forEach { it.isAccessible = true }
            val uiCallbackClass = type("com.oplus.camera.feature.zoom.ui.i")
            val uiOnCallback = runCatching {
                uiCallbackClass.declaredFields.first { it.type == ui }.apply { isAccessible = true }
            }.getOrNull()
            val appVersion = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
            class PointTapMethods(val click: Method, val event: Method, val target: Method, val controls: Field)
            // Validate both the button handler and its hardware ramp before taking over a tap.
            val pointTap = if (presenter.name == "fm.g0" && appVersion == "7.006.317" && resultGet != null) {
                runCatching {
                    val listener = type(sliderListenerClass)
                    val eventType = type("com.oplus.camera.CamCmdUtil\$UI_EVENT")
                    val click = listener.getDeclaredMethod("o", float, bool)
                    val event = listener.getDeclaredMethod("a", eventType, FloatArray::class.java)
                    val target = presenter.getDeclaredMethod("G3", float)
                    val controls = listener.getDeclaredField("a").apply { isAccessible = true }
                    check(click.returnType == bool && event.returnType == Void.TYPE &&
                        target.returnType == Void.TYPE && controls.type == ui && eventType.isEnum)
                    PointTapMethods(click, event, target, controls)
                }.getOrNull()
            } else null
            val sources = mapOf(
                Input.POINT_TAP to listOfNotNull(pointTap?.click),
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
            // These versions use a separate hardware-ramp capability for the same animator.
            val hardwareZoomMethod = when (presenter.name to appVersion) {
                "fm.g0" to "7.006.317" -> "Q2"
                "zl.c0" to "7.006.144" -> "P2"
                else -> null
            }?.let { name ->
                runCatching { presenter.getDeclaredMethod(name).apply { isAccessible = true } }
                    .getOrNull()?.takeIf { it.returnType == bool }
            }
            val tapFlag = runCatching { ui.getDeclaredField("R0").apply { isAccessible = true } }
                .getOrNull()?.takeIf { it.type == bool }
            val zoomAnimMethod = zoomAnimUtil?.let { cls ->
                runCatching { cls.getDeclaredMethod("a", float, float, bool, bool).apply { isAccessible = true } }
                    .getOrNull()?.takeIf { it.returnType == Void.TYPE }
            }
            val zoomAnimOnUi = zoomAnimUtil?.let { cls ->
                runCatching { ui.getDeclaredField("j0").apply { isAccessible = true } }
                    .getOrNull()?.takeIf { it.type == cls }
            }
            val zoomAnimCallbackField = zoomAnimUtil?.let { cls ->
                runCatching {
                    cls.declaredFields.first { it.type.name == "com.oplus.camera.feature.zoom.ui.f\$b" }
                        .apply { isAccessible = true }
                }.getOrNull()
            }
            val zoomAnimValueField = zoomAnimUtil?.let { cls ->
                val fields = cls.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
                val exact = fields.filter { ValueAnimator::class.java.isAssignableFrom(it.type) }
                val candidate = when {
                    exact.size == 1 -> exact[0]
                    exact.isEmpty() -> fields.singleOrNull { it.type == Animator::class.java }
                    else -> null
                }
                candidate?.apply { isAccessible = true }
            }
            fun resolveZoomAnimHost(animUtil: Any): Any? {
                val callback = zoomAnimCallbackField?.get(animUtil) ?: return null
                if (!uiCallbackClass.isInstance(callback)) return null
                val uiObject = uiOnCallback?.get(callback) ?: return null
                return presenterFieldOnUi.get(uiObject)
            }
            val pausing = presenter.getDeclaredMethod("onPause", bool)
            val sessionState = type("com.oplus.camera.protocal.event.message.deviceProtocol.deviceControlCallback.EventMessageSessionState")
            val session = presenter.getDeclaredMethod("onSessionCallback", sessionState)
            val sessionStage = sessionState.getDeclaredField("b").apply { isAccessible = true }
            val hooks = mutableListOf<XC_MethodHook.Unhook>()
            fun hook(member: Member, callback: XC_MethodHook) { hooks += XposedBridge.hookMethod(member, callback) }
            try {
                // X3 stores zoom velocity and SatCrossAnimManager reads it through the same gate.
                // The camera decides when the master sensor changes and how to blend the frames.
                val satGate = if (pointTap != null) runCatching {
                    check(type("mo.l").getDeclaredMethod("c").returnType == bool)
                    check(type("lo.h1").getDeclaredField("X0").type == type("ir.a"))
                    presenter.getDeclaredMethod("e3").also { check(it.returnType == bool) }
                }.getOrNull() else null
                if (satGate != null) {
                    hook(satGate, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!failed && config.lensCrop && satHost?.get() === param.thisObject &&
                                SystemClock.uptimeMillis() < satUntil && param.result == false) {
                                param.result = true
                            }
                        }
                    })
                    stockSat = true
                }
                if (pointTap != null) {
                    hook(pointTap.event, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val name = (param.args[0] as? Enum<*>)?.name
                            if (name != "TAPZOOM_DOWN" && name != "TAPZOOM_UP") return
                            val controls = pointTap.controls.get(param.thisObject) ?: return
                            val host = presenterFieldOnUi.get(controls) ?: return
                            if (canAnimatePointTap(host)) param.result = null
                        }
                    })
                    hook(pointTap.target, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (input.get() == Input.POINT_TAP && (param.args[0] as Float) > 0f &&
                                canAnimatePointTap(param.thisObject)) param.result = null
                        }
                    })
                }
                for ((kind, methods) in sources) for (method in methods) hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() != Looper.getMainLooper()) return
                        param.setObjectExtra("cpiZoomSource", input.get())
                        if (kind == Input.STEP_ANIM || input.get() == null) input.set(kind)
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
                        if (failed) return
                        val movement = move
                        val host = param.thisObject
                        val crop = cropSession?.takeIf { it.presenter.get() === host }
                        val waiting = stalledPresenter?.get() === host
                        val diagnostics = config.diagnostics
                        val now = SystemClock.uptimeMillis()
                        val sampleCrop = crop?.bridge?.isWatching(now) == true
                        val reportRatio = diagnostics && now - lastStatus >= 350L
                        val movementForHost = movement?.presenter?.get() === host
                        val sampleRatio = pointTap != null && config.photoAnim && (movementForHost ||
                            movement == null && now < sampleUntil && appliedHost?.get() === host)
                        val needFrameTick = waiting || movementForHost ||
                            (movement == null && diagnostics && now - lastStatus >= 500L)
                        if (!sampleCrop && !needFrameTick && !sampleRatio) return

                        val data = param.args[0] ?: return
                        if (runCatching { stage.getInt(data) }.getOrNull() != 1) return
                        if (!sampleCrop && !frameQueued.compareAndSet(false, true)) return
                        val result = if (resultGet != null && (sampleCrop || reportRatio || sampleRatio)) {
                            runCatching { getResult.invoke(data) }.getOrNull()
                        } else null
                        val applied = if (result != null && resultGet != null) {
                            runCatching {
                                resultGet.invoke(null, CaptureResult.CONTROL_ZOOM_RATIO, result) as? Float
                            }.getOrNull() ?: Float.NaN
                        } else Float.NaN
                        val sensorNs = if (movementForHost && movement?.pointTap == true &&
                            result != null && resultGet != null) {
                            runCatching {
                                resultGet.invoke(null, CaptureResult.SENSOR_TIMESTAMP, result) as? Long
                            }.getOrNull() ?: 0L
                        } else 0L
                        if (sampleCrop && crop != null) {
                            val physicalId = if (result != null && resultGet != null) {
                                runCatching {
                                    resultGet.invoke(null, CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID, result)
                                        as? String
                                }.getOrNull()
                            } else null
                            crop.bridge.onPreviewFrame(
                                applied.toDouble(),
                                physicalId,
                                now,
                                movement?.lastCommand?.toDouble() ?: Double.NaN,
                            )
                            if ((!needFrameTick && !sampleRatio) || !frameQueued.compareAndSet(false, true)) return
                        }
                        main.post {
                            frameQueued.set(false)
                            if (stalledPresenter?.get() === host && now >= stalledAt) stalledPresenter = null
                            if (movement !== move || failed) return@post
                            if (sampleRatio && applied.isFinite() && applied > 0f) {
                                if (appliedHost?.get() !== host) appliedHost = WeakReference(host)
                                appliedRatio = applied
                                appliedAt = now
                            }
                            if (!needFrameTick) return@post
                            if (reportRatio && config.diagnostics && applied.isFinite()) reportedRatio = applied
                            runCatching { onFrame(host, now, sensorNs) }.onFailure { disable() }
                        }
                    }
                })
                if (zoomAnimMethod != null && zoomAnimValueField != null && zoomAnimCallbackField != null &&
                    uiOnCallback != null) {
                    if (hardwareZoomMethod != null) {
                        hardwareRampCheck = { host ->
                            runCatching { hardwareZoomMethod.invoke(host) == true }.getOrDefault(true)
                        }
                    }
                    hook(ValueAnimator::class.java.getDeclaredMethod("setFloatValues", FloatArray::class.java),
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val call = stockZoomCall.get() ?: return
                                val values = param.args[0] as? FloatArray ?: return
                                if (values.size != 2) return
                                call.animator = param.thisObject as ValueAnimator
                                call.start = values[0]
                                call.target = values[1]
                            }
                        },
                    )
                    hook(ValueAnimator::class.java.getDeclaredMethod("start"), object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val call = stockZoomCall.get() ?: return
                            val animator = param.thisObject as ValueAnimator
                            if (zoomAnimValueField.get(call.owner) !== animator) return
                            call.starting = true
                            param.setObjectExtra("cpiStockZoomStart", call)

                            if (!call.applyPhotoCurve) return
                            val start = call.start
                            val target = call.target
                            if (call.animator !== animator || !start.isFinite() || !target.isFinite() ||
                                start <= 0f || target <= 0f || abs(target - start) < 0.001f ||
                                !ValueAnimator.areAnimatorsEnabled()) return
                            val mode = PhotoInterpolatorMode.LogRatio(start.toDouble(), target.toDouble())
                            val applied = nativeAnimator.applyBeforeStart(
                                handleFor(animator), call.host, start.toDouble(), target.toDouble(), mode,
                            ) { PhotoZoomTimeInterpolator(it) }
                            if (applied) {
                                stockPhotoRun = StockPhotoRun(call, animator)
                                if (config.diagnostics) stockTarget = target
                            }
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val call = param.getObjectExtra("cpiStockZoomStart") as? StockZoomCall ?: return
                            if (param.hasThrowable()) {
                                call.starting = false
                                restoreStockZoom(call.host)
                            } else {
                                call.directTap?.started = true
                                if (stockPhotoRun?.animator?.get() === param.thisObject) {
                                    status(Settings.STATE_ACTIVE, PHOTO_PATH)
                                }
                            }
                        }
                    })
                    hook(zoomAnimMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (Looper.myLooper() != Looper.getMainLooper()) return
                            param.setObjectExtra("cpiNativeZoomSource", input.get())
                            param.setObjectExtra("cpiPreviousStockZoom", stockZoomCall.get())
                            input.set(Input.STEP_ANIM)
                            stockZoomCall.remove()
                            if (failed || (!config.photoAnim && !config.lensCrop && move == null)) return
                            runCatching {
                                val host = resolveZoomAnimHost(param.thisObject) ?: return@runCatching
                                val target = param.args[0] as Float
                                val start = param.args[1] as Float
                                if (!target.isFinite() || !start.isFinite() || target <= 0f || start <= 0f ||
                                    abs(target - start) < 0.001f) return@runCatching
                                val canAnimate = allowedForVideoMode(host)
                                val routed = directLensTap.get()?.takeIf { it.host === host }
                                val usePhotoCurve = (routed != null || config.photoAnim && canAnimate && hardwareZoomMethod != null) &&
                                    runCatching {
                                        config.photoAnim && canAnimate && hardwareZoomMethod?.invoke(host) == false
                                    }.getOrDefault(false)
                                if (routed != null || usePhotoCurve) {
                                    stockZoomCall.set(StockZoomCall(param.thisObject, host, routed, usePhotoCurve))
                                }
                                if ((usePhotoCurve || !config.photoAnim) && move?.presenter?.get() === host) {
                                    clear()
                                    status(Settings.STATE_READY)
                                }
                                if (config.lensCrop && stockSat && canAnimate) {
                                    armStockSat(host)
                                } else if (config.lensCrop && !stockSat) {
                                    val now = SystemClock.uptimeMillis()
                                    val watching = cropSession?.takeIf { it.presenter.get() === host }
                                        ?.bridge?.isWatching(now) == true
                                    if (target < start && canAnimate &&
                                        (!staysOnLens(host, start, target, region(host, start)) || watching)) {
                                        armLensCrop(host, start, target)
                                    } else if (target > start && cropSession?.presenter?.get() === host) {
                                        cropSession?.bridge?.stopWatching()
                                    }
                                }
                            }
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (Looper.myLooper() == Looper.getMainLooper()) {
                                input.set(param.getObjectExtra("cpiNativeZoomSource") as? Input)
                                stockZoomCall.set(param.getObjectExtra("cpiPreviousStockZoom") as? StockZoomCall)
                            }
                        }
                    })
                }
                fun cancel(host: Any, configuredSession: Boolean = false) {
                    val movement = move?.takeIf { it.presenter.get() === host }
                    val crop = cropSession?.takeIf { it.presenter.get() === host }
                    val photo = stockPhotoRun?.takeIf { it.host.get() === host }
                    val work = Runnable {
                        if (configuredSession && movement?.pointTap == true && move === movement &&
                            runCatching { allowedForVideoMode(host) }.getOrDefault(false)) return@Runnable
                        if (!configuredSession && satHost?.get() === host) satHost = null
                        if (appliedHost?.get() === host) {
                            sampleUntil = 0L
                            appliedHost = null
                        }
                        // A new session can be part of a lens handover during an ongoing clip.
                        val recordingHandover = configuredSession && runCatching {
                            checks[0].invoke(host) == true && checks[2].invoke(host) == true &&
                                checks[3].invoke(host) == false && checks[6].invoke(host) == false
                        }.getOrDefault(false)
                        if (!recordingHandover) {
                            if (crop != null && cropSession === crop) cropSession = null
                            if (photo != null && stockPhotoRun === photo) {
                                photo.animator.get()?.cancel()
                                if (stockPhotoRun === photo) restoreStockZoom(host)
                            }
                        }
                        if (movement != null && move === movement) {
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
                        if (stage == 1 || stage == 5) cancel(param.thisObject, configuredSession = stage == 1)
                    }
                })
                installDefaultGalleryHooks(loader)
            } catch (failure: Throwable) {
                hooks.forEach { runCatching { it.unhook() } }
                throw failure
            }
            status(Settings.STATE_READY)
        }

        private fun canAnimatePointTap(host: Any): Boolean =
            !failed && config.photoAnim && Looper.myLooper() == Looper.getMainLooper() &&
                stalledPresenter?.get() !== host && allowedForVideoMode(host)

        private fun beforeSubmit(param: XC_MethodHook.MethodHookParam) {
            if (internalSubmit.get() == true) return
            val host = param.thisObject
            val source = input.get()
            if (source == Input.STEP_ANIM) {
                val call = stockZoomCall.get()
                val routed = call?.directTap
                if (routed != null && routed.host === host) {
                    // Preparation can invoke the same tap handler. Only the animator may submit.
                    if (!call.starting) param.result = null
                    else if (param.args[2] == true) routed.submitted = true
                    return
                }
                if (hardwareRampCheck?.invoke(host) == false) return
            }
            val target = param.args[0] as Float
            val final = param.args[1] as Float
            val end = if (final > 0f) final else target
            val existingPhoto = stockPhotoRun?.takeIf { it.host.get() === host }
            if (existingPhoto != null && (source?.gesture == true ||
                (source == Input.STEP_TAP || source == Input.POINT_TAP) && param.args[2] == true)) {
                val existingAnimator = existingPhoto.animator.get()
                // The in-flight stock animation already owns this destination.
                if (source == Input.STEP_TAP && existingAnimator?.isStarted == true &&
                    abs(target - existingPhoto.target) < 0.001f && abs(end - target) < 0.001f) {
                    param.result = null
                    return
                }
                // Cancel before preparing the next camera zoom target.
                existingAnimator?.cancel()
            }
            if (param.args[2] != true) return
            val settings = config
            val running = move?.takeIf { it.presenter.get() === host }
            val photoSource = source == Input.POINT_TAP || source == Input.STEP_TAP || source == Input.SLIDER ||
                (source == Input.STEP_ANIM && hardwareRampCheck?.invoke(host) != false)
            val trackCrop = settings.lensCrop && photoSource
            val wantsPhoto = settings.photoAnim && photoSource
            val canUseVideoMode = (trackCrop || wantsPhoto || settings.diagnostics && source != null) &&
                allowedForVideoMode(host)
            val photoIntercept = wantsPhoto && canUseVideoMode && stalledPresenter?.get() !== host
            val iosIntercept = false
            if (settings.diagnostics && target.isFinite() && (photoIntercept || iosIntercept || canUseVideoMode)) {
                stockTarget = target
                if (running == null && SystemClock.uptimeMillis() - lastStatus >= 350) status(Settings.STATE_OBSERVING)
            }

            if (trackCrop && canUseVideoMode && stockSat) armStockSat(host)
            val canWatchHandover = trackCrop && canUseVideoMode && !stockSat
            if (!photoIntercept && !iosIntercept && !canWatchHandover) {
                if (running != null) {
                    clear()
                    status(Settings.STATE_READY)
                }
                return
            }

            val now = SystemClock.uptimeMillis()
            val pointTap = source == Input.POINT_TAP
            if (pointTap && photoIntercept && running?.pointTap == true && running.stockTarget == target) {
                param.result = null
                return
            }
            val requested = running?.lastCommand ?: currentRatio.getFloat(zoomState.get(host))
            val controls = zoomUi.get(host) ?: return
            val rawMin = recordMin.getFloat(controls)
            val rawMax = recordMax.getFloat(controls)
            val hasValidBounds = rawMin.isFinite() && rawMax.isFinite() && rawMin > 0f && rawMax >= rawMin
            val min = if (hasValidBounds) rawMin else 0.5f
            val max = if (hasValidBounds) rawMax else 120f
            val current = if (pointTap && appliedHost?.get() === host &&
                now - appliedAt in 0..150L && appliedRatio in min..max) appliedRatio else requested
            if (source?.gesture == true && running == null && appliedHost?.get() === host) {
                sampleUntil = 0L
                appliedHost = null
            }
            if (!current.isFinite() || !target.isFinite() || !final.isFinite() ||
                current !in min..max || target !in min..max || (final > 0f && final !in min..max) ||
                abs(target - current) < .001f) {
                if (running != null) {
                    clear()
                    status(Settings.STATE_READY)
                }
                return
            }

            val region = region(host, current)
            val endOnSameLens = end == target || staysOnLens(host, current, end, region)
            val sameLens = endOnSameLens && staysOnLens(host, current, target, region)
            val destination = if (endOnSameLens) target else end
            if (canWatchHandover) {
                val watching = cropSession?.takeIf { it.presenter.get() === host }
                    ?.bridge?.isWatching(now) == true
                if (destination < current && (!sameLens || watching)) {
                    armLensCrop(host, current, destination)
                } else if (destination > current && cropSession?.presenter?.get() === host) {
                    cropSession?.bridge?.stopWatching()
                }
            }
            if (!photoIntercept && (!sameLens || iosIntercept && region == 0 && sat.invoke(host, "func_sat_camera") == true)) {
                // Keep the original request when the stock animated route is unavailable.
                if (running != null) {
                    clear()
                    status(Settings.STATE_READY, "Lens boundary · stock zoom")
                }
                return
            }
            if (!photoIntercept && !iosIntercept) {
                if (running != null) clear()
                return
            }

            if (running != null && running.watchdog.remaining(now) == 0L) {
                waitForPreview(host, now)
                clear()
                status(Settings.STATE_READY, "Camera frames paused · stock zoom")
                return
            }
            if (photoIntercept) {
                val active = if (source == Input.SLIDER) {
                    (running?.takeIf { it.photoWheel != null } ?: Move(
                        presenter = WeakReference(host),
                        photoWheel = PhotoWheelZoomAnimation(current.toDouble()),
                        region = region,
                        startRegion = region,
                        lastCommand = current,
                        stockTarget = target,
                        stockFinal = final,
                        lower = min,
                        upper = max,
                        watchdog = ZoomFrameWatchdog(now, ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS),
                        allowCrossLens = true,
                    )).also {
                        it.watchdog.acceptFrame(now)
                        it.photoWheel?.aim(target.toDouble(), now / 1000.0)
                    }
                } else {
                    (running?.takeIf { !pointTap && !it.pointTap && it.photoEngine != null } ?: Move(
                        presenter = WeakReference(host),
                        photoEngine = PhotoZoomAnimation(current.toDouble(), settings.photoTuning),
                        pointTap = pointTap,
                        region = region,
                        startRegion = region,
                        lastCommand = requested,
                        stockTarget = target,
                        stockFinal = final,
                        lower = min,
                        upper = max,
                        watchdog = ZoomFrameWatchdog(now, ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS),
                        allowCrossLens = true,
                    )).also {
                        it.watchdog.acceptFrame(now)
                        it.photoEngine?.aim(target.toDouble(), now / 1000.0)
                    }
                }
                active.stockTarget = target
                active.stockFinal = final
                move = active
                if (active !== running) {
                    main.removeCallbacks(timeout)
                    main.postDelayed(timeout, ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS)
                }
                param.result = null
                if (state != Settings.STATE_ACTIVE || mechanism != PHOTO_PATH) status(Settings.STATE_ACTIVE, PHOTO_PATH)
                return
            }
            val active = running?.takeIf { it.engine != null && it.region == region } ?: Move(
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
            active.engine?.aim(target.toDouble(), now / 1000.0, source?.gesture == true)
            active.stockTarget = target
            active.stockFinal = final
            move = active
            if (active !== running) {
                main.removeCallbacks(timeout)
                main.postDelayed(timeout, ZoomFrameWatchdog.TIMEOUT_MS)
            }
            // Keep the stock UI and listeners; the preview callback alone submits the intermediate ratios.
            param.args[0] = current
            param.args[2] = false
            if (state != Settings.STATE_ACTIVE || mechanism != VENDOR_PATH) status(Settings.STATE_ACTIVE, VENDOR_PATH)
        }

        private fun onFrame(host: Any, time: Long, sensorNs: Long) {
            val active = move
            if (active?.presenter?.get() !== host) {
                if (config.diagnostics && time - lastStatus >= 500) {
                    if (stockPhotoRun?.host?.get() === host) status(Settings.STATE_ACTIVE, PHOTO_PATH)
                    else if (allowedForVideoMode(host)) status(Settings.STATE_OBSERVING)
                }
                return
            }
            val movement = requireNotNull(active)
            val photoWheel = movement.photoWheel
            val photoEngine = movement.photoEngine
            if (photoWheel != null || photoEngine != null) {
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
                if (movement.pointTap && config.lensCrop && stockSat) armStockSat(host)
                val next = (photoWheel?.step(time / 1000.0) ?: photoEngine!!.step(time / 1000.0, sensorNs))
                    .toFloat().coerceIn(movement.lower, movement.upper)
                val stillActive = photoWheel?.active ?: photoEngine!!.active
                if (!movement.allowCrossLens && !staysOnLens(host, movement.lastCommand, next, movement.region)) {
                    finishWithStockTarget(PHOTO_PATH)
                    return
                }
                // The stock final notification already dispatches the ratio.
                if (!stillActive && region(host, next) != movement.startRegion) {
                    submitInternal(host, next, movement.stockFinal)
                } else if ((abs(next - movement.lastCommand) >= maxOf(.001f, next * .0005f) ||
                    !stillActive) && (!movement.pointTap || next != movement.lastCommand)) {
                    dispatch.invoke(host, next, true)
                    movement.lastCommand = next
                }
                if (!stillActive) {
                    if (movement.pointTap) sampleUntil = time + ZoomFrameWatchdog.TIMEOUT_MS
                    clear()
                    status(Settings.STATE_READY, PHOTO_PATH)
                } else if (config.diagnostics && time - lastStatus >= 350) {
                    status(Settings.STATE_ACTIVE, PHOTO_PATH)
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
            if (!staysOnLens(host, movement.lastCommand, next, movement.region)) {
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
        private fun staysOnLens(host: Any, start: Float, target: Float, startRegion: Int): Boolean =
            !LensSwitchRules.crossesLensBoundary(start.toDouble(), target.toDouble()) &&
                region(host, target) == startRegion

        private fun waitForPreview(host: Any, now: Long) {
            stalledAt = now
            stalledPresenter = WeakReference(host)
        }
        private fun armStockSat(host: Any) {
            val now = SystemClock.uptimeMillis()
            if (satHost?.get() !== host || now >= satUntil) {
                if (sat.invoke(host, "func_sat_camera") != true) return
                satHost = WeakReference(host)
            }
            // Allow the last sensor change to arrive after the wheel is released.
            satUntil = now + ZoomFrameWatchdog.PHOTO_SWITCH_TIMEOUT_MS
        }

        private fun armLensCrop(host: Any, start: Float, target: Float) {
            val processor = runCatching { getEffectProcessor?.invoke(host) }.getOrNull() ?: return
            if (!ensureGlCropHook(processor)) return
            val crop = cropSession?.takeIf { it.presenter.get() === host && it.processor.get() === processor }
                ?: LensCropSession(host, processor)
            val durationMs = photoZoomDurationMs(start.toDouble(), target.toDouble())
            val now = SystemClock.uptimeMillis()
            val expiresAt = crop.bridge.beginZoomOut(start.toDouble(), target.toDouble(), durationMs, now)
            cropSession = crop
            main.removeCallbacks(expireLensCrop)
            main.postAtTime(expireLensCrop, expiresAt)
        }

        private fun handleFor(animator: ValueAnimator): ValueAnimatorHandle =
            animatorHandles[animator]?.get() ?: ValueAnimatorHandle(animator).also {
                animatorHandles[animator] = WeakReference(it)
            }

        private fun ensureGlCropHook(processor: Any): Boolean = synchronized(glCropHookLock) {
            val type = processor.javaClass
            hookedProcessorClass?.let { return@synchronized it == type }
            fun isScaleProcess(method: Method) = method.name == "scaleEffectProcess" &&
                method.parameterTypes.size == 7 && !Modifier.isAbstract(method.modifiers)
            val scaleMethod = type.declaredMethods.firstOrNull(::isScaleProcess)
                ?: type.methods.firstOrNull(::isScaleProcess) ?: return@synchronized false
            runCatching {
                scaleMethod.isAccessible = true
                XposedBridge.hookMethod(scaleMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (failed || !config.lensCrop) return
                        val crop = cropSession?.takeIf { it.processor.get() === param.thisObject } ?: return
                        val scale = crop.bridge.currentScale(SystemClock.uptimeMillis())
                        if (scale <= 1.0005f || !ensureCanvasScaleHook(param.args.getOrNull(0))) return
                        frameCrop.set(scale)
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        frameCrop.remove()
                    }
                })
                hookedProcessorClass = type
            }.isSuccess
        }

        private fun ensureCanvasScaleHook(canvas: Any?): Boolean = synchronized(glCropHookLock) {
            val type = canvas?.javaClass ?: return@synchronized false
            hookedCanvasClass?.let { return@synchronized it == type }
            val floatType = Float::class.javaPrimitiveType!!
            val parameters = arrayOf(floatType, floatType)
            fun isCanvasScale(method: Method) = method.name == "e" && !Modifier.isAbstract(method.modifiers) &&
                method.parameterTypes.contentEquals(parameters)
            val scaleMethod = type.declaredMethods.firstOrNull(::isCanvasScale)
                ?: type.methods.firstOrNull(::isCanvasScale) ?: return@synchronized false
            runCatching {
                scaleMethod.isAccessible = true
                XposedBridge.hookMethod(scaleMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val scale = frameCrop.get() ?: return
                        frameCrop.remove()
                        if (failed || !config.lensCrop) return
                        val sx = param.args[0] as Float
                        val sy = param.args[1] as Float
                        if (!sx.isFinite() || !sy.isFinite() || abs(sx) < 1e-4f || abs(sy) < 1e-4f) return
                        param.args[0] = sx * scale
                        param.args[1] = sy * scale
                    }
                })
                hookedCanvasClass = type
            }.isSuccess
        }

        private fun openDefaultGallery(activity: Activity, uri: Uri, mimeType: String?): Boolean {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                val type = CameraDefaultGallery.normalizedMimeType(mimeType, uri.toString())
                if (type != null) setDataAndType(uri, type) else data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val previous = launchingDefaultGallery.get()
            launchingDefaultGallery.set(true)
            return try {
                activity.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            } finally {
                if (previous == null) launchingDefaultGallery.remove() else launchingDefaultGallery.set(previous)
            }
        }

        private fun installDefaultGalleryHooks(loader: ClassLoader) {
            fun findActivityField(type: Class<*>): Field? {
                var current: Class<*>? = type
                while (current != null && current != Any::class.java) {
                    current.declaredFields.firstOrNull {
                        Activity::class.java.isAssignableFrom(it.type)
                    }?.let { return it.apply { isAccessible = true } }
                    current = current.superclass
                }
                return null
            }

            runCatching {
                val helper = Class.forName("com.oplus.camera.helper.GalleryHelper", false, loader)
                val activityField = runCatching { helper.getDeclaredField("a").apply { isAccessible = true } }
                    .getOrNull()?.takeIf { Activity::class.java.isAssignableFrom(it.type) }
                    ?: findActivityField(helper) ?: return@runCatching
                val openMethod = helper.declaredMethods.firstOrNull {
                    it.name == "o" && it.parameterTypes.size == 3 &&
                        it.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                        it.returnType == Boolean::class.javaPrimitiveType
                } ?: return@runCatching
                var uriField: Field? = null
                var mimeField: Field? = null
                XposedBridge.hookMethod(openMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (failed || !config.defaultGallery) return
                        val media = param.args.getOrNull(1) ?: return
                        val mediaType = media.javaClass
                        val uField = uriField ?: (runCatching { mediaType.getDeclaredField("b") }.getOrNull()
                            ?.takeIf { Uri::class.java.isAssignableFrom(it.type) }
                            ?: mediaType.declaredFields.firstOrNull { Uri::class.java.isAssignableFrom(it.type) })
                            ?.apply { isAccessible = true }?.also { uriField = it } ?: return
                        val uri = runCatching { uField.get(media) as? Uri }.getOrNull() ?: return
                        val mField = mimeField ?: (runCatching { mediaType.getDeclaredField("c") }.getOrNull()
                            ?.takeIf { it.type == String::class.java }
                            ?: mediaType.declaredFields.firstOrNull {
                                it.isAccessible = true
                                it.type == String::class.java && (it.get(media) as? String)?.contains('/') == true
                            })?.apply { isAccessible = true }?.also { mimeField = it }
                        val mime = mField?.let { runCatching { it.get(media) as? String }.getOrNull() }
                        val activity = runCatching { activityField.get(param.thisObject) as? Activity }.getOrNull()
                            ?: return
                        if (openDefaultGallery(activity, uri, mime)) param.result = true
                    }
                })
            }

            runCatching {
                val viewer = Class.forName("jq.x0", false, loader)
                val activityField = findActivityField(viewer) ?: return@runCatching
                val clickMethod = viewer.declaredMethods.firstOrNull {
                    it.name == "Cc" && it.parameterTypes.size == 7 &&
                        Uri::class.java.isAssignableFrom(it.parameterTypes[1]) &&
                        it.parameterTypes[2] == String::class.java
                } ?: return@runCatching
                XposedBridge.hookMethod(clickMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (failed || !config.defaultGallery) return
                        val uri = param.args[1] as? Uri ?: return
                        val mime = param.args[2] as? String
                        val activity = runCatching { activityField.get(param.thisObject) as? Activity }.getOrNull()
                            ?: return
                        if (openDefaultGallery(activity, uri, mime)) param.result = null
                    }
                })
            }

            runCatching {
                val startForResult = Activity::class.java.getDeclaredMethod(
                    "startActivityForResult",
                    Intent::class.java,
                    Int::class.javaPrimitiveType,
                    Bundle::class.java,
                )
                XposedBridge.hookMethod(startForResult, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (failed || !config.defaultGallery || launchingDefaultGallery.get() == true) return
                        val intent = param.args[0] as? Intent ?: return
                        if (!CameraDefaultGallery.isStockGalleryLaunch(
                                intent.action,
                                intent.`package`,
                                intent.getStringExtra("media-from"),
                            )) return
                        val uri = intent.data ?: return
                        val activity = param.thisObject as? Activity ?: return
                        if (openDefaultGallery(activity, uri, intent.type)) param.result = null
                    }
                })
            }
        }

        private fun submitInternal(host: Any, ratio: Float, finalRatio: Float) {
            val previous = internalSubmit.get()
            internalSubmit.set(true)
            try {
                submit.invoke(host, ratio, finalRatio, true)
            } finally {
                if (previous == null) internalSubmit.remove() else internalSubmit.set(previous)
            }
        }

        private fun clear() { move = null; main.removeCallbacks(timeout) }
        private fun finishWithStockTarget(path: String = VENDOR_PATH) {
            val active = move ?: return
            val host = active.presenter.get()
            clear()
            runCatching {
                if (host != null && allowedForVideoMode(host)) {
                    val current = currentRatio.getFloat(zoomState.get(host))
                    if (!current.isFinite() || current <= 0f) return@runCatching
                    if (!active.allowCrossLens && (region(host, current) != active.region ||
                        !staysOnLens(host, current, active.stockTarget, active.region) ||
                        active.stockFinal > 0f && !staysOnLens(host, current, active.stockFinal, active.region))) {
                        return@runCatching
                    }
                    val previous = input.get()
                    input.remove()
                    try { submitInternal(host, active.stockTarget, active.stockFinal) }
                    finally { input.set(previous) }
                }
            }
                .onSuccess { status(Settings.STATE_READY, path) }
                .onFailure { disable() }
        }
        private fun disable() {
            failed = true
            cropSession = null
            clear()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                restoreStockZoom()
            } else {
                main.post { restoreStockZoom() }
            }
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
