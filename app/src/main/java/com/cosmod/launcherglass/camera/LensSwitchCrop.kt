package com.cosmod.launcherglass.camera

import kotlin.math.exp
import kotlin.math.ln

/** Nominal rear lens bands, used together with the stock presenter's region checks. */
internal object LensSwitchRules {
    private const val ULTRAWIDE_UPPER = 0.999
    private const val WIDE_UPPER = 2.999

    fun lensIndex(ratio: Double): Int = when {
        ratio < ULTRAWIDE_UPPER -> 0
        ratio < WIDE_UPPER -> 1
        else -> 2
    }

    fun crossesLensBoundary(startRatio: Double, targetRatio: Double): Boolean =
        lensIndex(startRatio) != lensIndex(targetRatio)
}

/** A temporary crop of the new frame after a confirmed physical zoom-out handover. */
internal class LensSwitchCropBridge {
    private val lock = Any()
    private var targetRatio = Double.NaN
    private var watchFromMs = 0L
    private var watchUntilMs = Long.MIN_VALUE
    private var lastFrameAtMs = Long.MIN_VALUE
    private var lastRatio = Double.NaN
    private var lastPhysicalId: String? = null
    private var peakScale = 1.0
    private var cropAtMs = 0L
    private var relaxDurationMs = MIN_RELAX_MS

    fun beginZoomOut(start: Double, target: Double, durationMs: Long, nowMs: Long): Long = synchronized(lock) {
        if (!start.isFinite() || !target.isFinite() || target <= 0.0 || target >= start) {
            watchUntilMs = Long.MIN_VALUE
            targetRatio = Double.NaN
            return@synchronized nowMs + MAX_RELAX_MS
        }
        val activeWindow = nowMs in watchFromMs..watchUntilMs
        val newEndMs = nowMs + durationMs.coerceAtLeast(1L) + WATCH_TAIL_MS
        if (!activeWindow) {
            targetRatio = target
            watchFromMs = nowMs
            watchUntilMs = newEndMs
            lastFrameAtMs = Long.MIN_VALUE
            lastRatio = Double.NaN
            lastPhysicalId = null
        } else if (targetRatio != target) {
            targetRatio = target
            watchUntilMs = maxOf(watchUntilMs, newEndMs)
        }
        watchUntilMs + MAX_RELAX_MS
    }

    fun stopWatching() {
        synchronized(lock) {
            watchUntilMs = Long.MIN_VALUE
            targetRatio = Double.NaN
        }
    }

    fun isWatching(nowMs: Long): Boolean = synchronized(lock) {
        nowMs in watchFromMs..watchUntilMs
    }

    fun onPreviewFrame(
        ratio: Double,
        physicalId: String?,
        nowMs: Long,
        commandedRatio: Double = Double.NaN,
    ) {
        synchronized(lock) {
            if (nowMs !in watchFromMs..watchUntilMs || nowMs <= lastFrameAtMs) return
            if (physicalId.isNullOrEmpty() || !ratio.isFinite() || ratio <= 0.0) {
                lastPhysicalId = null
                lastFrameAtMs = nowMs
                return
            }
            val unexpectedDrop = if (commandedRatio.isFinite() && commandedRatio > 0.0) {
                ratio < commandedRatio * DROP_FACTOR
            } else {
                true
            }
            val previousId = lastPhysicalId
            if (previousId != null && previousId != physicalId &&
                ratio < lastRatio * DROP_FACTOR && unexpectedDrop) {
                val previousVisibleRatio = lastRatio * scaleAtLocked(nowMs)
                peakScale = (previousVisibleRatio / ratio).coerceIn(1.0, MAX_CROP_SCALE)
                relaxDurationMs = photoZoomDurationMs(peakScale, 1.0).coerceIn(MIN_RELAX_MS, MAX_RELAX_MS)
                cropAtMs = nowMs
            }
            lastPhysicalId = physicalId
            lastRatio = ratio
            lastFrameAtMs = nowMs
        }
    }

    fun currentScale(nowMs: Long): Float = synchronized(lock) { scaleAtLocked(nowMs).toFloat() }

    private fun scaleAtLocked(nowMs: Long): Double {
        val elapsedMs = (nowMs - cropAtMs).coerceAtLeast(0L)
        if (peakScale <= 1.0 || elapsedMs >= relaxDurationMs) return 1.0
        val eased = photoZoomEase(elapsedMs.toDouble() / relaxDurationMs)
        return exp(ln(peakScale) * (1.0 - eased))
    }

    private companion object {
        const val DROP_FACTOR = 0.92
        const val MAX_CROP_SCALE = 3.0
        const val WATCH_TAIL_MS = 280L
        const val MIN_RELAX_MS = 260L
        const val MAX_RELAX_MS = 460L
    }
}
