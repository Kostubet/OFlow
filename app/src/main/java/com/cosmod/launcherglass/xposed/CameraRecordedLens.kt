package com.cosmod.launcherglass.xposed

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CaptureResult
import android.media.MediaCodec
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.cosmod.launcherglass.camera.CameraZoomSettings
import com.cosmod.launcherglass.camera.RecordedLensProcessor
import com.cosmod.launcherglass.camera.RecordedLensTimeline
import com.cosmod.launcherglass.camera.RecorderLensClock
import com.cosmod.launcherglass.ui.SettingsProvider
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.util.WeakHashMap

/** Separate from the preview and zoom hooks. Installed for the verified OPPO recorder contract. */
internal object CameraRecordedLens {
    private const val TAG = "OFlowRecordedLens"

    fun install(loader: ClassLoader) {
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        XposedBridge.hookMethod(attach, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val app = param.thisObject as Application
                if (app.packageName != CameraZoomSettings.PACKAGE) return
                val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName
                if (version != "7.006.317") return
                runCatching { Binding(app, loader).install() }
                    .onFailure { Log.w(TAG, "Recorded lens hooks unavailable", it) }
            }
        })
    }

    private data class Recording(val recorder: Any, val codec: Any?, val saver: Any, val uri: Uri) {
        val timeline = RecordedLensTimeline(platformRecorder = codec == null)
    }

    private data class Pending(val uri: Uri, val seams: List<Long>, val recorder: RecorderLensClock.Capture?)

    private class Binding(private val app: Application, private val loader: ClassLoader) {
        private fun type(name: String) = Class.forName(name, false, loader)
        private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }
        private fun Class<*>.method(name: String, vararg args: Class<*>): Method =
            getDeclaredMethod(name, *args).apply { isAccessible = true }

        private val recorder = type("on.n0")
        private val codec = type("on.k")
        private val processor = type("on.f0")
        private val nativeMode = type("pn.t0")
        private val saver = type("pn.y0")
        // zm.e case 5 dispatches commonVideo's recorder start on the camera's recording thread.
        private val startTask = type("zm.e")
        private val taskCase = startTask.field("a")
        private val taskOwner = startTask.field("b")
        private val processorRecorder = processor.field("h")
        private val processorMode = processor.field("Z")
        private val modeName = type("com.oplus.camera.module.BaseMode").field("J0")
        private val front = nativeMode.getMethod("isFrontCamera")
        private val modeSaver = nativeMode.field("N3")
        private val uri = saver.field("d")
        private val mediaValues = saver.field("e")
        private val resolveFile = saver.method("e")
        private val recorderCodec = recorder.field("o")
        private val recorderType = recorder.field("v")
        private val videoTrack = codec.field("x")
        private val basePts = codec.field("Q0")
        private val writtenPts = codec.field("u1")
        private val start = recorder.method("C")
        private val stop = recorder.method("D", Boolean::class.javaPrimitiveType!!)
        private val pause = recorder.method("e", Boolean::class.javaPrimitiveType!!)
        private val write = codec.method("M", Int::class.javaPrimitiveType!!, ByteBuffer::class.java,
            MediaCodec.BufferInfo::class.java, Boolean::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)
        private val save = saver.method("b", type("oq.h\$d"), Boolean::class.javaPrimitiveType!!, String::class.java,
            Long::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!)
        private val presenter = type("fm.g0")
        private val preview = presenter.declaredMethods.single { it.name == "processPreviewData" && it.parameterCount == 1 }
        private val event = preview.parameterTypes[0]
        private val stage = event.field("a")
        private val result = event.method("a")
        private val readResult = type("pb.w").method("a", CaptureResult.Key::class.java, result.returnType)

        private val startScope = ThreadLocal<Any>()
        private val pending = WeakHashMap<Any, Pending>()
        @Volatile private var active: Recording? = null

        fun install() {
            check(start.returnType == Boolean::class.javaPrimitiveType && stop.returnType == start.returnType)
            check(resolveFile.returnType == File::class.java && uri.type == Uri::class.java)
            val hooks = ArrayList<XC_MethodHook.Unhook>()
            try {
                hooks += XposedBridge.hookMethod(startTask.method("run"), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            if (taskCase.getInt(param.thisObject) != 5) return
                            val owner = taskOwner.get(param.thisObject) ?: return
                            if (!processor.isInstance(owner)) return
                            startScope.set(owner)
                            param.setObjectExtra("oflowRecordedLensStart", true)
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.getObjectExtra("oflowRecordedLensStart") == true) startScope.remove()
                    }
                })
                hooks += XposedBridge.hookMethod(start, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val owner = startScope.get() ?: return
                        runCatching {
                            if (processorRecorder.get(owner) !== param.thisObject) return
                            active = null
                            val mode = processorMode.get(owner) ?: return
                            if (modeName.get(mode) != "commonVideo" || front.invoke(mode) != false) return
                            val backend = recorderType.getInt(param.thisObject)
                            if (backend !in setOf(1, 2, 4)) return
                            if (!enabled()) return
                            val currentSaver = modeSaver.get(mode) ?: return
                            val destination = uri.get(currentSaver) as? Uri ?: return
                            if (destination.authority != MediaStore.AUTHORITY) return
                            val encoder = if (backend == 1) null else recorderCodec.get(param.thisObject) ?: return
                            synchronized(pending) { pending.remove(currentSaver) }
                            active = Recording(param.thisObject, encoder, currentSaver, destination)
                        }.onFailure { failed("start", it) }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (active?.recorder === param.thisObject && (param.hasThrowable() || param.result != true)) {
                            active = null
                        }
                    }
                })
                hooks += XposedBridge.hookMethod(preview, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val current = active ?: return
                        if (param.hasThrowable()) return
                        runCatching {
                            val data = param.args[0] ?: return
                            if (stage.getInt(data) != 1) return
                            val capture = result.invoke(data) ?: return
                            val id = readResult.invoke(null, CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID, capture) as? String
                            val time = readResult.invoke(null, CaptureResult.SENSOR_TIMESTAMP, capture) as? Long ?: return
                            current.timeline.capture(id, time)
                        }.onFailure {
                            current.timeline.invalidate()
                            failed("capture", it)
                        }
                    }
                })
                hooks += XposedBridge.hookMethod(write, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val current = active ?: return
                        if (param.thisObject !== current.codec || param.hasThrowable()) return
                        runCatching {
                            if (param.args[0] != videoTrack.getInt(current.codec)) return
                            val sample = param.args[2] as MediaCodec.BufferInfo
                            if (sample.size <= 0 || sample.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
                            val base = basePts.getLong(current.codec)
                            if (base >= 0 && sample.presentationTimeUs - base == writtenPts.getLong(current.codec)) {
                                current.timeline.packet(sample.presentationTimeUs, base)
                            }
                        }.onFailure {
                            current.timeline.invalidate()
                            failed("timestamp", it)
                        }
                    }
                })
                hooks += XposedBridge.hookMethod(pause, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        active?.takeIf { it.recorder === param.thisObject }?.timeline?.invalidate()
                    }
                })
                hooks += XposedBridge.hookMethod(stop, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val current = active?.takeIf { it.recorder === param.thisObject } ?: return
                        active = null
                        if (param.hasThrowable() || param.result != true) return
                        val seams = current.timeline.snapshot()
                        val recorder = current.timeline.recorderSnapshot()
                        if (seams.isEmpty() && recorder == null) return
                        synchronized(pending) { pending[current.saver] = Pending(current.uri, seams, recorder) }
                    }
                })
                hooks += XposedBridge.hookMethod(save, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val job = synchronized(pending) { pending.remove(param.thisObject) } ?: return
                        if (Looper.getMainLooper() == Looper.myLooper()) return
                        runCatching {
                            if (uri.get(param.thisObject) != job.uri || !enabled()) return
                            val values = mediaValues.get(param.thisObject) as? ContentValues ?: return
                            if (values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) != 1) return
                            val file = (resolveFile.invoke(param.thisObject) as? File)?.canonicalFile ?: return
                            if (!file.name.endsWith(".mp4", ignoreCase = true) || !file.isFile) return
                            val startMs = SystemClock.elapsedRealtime()
                            val outcome = RecordedLensProcessor.process(file, job.seams, job.recorder)
                            Log.i(TAG, "Applied ${outcome.applied}/${outcome.matched} changes in ${SystemClock.elapsedRealtime() - startMs} ms")
                        }.onFailure { failed("save", it) }
                    }
                })
            } catch (error: Throwable) {
                hooks.forEach { it.unhook() }
                throw error
            }
        }

        private fun enabled(): Boolean = app.contentResolver
            .call(SettingsProvider.CONTENT_URI, CameraZoomSettings.READ, null, null)
            ?.getBoolean(CameraZoomSettings.VIDEO_LENS_SMOOTHING) == true

        private fun failed(step: String, error: Throwable) {
            Log.w(TAG, "Recorded lens ${step} skipped: ${error.javaClass.simpleName}")
        }
    }
}
