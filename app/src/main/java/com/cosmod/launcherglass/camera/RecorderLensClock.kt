package com.cosmod.launcherglass.camera

import kotlin.math.abs

/** Reconciles MediaRecorder's relative MP4 timestamps with Camera2 sensor time. */
internal object RecorderLensClock {
    class Capture(val framesUs: LongArray, val switchesUs: List<Long>)

    fun map(capture: Capture, encodedPts: List<Long>): List<Long> {
        val sensor = capture.framesUs
        if (sensor.size < 10 || encodedPts.size < 10 || capture.switchesUs.isEmpty()) return emptyList()
        val anchors = List(minOf(48, encodedPts.size)) { i ->
            encodedPts[(i.toLong() * encodedPts.lastIndex / (minOf(48, encodedPts.size) - 1)).toInt()]
        }
        val starts = HashSet<Long>()
        for (i in 0 until minOf(45, sensor.size)) starts += sensor[i] - encodedPts.first()
        for (i in 1 until minOf(18, encodedPts.size)) starts += sensor.first() - encodedPts[i]
        val scores = HashMap<Long, Double>()
        for (start in starts) {
            val offsets = anchors.mapNotNull { pts ->
                val closest = nearest(sensor, pts + start)
                (closest - pts).takeIf { abs(it - start) <= 1_500L }
            }
            if (offsets.size * 5 < anchors.size * 4) continue
            val base = offsets.sorted()[offsets.size / 2]
            val residuals = anchors.map { pts -> abs(nearest(sensor, pts + base) - (pts + base)) }
            if (residuals.count { it <= 900L } * 10 < anchors.size * 9) continue
            scores[base] = residuals.map { minOf(it, 3_000L).toDouble() }.average()
        }
        val best = scores.minByOrNull { it.value } ?: return emptyList()
        if (best.value > 650.0 || scores.any { (base, score) ->
            abs(base - best.key) > 1_500L && score < best.value + maxOf(24.0, best.value * .18)
        }) return emptyList()

        return capture.switchesUs.mapNotNull { time ->
            val target = time - best.key
            if (target <= encodedPts.first()) return@mapNotNull null
            val found = encodedPts.binarySearch(target - 1_200)
            val index = if (found >= 0) found else -found - 1
            val sample = encodedPts.getOrNull(index) ?: return@mapNotNull null
            val absolute = sample + best.key
            if (sample - target > 40_000L || abs(nearest(sensor, absolute) - absolute) > 1_200L) null else sample
        }.distinct().sorted()
    }

    private fun nearest(values: LongArray, value: Long): Long {
        val result = values.binarySearch(value)
        if (result >= 0) return values[result]
        val index = -result - 1
        if (index == 0) return values.first()
        if (index == values.size) return values.last()
        val before = values[index - 1]
        val after = values[index]
        return if (value - before <= after - value) before else after
    }
}
