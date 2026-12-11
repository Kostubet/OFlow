package com.cosmod.launcherglass.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Pure-Kotlin lens-boundary and GL preview-crop coordinator for Video mode lens transitions.
 *
 * Dead-zone thresholds mirror CPH2649's hardware [SATSkipBezielPointZoom] config so ascending
 * animations never linger in the outgoing sensor's optical distortion band immediately prior to
 * a physical module handover, while [LensSwitchCropBridge] supplies real-time lock-free GL center
 * cropping across physical lens swaps.
 */
internal object LensSwitchRules {
    private const val WIDE_THRESHOLD = 1.0
    private const val TELE_THRESHOLD = 3.0

    // From /odm/etc/camera/CameraHWConfiguration.config [SATSkipBezielPointZoom]
    private const val UW_SKIP_OVER = 0.93
    private const val WIDE_SKIP_OVER = 2.69
    private const val WIDE_HANDOVER_TARGET = 1.005
    private const val TELE_HANDOVER_TARGET = 3.005

    fun lensIndex(ratio: Double): Int = when {
        ratio < WIDE_THRESHOLD -> 0
        ratio < TELE_THRESHOLD -> 1
        else -> 2
    }

    /**
     * When animating toward a higher physical lens, jumps over the narrow dead zone just below
     * `1.0x` (`0.93..0.999`) or `3.0x` (`2.69..2.999`) so the sensor handover completes cleanly
     * without sluggish optical distortion or double-popping.
     */
    fun applyLensDeadZoneSkip(candidate: Double, start: Double, target: Double): Double {
        if (!candidate.isFinite() || !start.isFinite() || !target.isFinite()) return candidate
        if (target <= start) return candidate
        if (target >= TELE_THRESHOLD && candidate >= WIDE_SKIP_OVER && candidate < TELE_THRESHOLD) {
            return TELE_HANDOVER_TARGET.coerceAtMost(target)
        }
        if (target >= WIDE_THRESHOLD && candidate >= UW_SKIP_OVER && candidate < WIDE_THRESHOLD) {
            return WIDE_HANDOVER_TARGET.coerceAtMost(target)
        }
        return candidate
    }
}

/**
 * Thread-safe, lock-free GL preview center-crop state shared between camera/main threads and the
 * GLSurfaceView render thread inside `scaleEffectProcess` -> `glCanvas.e(sx, sy)`.
 *
 * Compares the desired smooth Photo-mode curve (`desired`) against the latest hardware-delivered
 * ratio (`deliveredRatio`): during ascending lens-switch stalls it crops the outgoing sensor frame
 * smoothly toward the target FOV, and during descending switches it crops the incoming wider
 * sensor frame down to match the outgoing FOV and un-crops back to `1.0f`.
 */
internal class LensSwitchCropBridge {
    @Volatile
    private var active: Boolean = false

    @Volatile
    private var startRatio: Double = 1.0

    @Volatile
    private var targetRatio: Double = 1.0

    @Volatile
    private var deliveredRatio: Double = 1.0

    @Volatile
    private var startMs: Long = -1L

    @Volatile
    private var durationMs: Long = 500L

    @Volatile
    private var smoothScale: Float = 1.0f

    @Volatile
    private var lastGlMs: Long = -1L

    fun reset() {
        active = false
        startRatio = 1.0
        targetRatio = 1.0
        deliveredRatio = 1.0
        startMs = -1L
        durationMs = 500L
        smoothScale = 1.0f
        lastGlMs = -1L
    }

    fun beginTransition(startRatio: Double, targetRatio: Double, durationMs: Long, nowMs: Long) {
        if (!startRatio.isFinite() || !targetRatio.isFinite() ||
            startRatio <= 0.0 || targetRatio <= 0.0 || nowMs <= 0L
        ) return
        if (LensSwitchRules.lensIndex(startRatio) == LensSwitchRules.lensIndex(targetRatio)) return

        val clampedDuration = durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        this.startRatio = startRatio
        this.targetRatio = targetRatio
        this.durationMs = clampedDuration
        val currentDelivered = deliveredRatio
        if (!active || !currentDelivered.isFinite() || currentDelivered <= 0.0) {
            this.deliveredRatio = startRatio
        }
        this.startMs = nowMs
        this.lastGlMs = nowMs
        this.active = true
    }

    fun onDiscreteLensSwitch(fromRatio: Double, toRatio: Double, nowMs: Long) {
        if (!fromRatio.isFinite() || !toRatio.isFinite() || fromRatio <= 0.0 || toRatio <= 0.0) return
        val duration = (photoZoomDurationSeconds(fromRatio, toRatio) * 1000.0).toLong()
        beginTransition(fromRatio, toRatio, duration, nowMs)
    }

    fun onDeliveredRatio(actualRatio: Double, nowMs: Long) {
        if (!actualRatio.isFinite() || actualRatio <= 0.0) return
        deliveredRatio = actualRatio
    }

    fun isActive(nowMs: Long): Boolean {
        if (!active) return false
        val start = startMs
        if (start <= 0L) return false
        return nowMs < start + durationMs + SETTLE_TAIL_MS || smoothScale > 1.001f
    }

    fun currentScale(nowMs: Long): Float {
        if (!active || nowMs <= 0L) {
            val prev = smoothScale
            if (prev <= 1.0005f) {
                smoothScale = 1.0f
                return 1.0f
            }
            val decayed = dampScale(prev, 1.0f, computeDtSeconds(nowMs), rising = false)
            smoothScale = if (decayed <= 1.0015f) 1.0f else decayed
            return smoothScale
        }

        val start = startMs
        if (start <= 0L || nowMs < start) {
            return smoothScale
        }

        val elapsed = nowMs - start
        val dur = durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val dtSec = computeDtSeconds(nowMs)

        val rawScale: Float = if (elapsed >= dur) {
            1.0f
        } else {
            val s = startRatio
            val t = targetRatio
            val d = deliveredRatio
            if (!s.isFinite() || !t.isFinite() || !d.isFinite() || s <= 0.0 || t <= 0.0 || d <= 0.0) {
                1.0f
            } else {
                val progress = elapsed.toDouble() / dur.toDouble()
                val eased = photoZoomEase(progress)
                val desired = exp(ln(s) + (ln(t) - ln(s)) * eased)
                val ratioScale = (desired / d).toFloat()
                if (!ratioScale.isFinite()) {
                    1.0f
                } else if (t > s) {
                    ratioScale.coerceIn(1.0f, MAX_ASCENDING_CROP_SCALE)
                } else {
                    ratioScale.coerceIn(1.0f, MAX_DESCENDING_CROP_SCALE)
                }
            }
        }

        val prev = smoothScale
        val next = dampScale(prev, rawScale, dtSec, rising = rawScale > prev)
        if (elapsed >= dur + SETTLE_TAIL_MS ||
            (elapsed >= dur && abs(next - 1.0f) < 0.0015f)
        ) {
            smoothScale = 1.0f
            active = false
            return 1.0f
        }
        smoothScale = next
        return next
    }

    private fun computeDtSeconds(nowMs: Long): Double {
        val prevMs = lastGlMs
        lastGlMs = nowMs
        if (prevMs <= 0L || nowMs <= prevMs) return DEFAULT_GL_DT_SECONDS
        return ((nowMs - prevMs).toDouble() / 1000.0).coerceIn(0.001, 0.050)
    }

    private fun dampScale(current: Float, target: Float, dtSec: Double, rising: Boolean): Float {
        val tau = if (rising) RISE_TAU_SECONDS else RELAX_TAU_SECONDS
        val alpha = (1.0 - exp(-dtSec / tau)).toFloat().coerceIn(0.05f, 1.0f)
        return (current + (target - current) * alpha).coerceAtLeast(1.0f)
    }

    companion object {
        const val MIN_DURATION_MS = 160L
        const val MAX_DURATION_MS = 900L
        const val SETTLE_TAIL_MS = 260L
        const val MAX_ASCENDING_CROP_SCALE = 1.45f
        const val MAX_DESCENDING_CROP_SCALE = 1.75f
        private const val RISE_TAU_SECONDS = 0.032
        private const val RELAX_TAU_SECONDS = 0.045
        private const val DEFAULT_GL_DT_SECONDS = 0.016
    }
}
