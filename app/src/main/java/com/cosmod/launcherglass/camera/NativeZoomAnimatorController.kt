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
        var appliedDurationMs: Long = 0L
        var generation: Long = 0L
        var activeHandle: ZoomAnimatorHandle<T>? = null
        var hostRef: WeakReference<Any>? = null
        var active: Boolean = false
    }

    private class RestoredEntry<T>(
        val handle: ZoomAnimatorHandle<T>,
        val stockDurationMs: Long,
        val stockInterpolator: T,
        val appliedDurationMs: Long,
        val host: Any?,
    )

    private val lock = Any()
    private val entries = mutableListOf<Entry<T>>()

    private fun pruneDeadAndFindLocked(key: Any): Entry<T>? {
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
        val restored = synchronized(lock) {
            val entry = pruneDeadAndFindLocked(handle.key) ?: return@synchronized null
            if (!entry.active) return@synchronized null
            extractRestoredLocked(entry, handle)
        } ?: return
        applyRestoreToHandle(restored)
    }

    /**
     * Applies Photo-mode duration and [mode] interpolator right before a confirmed stock
     * `ValueAnimator.start()` call, without relying on [ZoomAnimatorHandle.isStarted] or
     * [ZoomAnimatorHandle.initialValue] from a previous run.
     */
    fun applyBeforeStart(
        handle: ZoomAnimatorHandle<T>,
        host: Any,
        start: Double,
        target: Double,
        mode: PhotoInterpolatorMode,
        buildInterpolator: (PhotoInterpolatorMode) -> T,
    ): Boolean = applyOverride(
        handle = handle,
        host = host,
        start = start,
        target = target,
        mode = mode,
        restoreActiveOnReject = true,
        buildInterpolator = buildInterpolator,
    )

    fun applyAfterStart(
        handle: ZoomAnimatorHandle<T>,
        host: Any,
        start: Double,
        target: Double,
        buildInterpolator: (PhotoInterpolatorMode) -> T,
    ): Boolean {
        if (!handle.isStarted) return false
        val mode = resolvePhotoInterpolatorMode(handle.initialValue, start, target)
        return applyOverride(
            handle = handle,
            host = host,
            start = start,
            target = target,
            mode = mode,
            restoreActiveOnReject = false,
            buildInterpolator = buildInterpolator,
        )
    }

    fun onAnimationFinished(handle: ZoomAnimatorHandle<T>) {
        finishInternal(handle, expectedGeneration = null)
    }

    fun onAnimationFinished(handle: ZoomAnimatorHandle<T>, generation: Long) {
        finishInternal(handle, expectedGeneration = generation)
    }

    private fun finishInternal(handle: ZoomAnimatorHandle<T>, expectedGeneration: Long?) {
        val restored = synchronized(lock) {
            val entry = pruneDeadAndFindLocked(handle.key) ?: return@synchronized null
            if (!entry.active) return@synchronized null
            if (expectedGeneration != null && entry.generation != expectedGeneration) {
                return@synchronized null
            }
            extractRestoredLocked(entry, handle)
        } ?: return
        applyRestoreToHandle(restored)
        restored.host?.let { onRestored?.invoke(it) }
    }

    fun restoreForHost(host: Any): Boolean =
        restoreMatching { it.hostRef?.get() === host }

    fun restoreAll() {
        restoreMatching { true }
    }

    private fun restoreMatching(predicate: (Entry<T>) -> Boolean): Boolean {
        val pending = synchronized(lock) {
            val list = mutableListOf<RestoredEntry<T>>()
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
                    if (handle != null) {
                        list += extractRestoredLocked(entry, handle)
                    } else {
                        clearEntryStateLocked(entry)
                    }
                }
            }
            list
        }
        for (restored in pending) {
            applyRestoreToHandle(restored)
        }
        return pending.isNotEmpty()
    }

    fun hasActiveOverride(): Boolean = synchronized(lock) {
        entries.any { it.keyRef.get() != null && it.active }
    }

    fun hasActiveOverrideFor(host: Any): Boolean = synchronized(lock) {
        entries.any { it.keyRef.get() != null && it.active && it.hostRef?.get() === host }
    }

    private fun applyOverride(
        handle: ZoomAnimatorHandle<T>,
        host: Any,
        start: Double,
        target: Double,
        mode: PhotoInterpolatorMode,
        restoreActiveOnReject: Boolean,
        buildInterpolator: (PhotoInterpolatorMode) -> T,
    ): Boolean {
        val currentDuration = handle.durationMs
        val currentInterpolator = handle.interpolator
        val contractValid = isValidZoomSpan(start, target) &&
            isSupportedMode(mode) &&
            handle.repeatCount == 0 &&
            handle.propertyValueCount == 1 &&
            currentDuration in 1L..MAX_STOCK_DURATION_MS

        if (!contractValid) {
            if (restoreActiveOnReject) restoreBeforeStart(handle)
            return false
        }

        val photoDurationMs = photoZoomDurationMs(start, target)
        val photoInterpolator = buildInterpolator(mode)

        val runGeneration = synchronized(lock) {
            var entry = pruneDeadAndFindLocked(handle.key)
            if (entry == null) {
                if (isOwnInterpolator(currentInterpolator)) return@synchronized null
                entry = Entry(handle.key, currentDuration, currentInterpolator)
                entries += entry
            } else {
                if (!isOwnInterpolator(currentInterpolator)) {
                    entry.stockDurationMs = currentDuration
                    entry.stockInterpolator = currentInterpolator
                } else if (!entry.active) {
                    return@synchronized null
                } else if (currentDuration != entry.appliedDurationMs) {
                    // Stock updated duration on a reused animator without replacing our interpolator.
                    entry.stockDurationMs = currentDuration
                }
            }
            val nextGeneration = ++entry.generation
            entry.active = true
            entry.activeHandle = handle
            entry.hostRef = WeakReference(host)
            entry.appliedDurationMs = photoDurationMs
            nextGeneration
        } ?: return false

        handle.detachFinishListener()
        handle.attachFinishListener { onAnimationFinished(handle, runGeneration) }
        handle.durationMs = photoDurationMs
        handle.interpolator = photoInterpolator
        return true
    }

    private fun extractRestoredLocked(entry: Entry<T>, handle: ZoomAnimatorHandle<T>): RestoredEntry<T> {
        val restored = RestoredEntry(
            handle = handle,
            stockDurationMs = entry.stockDurationMs,
            stockInterpolator = entry.stockInterpolator,
            appliedDurationMs = entry.appliedDurationMs,
            host = entry.hostRef?.get(),
        )
        clearEntryStateLocked(entry)
        return restored
    }

    private fun applyRestoreToHandle(restored: RestoredEntry<T>) {
        val handle = restored.handle
        val ownInterpolatorActive = isOwnInterpolator(handle.interpolator)
        if (ownInterpolatorActive && handle.durationMs == restored.appliedDurationMs) {
            handle.durationMs = restored.stockDurationMs
        }
        if (ownInterpolatorActive) {
            handle.interpolator = restored.stockInterpolator
        }
        handle.detachFinishListener()
    }

    private fun clearEntryStateLocked(entry: Entry<T>) {
        entry.active = false
        entry.activeHandle = null
        entry.hostRef = null
    }

    private fun isValidZoomSpan(start: Double, target: Double): Boolean =
        start.isFinite() && target.isFinite() && start > 0.0 && target > 0.0 && abs(target - start) >= 0.001

    private fun isSupportedMode(mode: PhotoInterpolatorMode): Boolean = when (mode) {
        is PhotoInterpolatorMode.LogRatio -> isValidZoomSpan(mode.start, mode.target)
        PhotoInterpolatorMode.DirectBezier -> true
        PhotoInterpolatorMode.Unsupported -> false
    }
}
