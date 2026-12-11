package com.cosmod.launcherglass.camera

import kotlin.math.abs
import kotlin.math.exp

/** Pure rules for identifying physical camera lens bands. */
internal object LensSwitchRules {
    private const val ULTRAWIDE_UPPER = 0.999
    private const val WIDE_UPPER = 2.999

    /** Maps a zoom ratio onto physical lens index (0 = ultrawide, 1 = wide, 2 = tele). */
    fun lensIndex(ratio: Double): Int = when {
        ratio < ULTRAWIDE_UPPER -> 0
        ratio < WIDE_UPPER -> 1
        else -> 2
    }

    fun crossesLensBoundary(startRatio: Double, targetRatio: Double): Boolean =
        lensIndex(startRatio) != lensIndex(targetRatio)
}

/**
 * Coordinates temporary OpenGL preview/video cropping across physical lens swaps.
 *
 * - In [MODE_ANIMATED], Camera2 zoom frames normally flow every ~16ms without distortion.
 *   GL cropping stays neutral (`1.0f`) unless preview delivery stalls past [STALL_THRESHOLD_MS]
 *   (ascending swap freeze) or physical `CONTROL_ZOOM_RATIO` drops across a wide-lens handover
 *   (`liveRatio < prevRatio * 0.90`).
 * - In [MODE_DISCRETE], a discrete stock lens jump receives a bounded bridge scale that
 *   relaxes smoothly back to `1.0f`.
 */
internal class LensSwitchCropBridge {
    private val lock = Any()

    private var mode = MODE_IDLE
    private var startRatio = 1.0
    private var targetRatio = 1.0
    private var startTimeMs = 0L
    private var durationMs = 1L
    private var lastFrameAtMs = 0L
    private var lastEvaluatedAtMs = 0L
    private var lastLiveRatio = 1.0
    private var settleUntilMs = 0L
    private var ascending = true
    private var currentScale = 1.0
    private var discreteHandoverComplete = false

    fun beginAnimatedMove(startRatio: Double, targetRatio: Double, durationMs: Long, nowMs: Long) {
        synchronized(lock) {
            if (!isValidTransition(startRatio, targetRatio)) {
                resetLocked()
                return
            }
            val wasActive = isActiveLocked(nowMs)
            mode = MODE_ANIMATED
            this.startRatio = startRatio
            this.targetRatio = targetRatio
            this.startTimeMs = nowMs
            this.durationMs = maxOf(1L, durationMs)
            this.lastFrameAtMs = nowMs
            this.lastEvaluatedAtMs = nowMs
            this.lastLiveRatio = if (wasActive && lastLiveRatio > 0.0) lastLiveRatio else startRatio
            this.settleUntilMs = 0L
            this.ascending = targetRatio > startRatio
            if (!wasActive) {
                this.currentScale = 1.0
            }
            this.discreteHandoverComplete = false
        }
    }

    fun onDiscreteLensSwitch(startRatio: Double, targetRatio: Double, durationMs: Long, nowMs: Long) {
        synchronized(lock) {
            if (!isValidTransition(startRatio, targetRatio)) {
                resetLocked()
                return
            }
            mode = MODE_DISCRETE
            this.startRatio = startRatio
            this.targetRatio = targetRatio
            this.startTimeMs = nowMs
            this.durationMs = maxOf(1L, durationMs)
            this.lastFrameAtMs = nowMs
            this.lastEvaluatedAtMs = nowMs
            this.lastLiveRatio = startRatio
            this.ascending = targetRatio > startRatio
            this.discreteHandoverComplete = false
            this.settleUntilMs = nowMs + this.durationMs + SETTLE_TAIL_MS
            this.currentScale = if (!ascending) {
                (startRatio / targetRatio).coerceIn(1.0, MAX_DESCENDING_CROP_SCALE.toDouble())
            } else {
                1.0
            }
        }
    }

    fun onPreviewFrame(liveRatio: Double, nowMs: Long) {
        synchronized(lock) {
            if (mode == MODE_IDLE) return
            stepLocked(nowMs)
            val prevLive = lastLiveRatio
            val validRatio = liveRatio.isFinite() && liveRatio > 0.0
            if (mode == MODE_ANIMATED) {
                if (!ascending && validRatio && prevLive > 0.0 && liveRatio < prevLive * DESCENDING_DROP_FACTOR) {
                    val desired = desiredAnimatedRatio(nowMs)
                    val compensation = (desired / liveRatio).coerceIn(1.0, MAX_DESCENDING_CROP_SCALE.toDouble())
                    currentScale = maxOf(currentScale, compensation)
                    settleUntilMs = maxOf(settleUntilMs, nowMs + SETTLE_TAIL_MS)
                } else if (currentScale > SETTLED_EPSILON) {
                    settleUntilMs = maxOf(settleUntilMs, nowMs + SETTLE_TAIL_MS)
                }
            } else if (mode == MODE_DISCRETE && validRatio) {
                val targetLens = LensSwitchRules.lensIndex(targetRatio)
                if (LensSwitchRules.lensIndex(liveRatio) == targetLens) {
                    discreteHandoverComplete = true
                    settleUntilMs = maxOf(settleUntilMs, nowMs + SETTLE_TAIL_MS)
                }
            }
            if (validRatio) {
                lastLiveRatio = liveRatio
            }
            lastFrameAtMs = maxOf(lastFrameAtMs, nowMs)
        }
    }

    fun currentScale(nowMs: Long): Float {
        synchronized(lock) {
            if (mode == MODE_IDLE) return 1.0f
            stepLocked(nowMs)
            return currentScale.toFloat()
        }
    }

    fun isActive(nowMs: Long): Boolean {
        synchronized(lock) {
            if (mode == MODE_IDLE) return false
            stepLocked(nowMs)
            return isActiveLocked(nowMs)
        }
    }

    fun reset() {
        synchronized(lock) {
            resetLocked()
        }
    }

    private fun isValidTransition(start: Double, target: Double): Boolean {
        if (!start.isFinite() || !target.isFinite() || start <= 0.0 || target <= 0.0) return false
        if (abs(target - start) < 1e-4) return false
        return LensSwitchRules.crossesLensBoundary(start, target)
    }

    private fun isActiveLocked(nowMs: Long): Boolean {
        if (mode == MODE_IDLE) return false
        val endMs = maxOf(startTimeMs + durationMs + SETTLE_TAIL_MS, settleUntilMs)
        if (nowMs >= endMs && currentScale <= SETTLED_EPSILON) {
            resetLocked()
            return false
        }
        return true
    }

    private fun desiredAnimatedRatio(nowMs: Long): Double {
        val elapsed = (nowMs - startTimeMs).coerceAtLeast(0L).toDouble()
        val progress = (elapsed / durationMs.toDouble()).coerceIn(0.0, 1.0)
        val eased = photoZoomEase(progress)
        return startRatio + (targetRatio - startRatio) * eased
    }

    private fun stepLocked(nowMs: Long) {
        val dt = ((nowMs - lastEvaluatedAtMs).coerceAtLeast(0L)) / 1000.0
        lastEvaluatedAtMs = nowMs

        val desiredScale = when (mode) {
            MODE_ANIMATED -> {
                val stalledMs = nowMs - lastFrameAtMs
                if (ascending && nowMs <= startTimeMs + durationMs && stalledMs > STALL_THRESHOLD_MS) {
                    val desired = desiredAnimatedRatio(nowMs)
                    val base = if (lastLiveRatio > 0.0) lastLiveRatio else startRatio
                    (desired / base).coerceIn(1.0, MAX_ASCENDING_STALL_SCALE.toDouble())
                } else {
                    1.0
                }
            }
            MODE_DISCRETE -> {
                if (ascending && !discreteHandoverComplete && nowMs < startTimeMs + DISCRETE_ASCENDING_PEAK_MS) {
                    (targetRatio / startRatio).coerceIn(1.0, MAX_ASCENDING_DISCRETE_SCALE.toDouble())
                } else {
                    1.0
                }
            }
            else -> 1.0
        }

        if (dt > 0.0) {
            val tau = if (desiredScale > currentScale) RISE_TAU_SECONDS else RELAX_TAU_SECONDS
            val alpha = 1.0 - exp(-dt / tau)
            currentScale += (desiredScale - currentScale) * alpha
        } else if (desiredScale > currentScale && mode == MODE_DISCRETE && !ascending) {
            currentScale = desiredScale
        }

        if (abs(currentScale - 1.0) < 0.0005 && desiredScale == 1.0) {
            currentScale = 1.0
        }
        isActiveLocked(nowMs)
    }

    private fun resetLocked() {
        mode = MODE_IDLE
        startRatio = 1.0
        targetRatio = 1.0
        startTimeMs = 0L
        durationMs = 1L
        lastFrameAtMs = 0L
        lastEvaluatedAtMs = 0L
        lastLiveRatio = 1.0
        settleUntilMs = 0L
        ascending = true
        currentScale = 1.0
        discreteHandoverComplete = false
    }

    companion object {
        private const val MODE_IDLE = 0
        private const val MODE_ANIMATED = 1
        private const val MODE_DISCRETE = 2

        const val STALL_THRESHOLD_MS = 38L
        const val MAX_ASCENDING_STALL_SCALE = 1.28f
        const val MAX_DESCENDING_CROP_SCALE = 1.75f
        const val MAX_ASCENDING_DISCRETE_SCALE = 1.55f
        const val SETTLE_TAIL_MS = 280L
        const val RISE_TAU_SECONDS = 0.035
        const val RELAX_TAU_SECONDS = 0.055

        private const val DESCENDING_DROP_FACTOR = 0.90
        private const val DISCRETE_ASCENDING_PEAK_MS = 140L
        private const val SETTLED_EPSILON = 1.003
    }
}
