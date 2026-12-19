package com.cosmod.launcherglass.util

import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Display
import android.view.SurfaceControl
import java.util.concurrent.Executors

/** Samples only the compositor's wallpaper mirror into a shared hardware buffer. */
internal class WallpaperMirrorCapture private constructor(
    private val layer: SurfaceControl,
    private val crop: Rect,
    private val onFrame: (Bitmap) -> Boolean,
    private val onUnavailable: (WallpaperMirrorCapture) -> Unit,
) : Choreographer.FrameCallback {
    private val choreographer = Choreographer.getInstance()
    private val pacer = WallpaperCadence()
    @Volatile private var busy = false
    private var failures = 0
    private val resolution = MirrorResolution()
    @Volatile private var closed = false
    @Volatile var idle = false
        private set

    fun start() = choreographer.postFrameCallback(this)

    fun setIdleSampling(value: Boolean) {
        if (closed || idle == value) return
        idle = value
        choreographer.removeFrameCallback(this)
        schedule()
    }

    private fun schedule() {
        if (idle) choreographer.postFrameCallbackDelayed(this, IDLE_INTERVAL_MS)
        else choreographer.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (closed) return
        schedule()
        val fps = PerformancePolicy.wallpaperCaptureFps()
        if (busy || !pacer.ready(frameTimeNanos, fps, PerformancePolicy.wallpaperPacingHz)) return

        busy = true
        worker.execute {
            val start = System.nanoTime()
            val highResolution = PerformancePolicy.wallpaperHighResolution
            val captureScale = if (highResolution) resolution.scale else MirrorResolution.REDUCED_SCALE
            val accepted = !closed && runCatching {
                val image = capture(captureScale) ?: return@runCatching false
                if (closed) {
                    image.recycle()
                    return@runCatching false
                }
                // The callback owns this bitmap and either publishes or releases it.
                onFrame(image)
            }.getOrDefault(false)
            if (accepted && highResolution && !idle) {
                resolution.record(System.nanoTime() - start, 1_000_000_000L / fps)
            }
            failures = if (accepted) 0 else failures + 1
            if (!closed && failures >= 6) {
                main.post { if (!closed) onUnavailable(this) }
            } else {
                // Release the worker slot as soon as the buffer is published.
                // A main-thread callback can run after the next vsync and miss it.
                busy = false
            }
        }
    }

    private fun capture(scale: Float): Bitmap? {
        val result = api?.capture?.invoke(null, layer, crop, scale) ?: return null
        val buffer = api?.buffer?.invoke(result) as? HardwareBuffer ?: return null
        return buffer.use { api?.bitmap?.invoke(result) as? Bitmap }
    }

    fun close() {
        if (closed) return
        closed = true
        choreographer.removeFrameCallback(this)
        worker.execute { layer.release() }
    }

    companion object {
        const val IDLE_INTERVAL_MS = 120L
        private class Api {
            val wm = Class.forName("android.view.WindowManagerGlobal")
                .getMethod("getWindowManagerService").invoke(null)
            val mirror = Class.forName("android.view.IWindowManager")
                .getMethod("mirrorWallpaperSurface", Int::class.javaPrimitiveType)
            val capture = Class.forName("android.window.ScreenCaptureInternal")
                .getMethod("captureLayers", SurfaceControl::class.java, Rect::class.java, Float::class.javaPrimitiveType)
            val buffer = capture.returnType.getMethod("getHardwareBuffer")
            val bitmap = capture.returnType.getMethod("asBitmap")
        }

        private val api by lazy { runCatching { Api() }.getOrNull() }
        private val main = Handler.createAsync(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor()

        fun open(
            displayId: Int,
            width: Int,
            height: Int,
            onFrame: (Bitmap) -> Boolean,
            onUnavailable: (WallpaperMirrorCapture) -> Unit,
        ): WallpaperMirrorCapture? {
            if (displayId != Display.DEFAULT_DISPLAY || width <= 0 || height <= 0) return null
            val api = api ?: return null
            val layer = runCatching { api.mirror.invoke(api.wm, displayId) as? SurfaceControl }
                .getOrNull() ?: return null
            if (!layer.isValid) {
                layer.release()
                return null
            }
            return WallpaperMirrorCapture(layer, Rect(0, 0, width, height), onFrame, onUnavailable)
        }
    }
}
