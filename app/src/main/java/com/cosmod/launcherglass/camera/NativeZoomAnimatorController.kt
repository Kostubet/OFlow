package com.cosmod.launcherglass.camera

import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ln

private const val MAX_STOCK_DURATION_MS = 5_000L

/** Interpolator curve strategy for a verified stock zoom ValueAnimator. */
internal sealed class PhotoInterpolatorMode {
    data class LogRatio(val start: Double, val target: Double) : PhotoInterpolatorMode()
    data object DirectBezier : PhotoInterpolatorMode()
    data object Unsupported : PhotoInterpolatorMode()
}

/** Evaluates [PhotoInterpolatorMode] at normalized animator progress [0, 1]. */
internal fun PhotoInterpolatorMode.evaluate(progress: Double): Double = when (this) {
    is PhotoInterpolatorMode.LogRatio -> photoZoomLogFraction(progress, start, target)
    PhotoInterpolatorMode.DirectBezier -> photoZoomEase(progress)
    PhotoInterpolatorMode.Unsupported -> progress.coerceIn(0.0, 1.0)
}

/**
 * Confirms the stock ValueAnimator property contract from its initial animated value
 * and returns the matching Photo-mode interpolation mode, or [PhotoInterpolatorMode.Unsupported].
 */
internal fun resolvePhotoInterpolatorMode(
    initialValue: Any?,
    start: Double,
    target: Double,
): PhotoInterpolatorMode {
    if (!start.isFinite() || !target.isFinite() || start <= 0.0 || target <= 0.0 ||
        abs(target - start) < 0.001
    ) {
        return PhotoInterpolatorMode.Unsupported
    }
    if (initialValue == null) return PhotoInterpolatorMode.DirectBezier
    if (initialValue !is Float || !initialValue.isFinite()) return PhotoInterpolatorMode.Unsupported
    val value = initialValue.toDouble()
    val startTol = maxOf(0.05, start * 0.05)
    if (abs(value - start) <= startTol) return PhotoInterpolatorMode.LogRatio(start, target)
    if (abs(value) <= 1e-4 || abs(value - ln(start)) <= 0.02) {
        return PhotoInterpolatorMode.DirectBezier
    }
    return PhotoInterpolatorMode.Unsupported
}

/** Abstraction over a stock `ValueAnimator` so lifecycle and contract logic stays JVM-testable. */
internal interface ZoomAnimatorHandle<T> {
    val key: Any
    val isStarted: Boolean
    val repeatCount: Int
    val propertyValueCount: Int
    val initialValue: Any?
    var durationMs: Long
    var interpolator: T
    fun attachFinishListener(onFinished: () -> Unit)
    fun detachFinishListener()
}

/**
 * Manages temporary Photo-mode duration/interpolator overrides on a reused stock zoom animator,
 * preserving the stock baseline across rapid retargets and restoring it on every exit path.
 */
internal class NativeZoomAnimatorController<T>(
    private val isOwnInterpolator: (T) -> Boolean,
    private val onRestored: ((Any) -> Unit)? = null,
) {
    private class Entry<T>(
        key: Any,
        var stockDurationMs: Long,
        var stockInterpolator: T,
    ) {
        val keyRef = WeakReference(key)
        var activeHandle: ZoomAnimatorHandle<T>? = null
        var hostRef: WeakReference<Any>? = null
        var active: Boolean = false
    }

    private val entries = mutableListOf<Entry<T>>()

    private fun pruneDeadAndFind(key: Any): Entry<T>? {
        var match: Entry<T>? = null
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val referent = entry.keyRef.get()
            if (referent == null) {
                iterator.remove()
            } else if (referent === key) {
                match = entry
            }
        }
        return match
    }

    fun restoreBeforeStart(handle: ZoomAnimatorHandle<T>) {
        val entry = pruneDeadAndFind(handle.key) ?: return
        if (!entry.active) return
        deactivateAndRestore(entry, handle)
    }

    fun applyAfterStart(
        handle: ZoomAnimatorHandle<T>,
        host: Any,
        start: Double,
        target: Double,
        buildInterpolator: (PhotoInterpolatorMode) -> T,
    ): Boolean {
        if (!handle.isStarted || handle.repeatCount != 0 || handle.propertyValueCount != 1 ||
            handle.durationMs !in 1L..MAX_STOCK_DURATION_MS
        ) {
            return false
        }
        val mode = resolvePhotoInterpolatorMode(handle.initialValue, start, target)
        if (mode == PhotoInterpolatorMode.Unsupported) return false

        var entry = pruneDeadAndFind(handle.key)
        if (entry == null) {
            val currentInterpolator = handle.interpolator
            if (isOwnInterpolator(currentInterpolator)) return false
            entry = Entry(handle.key, handle.durationMs, currentInterpolator)
            entries += entry
        } else if (!entry.active) {
            val currentInterpolator = handle.interpolator
            if (isOwnInterpolator(currentInterpolator)) return false
            entry.stockDurationMs = handle.durationMs
            entry.stockInterpolator = currentInterpolator
        }

        val photoDurationMs = photoZoomDurationMs(start, target)
        val photoInterpolator = buildInterpolator(mode)
        entry.active = true
        entry.activeHandle = handle
        entry.hostRef = WeakReference(host)
        handle.attachFinishListener { onAnimationFinished(handle) }
        handle.durationMs = photoDurationMs
        handle.interpolator = photoInterpolator
        return true
    }

    fun onAnimationFinished(handle: ZoomAnimatorHandle<T>) {
        val entry = pruneDeadAndFind(handle.key) ?: return
        if (!entry.active) return
        val host = entry.hostRef?.get()
        deactivateAndRestore(entry, handle)
        if (host != null) onRestored?.invoke(host)
    }

    fun restoreForHost(host: Any): Boolean =
        restoreMatching { it.hostRef?.get() === host }

    fun restoreAll() {
        restoreMatching { true }
    }

    private fun restoreMatching(predicate: (Entry<T>) -> Boolean): Boolean {
        val pending = mutableListOf<Triple<ZoomAnimatorHandle<T>, Long, T>>()
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val key = entry.keyRef.get()
            if (key == null) {
                iterator.remove()
                continue
            }
            if (entry.active && predicate(entry)) {
                val handle = entry.activeHandle
                val duration = entry.stockDurationMs
                val interp = entry.stockInterpolator
                clearEntryState(entry)
                if (handle != null) pending += Triple(handle, duration, interp)
            }
        }
        for ((handle, duration, interp) in pending) {
            handle.durationMs = duration
            handle.interpolator = interp
            handle.detachFinishListener()
        }
        return pending.isNotEmpty()
    }

    fun hasActiveOverride(): Boolean = entries.any { it.keyRef.get() != null && it.active }

    fun hasActiveOverrideFor(host: Any): Boolean = entries.any {
        it.keyRef.get() != null && it.active && it.hostRef?.get() === host
    }

    private fun deactivateAndRestore(entry: Entry<T>, handle: ZoomAnimatorHandle<T>) {
        val stockDuration = entry.stockDurationMs
        val stockInterpolator = entry.stockInterpolator
        clearEntryState(entry)
        handle.durationMs = stockDuration
        handle.interpolator = stockInterpolator
        handle.detachFinishListener()
    }

    private fun clearEntryState(entry: Entry<T>) {
        entry.active = false
        entry.activeHandle = null
        entry.hostRef = null
    }
}
