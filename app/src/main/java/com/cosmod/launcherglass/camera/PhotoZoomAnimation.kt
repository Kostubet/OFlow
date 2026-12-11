package com.cosmod.launcherglass.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

internal const val PHOTO_ZOOM_BEZIER_X1 = 0.18f
internal const val PHOTO_ZOOM_BEZIER_Y1 = 0.0f
internal const val PHOTO_ZOOM_BEZIER_X2 = 0.06f
internal const val PHOTO_ZOOM_BEZIER_Y2 = 1.0f

private const val DEFAULT_DURATION_SECONDS = 0.500
private const val SHORT_DURATION_SECONDS = 0.280
private const val LONG_DURATION_SECONDS = 0.720
private const val MAX_FRAME_DT_SECONDS = 0.040
private const val BEZIER_X1 = 0.18
private const val BEZIER_Y1 = 0.0
private const val BEZIER_X2 = 0.06
private const val BEZIER_Y2 = 1.0

private fun cubicBezierCoord(u: Double, p1: Double, p2: Double): Double {
    val inv = 1.0 - u
    return 3.0 * inv * inv * u * p1 + 3.0 * inv * u * u * p2 + u * u * u
}

private fun cubicBezierSlope(u: Double, p1: Double, p2: Double): Double {
    val inv = 1.0 - u
    return 3.0 * inv * inv * p1 + 6.0 * inv * u * (p2 - p1) + 3.0 * u * u * (1.0 - p2)
}

/**
 * Evaluates OplusCamera hardware Photo-mode `[ZoomDivisionCurveCfg_Default]` curve
 * (`cubic-bezier(0.18, 0.0, 0.06, 1.0)`): inertial ease-in launch, optical burst, cushioned settle.
 */
internal fun photoZoomEase(progress: Double): Double {
    if (!progress.isFinite() || progress <= 0.0) return 0.0
    if (progress >= 1.0) return 1.0

    var lo = 0.0
    var hi = 1.0
    var u = progress
    for (i in 0 until 6) {
        val x = cubicBezierCoord(u, BEZIER_X1, BEZIER_X2)
        val err = x - progress
        if (abs(err) < 1e-7) {
            return cubicBezierCoord(u, BEZIER_Y1, BEZIER_Y2).coerceIn(0.0, 1.0)
        }
        if (err < 0.0) lo = u else hi = u
        val slope = cubicBezierSlope(u, BEZIER_X1, BEZIER_X2)
        if (abs(slope) > 1e-6) {
            val next = u - err / slope
            u = if (next > lo && next < hi) next else 0.5 * (lo + hi)
        } else {
            u = 0.5 * (lo + hi)
        }
    }
    for (i in 0 until 24) {
        val x = cubicBezierCoord(u, BEZIER_X1, BEZIER_X2)
        if (abs(x - progress) < 1e-7) break
        if (x < progress) lo = u else hi = u
        u = 0.5 * (lo + hi)
    }
    return cubicBezierCoord(u, BEZIER_Y1, BEZIER_Y2).coerceIn(0.0, 1.0)
}

/**
 * Maps log-ratio zoom step span to stock Photo-mode transition duration
 * (`[ZoomDivisionCurveCfg_Default]` at `standardFps = 30`: 7 / 15 / 15 / 18 frames).
 */
internal fun photoZoomDurationSeconds(start: Double, target: Double): Double {
    if (!start.isFinite() || !target.isFinite() || start <= 0.0 || target <= 0.0) {
        return DEFAULT_DURATION_SECONDS
    }
    val span = abs(ln(target / start))
    return when {
        span <= 0.20 -> SHORT_DURATION_SECONDS
        span < 0.48 -> SHORT_DURATION_SECONDS +
            (DEFAULT_DURATION_SECONDS - SHORT_DURATION_SECONDS) * ((span - 0.20) / (0.48 - 0.20))
        span <= 1.20 -> DEFAULT_DURATION_SECONDS
        span < 2.35 -> DEFAULT_DURATION_SECONDS +
            (LONG_DURATION_SECONDS - DEFAULT_DURATION_SECONDS) * ((span - 1.20) / (2.35 - 1.20))
        else -> LONG_DURATION_SECONDS
    }
}

/**
 * Returns stock Photo-mode transition duration in milliseconds for the given zoom span.
 */
internal fun photoZoomDurationMs(start: Double, target: Double): Long =
    (photoZoomDurationSeconds(start, target) * 1000.0).roundToLong().coerceAtLeast(1L)

/**
 * Converts a normalized [0, 1] linear-animator progress value into a linear-ratio fraction
 * whose resulting zoom `start + (target - start) * fraction` follows [photoZoomEase] in
 * log-ratio space (`exp(ln(start) + (ln(target) - ln(start)) * photoZoomEase(progress))`).
 */
internal fun photoZoomLogFraction(progress: Double, start: Double, target: Double): Double {
    val eased = photoZoomEase(progress)
    if (eased <= 0.0) return 0.0
    if (eased >= 1.0) return 1.0
    if (!start.isFinite() || !target.isFinite() || start <= 0.0 || target <= 0.0) return eased
    val delta = target - start
    if (abs(delta) < 1e-9) return eased
    val ratio = exp(ln(start) + (ln(target) - ln(start)) * eased)
    return ((ratio - start) / delta).coerceIn(0.0, 1.0)
}

/**
 * Replicates stock OplusCamera Photo-mode zoom physics (`[ZoomDivisionCurveCfg_Default]` Bezier +
 * adaptive step duration) in log-ratio space for zoom changes within one lens in Video mode.
 */
internal class PhotoZoomAnimation(initial: Double) {
    init {
        require(initial.isFinite() && initial > 0.0)
    }

    private var startLog = ln(initial)
    private var targetLog = startLog
    private var currentLog = startLog
    private var lastTime = Double.NaN
    private var progressTime = 0.0
    private var durationSeconds = DEFAULT_DURATION_SECONDS
    var active: Boolean = false
        private set

    val ratio: Double
        get() = exp(currentLog)

    val targetRatio: Double
        get() = exp(targetLog)

    fun aim(target: Double, nowSeconds: Double) {
        if (!target.isFinite() || target <= 0.0 || !nowSeconds.isFinite()) return
        val nextLog = ln(target)
        if (abs(nextLog - currentLog) < 1e-6) {
            currentLog = nextLog
            startLog = nextLog
            targetLog = nextLog
            lastTime = nowSeconds
            progressTime = 0.0
            active = false
            return
        }
        durationSeconds = photoZoomDurationSeconds(ratio, target)
        startLog = currentLog
        targetLog = nextLog
        lastTime = nowSeconds
        progressTime = 0.0
        active = true
    }

    fun step(nowSeconds: Double): Double {
        if (!active || !nowSeconds.isFinite()) return ratio
        if (!lastTime.isFinite()) {
            lastTime = nowSeconds
            return ratio
        }
        val rawDt = nowSeconds - lastTime
        lastTime = nowSeconds
        if (!rawDt.isFinite() || rawDt <= 0.0) return ratio
        // A delayed preview frame should not consume the remaining Bezier ease-out.
        progressTime += rawDt.coerceAtMost(MAX_FRAME_DT_SECONDS)
        if (progressTime >= durationSeconds) {
            currentLog = targetLog
            active = false
            return targetRatio
        }
        val eased = photoZoomEase(progressTime / durationSeconds)
        currentLog = startLog + (targetLog - startLog) * eased
        return ratio
    }
}
