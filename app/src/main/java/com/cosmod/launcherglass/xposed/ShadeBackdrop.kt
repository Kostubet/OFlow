package com.cosmod.launcherglass.xposed

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Display
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.PerformancePolicy
import com.cosmod.launcherglass.util.ShadeGlassRenderer.Frame
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor

/** Main-thread lifecycle, one shared frame and one compositor request in flight. */
internal class ShadeBackdrop(context: Context, private val onHidden: (View) -> Unit,
    private val onIdle: () -> Unit, private val onFailure: (Throwable) -> Unit) {
    private class Reader(val visible: (View) -> Boolean, val controlTrack: Boolean) {
        val bounds = RectF()
        var padding = 0
        var retainOnMiss = false
    }

    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it,"CPI-ShadeBackdrop") } }
    private val readers = WeakHashMap<View,Reader>()
    private val visibleRect = Rect()
    private val metrics = DisplayMetrics()
    private val tick = Runnable { runCatching(::sample).onFailure(onFailure) }
    private val choreoTick = Choreographer.FrameCallback { runCatching(::sample).onFailure(onFailure) }
    private var frame: Frame? = null
    private var stale = false
    private var rotation = -1
    private var epoch = 0
    private var queued = false
    private var busy = false
    private var retryAt = 0L
    private var movingUntil = 0L
    private val clock = SampleFrameClock()
    private var captures = 0
    private var consecutiveFailures = 0

    fun diagnostics() = "frames=$captures, readers=${readers.size}, busy=$busy, misses=$consecutiveFailures"

    private fun bandEdge(edge: Int, limit: Int, upper: Boolean): Int {
        val band = (limit / 8).coerceAtLeast(1)
        return minOf(limit, (edge.coerceIn(0, limit) + if (upper) band - 1 else 0) / band * band)
    }

    fun frameFor(view: View, bounds: RectF, padding: Int, visible: (View) -> Boolean, controlTrack: Boolean,
        retainOnMiss: Boolean = false): Frame? {
        val display = view.display ?: return null
        if (display.displayId != Display.DEFAULT_DISPLAY) return null
        val reader = readers[view]?.takeIf { it.visible === visible && it.controlTrack == controlTrack }
            ?: Reader(visible, controlTrack).also { readers[view] = it }
        if (reader.bounds != bounds || frame != null) {
            movingUntil = SystemClock.uptimeMillis() + 220L
        }
        reader.padding = padding
        reader.retainOnMiss = retainOnMiss
        reader.bounds.set(bounds)
        schedule()
        return frame?.takeIf { rotation == display.rotation && (!stale || retainOnMiss) }
    }

    // Only the copied underlay changes cadence. Native panel motion remains display-paced.
    private fun captureFps(now: Long) = PerformancePolicy.panelCaptureFps(now < movingUntil)

    fun clear() {
        epoch++
        main.removeCallbacks(tick)
        Choreographer.getInstance().removeFrameCallback(choreoTick)
        queued = false
        val notify = if (frame != null) readers.keys.weakSnapshot() else emptyList()
        readers.clear()
        frame = null
        stale = false
        rotation = -1
        retryAt = 0L
        movingUntil = 0L
        clock.reset()
        consecutiveFailures = 0
        onIdle()
        notify.forEach(onHidden)
    }

    private fun schedule() {
        if (queued || busy || readers.isEmpty()) return
        queued = true
        val now = SystemClock.uptimeMillis()
        val remaining = clock.remainingNs(System.nanoTime(), captureFps(now))
        val delay = (remaining + 999_999L) / 1_000_000L
        if (delay <= 16L && now >= retryAt) {
            Choreographer.getInstance().postFrameCallback(choreoTick)
        } else {
            main.postAtTime(tick, maxOf(now + delay, retryAt))
        }
    }

    private fun isVisible(view: View): Boolean {
        if (!view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE ||
            !view.getGlobalVisibleRect(visibleRect) || visibleRect.isEmpty) return false
        var current: View? = view
        while (current != null) {
            if (current.alpha < .025f) return false
            current = current.parent as? View
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun sample() {
        queued = false
        if (power?.isInteractive != true || keyguard?.isKeyguardLocked != false) {
            clear()
            return
        }
        val entries = readers.entries.iterator()
        while (entries.hasNext()) {
            val (view, reader) = entries.next()
            if (!isVisible(view) || !reader.visible(view)) {
                entries.remove()
                if (frame != null) onHidden(view)
            }
        }
        if (readers.isEmpty()) {
            clear()
            return
        }
        val now = SystemClock.uptimeMillis()
        val fps = captureFps(now)
        if (clock.remainingNs(System.nanoTime(), fps) > 0L) {
            schedule()
            return
        }
        val first = readers.keys.firstOrNull() ?: return
        val display = first.display ?: return
        display.getRealMetrics(metrics)
        val requestedRotation = display.rotation
        val area = Rect(0,0,metrics.widthPixels,metrics.heightPixels)
        if (area.isEmpty) return
        // Keep a blur/refraction margin around all live readers, then snap the
        // crop to stable bands so small animation steps reuse capture arguments.
        val displayWidth = area.right
        val displayHeight = area.bottom
        var left = displayWidth
        var right = 0
        var top = displayHeight
        var bottom = 0
        for (reader in readers.values) {
            left = minOf(left,floor(reader.bounds.left).toInt()-reader.padding)
            right = maxOf(right,ceil(reader.bounds.right).toInt()+reader.padding)
            top = minOf(top,floor(reader.bounds.top).toInt()-reader.padding)
            bottom = maxOf(bottom,ceil(reader.bounds.bottom).toInt()+reader.padding)
        }
        area.left = bandEdge(left,displayWidth,upper=false)
        area.right = bandEdge(right,displayWidth,upper=true)
        area.top = bandEdge(top,displayHeight,upper=false)
        area.bottom = bandEdge(bottom,displayHeight,upper=true)
        if (area.isEmpty) return
        val scale=minOf(1f,PerformancePolicy.alertWidth.toFloat()/displayWidth)
        val layers = AlertBackdrop.excludedSurfaces()
        if (layers.isEmpty()) {
            // A capture without exclusions would feed back into the material.
            retryAt = SystemClock.uptimeMillis() + 80L
            schedule()
            return
        }
        val token = epoch
        clock.record(System.nanoTime(), fps)
        busy = true
        worker.execute {
            val result = runCatching { AlertBackdrop.capture(area,scale,layers) }
            main.post {
                busy = false
                if (token == epoch) {
                    val iterator = readers.keys.iterator()
                    while (iterator.hasNext()) {
                        val view = iterator.next()
                        if (!view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE) {
                            iterator.remove()
                        }
                    }
                    if (readers.isEmpty()) {
                        result.getOrNull()?.recycle()
                        clear()
                        return@post
                    }
                    val image = result.getOrElse {
                        if (++consecutiveFailures >= 5) {
                            onFailure(it)
                        } else {
                            retryAt = SystemClock.uptimeMillis() + (80L shl (consecutiveFailures-1))
                            if (frame != null && !stale) {
                                stale = true
                                for ((view, reader) in readers) {
                                    if (!reader.retainOnMiss) onHidden(view)
                                }
                            }
                            GlassLogger.limited("ShadeGlass","transient-backdrop") { "Backdrop unavailable: ${it.javaClass.simpleName}" }
                            schedule()
                        }
                        return@post
                    }
                    consecutiveFailures = 0
                    frame = Frame(image,area)
                    stale = false
                    rotation = requestedRotation
                    captures++
                    retryAt = 0L
                    for (view in readers.keys) view.invalidate()
                } else result.getOrNull()?.recycle()
                schedule()
            }
        }
    }
}
