package com.cosmod.launcherglass.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object RecordedLensAlignment {
    class Frame(val width: Int, val height: Int, val luma: ByteArray) {
        init {
            require(width > 24 && height > 24 && luma.size == width * height)
        }

        fun at(x: Int, y: Int) = luma[y * width + x].toInt() and 255
    }

    data class Transform(val scale: Double, val x: Double, val y: Double) {
        fun at(strength: Double) =
            Transform(1 + (scale - 1) * strength, x * strength, y * strength)

        fun crop(width: Int, height: Int): Double =
            1.0 / (scale - max(abs(x) * 2 / width, abs(y) * 2 / height))

        fun after(inner: Transform) =
            Transform(scale * inner.scale, scale * inner.x + x, scale * inner.y + y)

        fun inverse() = Transform(1 / scale, -x / scale, -y / scale)

        companion object {
            val IDENTITY = Transform(1.0, 0.0, 0.0)
        }
    }

    data class Seam(val delayFrames: Int, val warp: Transform)

    private data class Point(val x: Int, val y: Int, val patch: IntArray)
    private data class Match(val x: Double, val y: Double, val dx: Double, val dy: Double)
    private data class Motion(val index: Int, val warp: Transform)
    private data class Sample(val x: Double, val y: Double, val value: Int)
    private data class Search(val warp: Transform, val score: Double)
    private data class Trial(val scale: Double, val offsets: IntArray, val bit: Int)
    private val trials = run {
        val groups = ArrayList<List<Int>>()
        doubleArrayOf(.83, .90, .96, 1.0, 1.04, 1.11, 1.20).map { scale ->
            val offsets = List(5) { (2 * (it - 2) * scale).roundToInt() }
            if (offsets !in groups) groups += offsets
            Trial(scale, offsets.toIntArray(), 1 shl groups.indexOf(offsets))
        }
    }
    private const val PATCH_COUNT = 25
    private const val INLIER_DISTANCE = 1.8
    const val MAX_CROP = 1.10

    /**
     * The middle pair crosses a sensor change. The remaining pairs estimate the
     * scene motion, including the zoom, on each side of the change.
     */
    fun correction(before: List<Frame>, after: List<Frame>): Transform? =
        correction(before, after, fit(before.lastOrNull(), after.firstOrNull()), allowBridge = true)

    fun seam(before: List<Frame>, after: List<Frame>): Seam? {
        val direct = fit(before.lastOrNull(), after.firstOrNull())
        if (direct != null) {
            return correction(before, after.take(4), direct, allowBridge = false)?.let { Seam(0, it) }
        }
        // The HAL may still be blending or refocusing around the first frame.
        // Evaluate at most two subsequent frames inside this confirmed switch.
        for (delay in 1..minOf(2, after.size - 3)) {
            val pair = fit(after[delay - 1], after[delay]) ?: continue
            val tail = after.subList(delay, minOf(after.size, delay + 4))
            val head = (before.takeLast(3) + after.take(delay)).takeLast(4)
            correction(head, tail, pair, allowBridge = false)?.let { return Seam(delay, it) }
        }
        return correction(before, after.take(4), null, allowBridge = true)?.let { Seam(0, it) }
    }

    private fun correction(
        before: List<Frame>, after: List<Frame>, direct: Transform?, allowBridge: Boolean,
    ): Transform? {
        if (before.size < 3 || after.size < 3) return null
        val first = before.last()
        val pre = before.zipWithNext(::fit).mapIndexedNotNull { i, warp -> warp?.let { Motion(i - before.lastIndex, it) } }
        val post = after.zipWithNext(::fit).mapIndexedNotNull { i, warp -> warp?.let { Motion(i + 1, it) } }
        if (pre.size + post.size < 4 || pre.isEmpty() || post.isEmpty()) return null
        val motion = pre + post
        fun trend(value: (Transform) -> Double): Pair<Double, Double> {
            val slopes = motion.flatMapIndexed { i, a ->
                motion.drop(i + 1).map { b -> (value(b.warp) - value(a.warp)) / (b.index - a.index) }
            }
            val slope = median(slopes)
            return median(motion.map { value(it.warp) - slope * it.index }) to slope
        }
        val (logScale, zoomTrend) = trend { ln(it.scale) }
        val (x, xTrend) = trend { it.x }
        val (y, yTrend) = trend { it.y }
        val expected = Transform(exp(logScale), x, y)
        fun predict(index: Int) = Transform(exp(logScale + zoomTrend * index), x + xTrend * index, y + yTrend * index)
        val step = direct ?: (if (allowBridge) bridge(before, after, pre, post, ::predict) else null) ?: return null
        val result = expected.after(step.inverse())
        val observedNoise = median(motion.map {
            val expectedX = x + xTrend * it.index
            val expectedY = y + yTrend * it.index
            val expectedLogScale = logScale + zoomTrend * it.index
            hypot(it.warp.x - expectedX, it.warp.y - expectedY) +
                abs(ln(it.warp.scale) - expectedLogScale) * first.height / 2
        })
        val jump = hypot(result.x, result.y) + abs(result.scale - 1.0) * first.height / 2
        if (jump < max(.85, observedNoise * 1.9) || abs(result.scale - 1.0) > .16 ||
            abs(result.x) > .075 * first.width || abs(result.y) > .075 * first.height) return null
        return limitCrop(result, first.width, first.height)
    }

    private fun bridge(
        before: List<Frame>, after: List<Frame>, pre: List<Motion>, post: List<Motion>,
        predict: (Int) -> Transform,
    ): Transform? {
        val width = before.last().width
        val height = before.last().height
        fun steps(motion: List<Motion>, range: IntRange): Transform =
            range.fold(Transform.IDENTITY) { warp, index ->
                (motion.firstOrNull { it.index == index }?.warp ?: predict(index)).after(warp)
            }
        val hypotheses = ArrayList<Transform>(6)
        // The sensor's first frame may be blurred or blended by the camera.
        // Reconstruct the step at its timestamp from multiple longer matches.
        for ((back, ahead) in listOf(1 to 1, 0 to 2, 2 to 0, 1 to 2, 2 to 1, 0 to 0)) {
            // Reverse the lookup when useful so the narrower shot supplies features
            // that are actually present in both frames.
            val older = before[before.lastIndex - back]
            val newer = after[ahead]
            val expectedScale = predict(0).scale
            val cross = if (expectedScale < 1) fit(older, newer, wideSearch = true)
                else fit(newer, older, wideSearch = true)?.inverse()
            if (cross == null) continue
            val left = steps(pre, -back until 0)
            val right = steps(post, 1..ahead)
            val atSeam = right.inverse().after(cross).after(left.inverse())
            hypotheses += atSeam
            val group = hypotheses.filter {
                abs(ln(it.scale / atSeam.scale)) <= .023 &&
                    hypot(it.x - atSeam.x, it.y - atSeam.y) <= min(width, height) * .016
            }
            if (group.size >= 2) return Transform(
                median(group.map { it.scale }), median(group.map { it.x }), median(group.map { it.y }),
            )
        }
        return null
    }

    private fun limitCrop(warp: Transform, width: Int, height: Int): Transform? {
        val maxShift = max(abs(warp.x) * 2 / width, abs(warp.y) * 2 / height)
        val required = 1 - warp.scale + maxShift
        val factor = if (required <= 0) 1.0 else ((1 - 1 / MAX_CROP) / required).coerceAtMost(1.0)
        return warp.at(factor).takeIf { factor >= .50 }
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) * .5
    }

    fun remaining(elapsedUs: Long, lengthUs: Long): Double {
        val t = (elapsedUs.toDouble() / lengthUs).coerceIn(0.0, 1.0)
        return 1.0 - t * t * t * (10.0 + t * (-15.0 + t * 6.0))
    }

    private fun fit(from: Frame?, to: Frame?): Transform? =
        if (from != null && to != null) fit(from, to, wideSearch = false) else null

    private fun fit(from: Frame, to: Frame, wideSearch: Boolean): Transform? {
        if (from.width != to.width || from.height != to.height) return null
        val points = points(from)
        val visited = IntArray(to.width * to.height)
        return fitPoints(points.mapIndexedNotNull { index, point -> track(point, from, to, visited, (index + 1) shl 8) },
            from.width, from.height)
            ?: fitScene(points, from, to, wideSearch)
    }

    private fun fitPoints(matches: List<Match>, width: Int, height: Int): Transform? {
        if (matches.size < 8) return null
        var bestCount = 0
        var bestWarp = Transform.IDENTITY
        val span = min(width, height) * .17
        for (i in matches.indices) for (j in 0 until i) {
            val p = matches[i]
            val q = matches[j]
            val x = p.x - q.x
            val y = p.y - q.y
            val distance = x * x + y * y
            if (distance < span * span) continue
            val scale = (x * (p.dx - q.dx) + y * (p.dy - q.dy)) / distance
            if (scale !in .77..1.27) continue
            val shiftX = p.dx - scale * p.x
            val shiftY = p.dy - scale * p.y
            val inliers = matches.count {
                abs(it.dx - it.x * scale - shiftX) <= INLIER_DISTANCE &&
                    abs(it.dy - it.y * scale - shiftY) <= INLIER_DISTANCE
            }
            if (inliers > bestCount) {
                bestCount = inliers
                bestWarp = Transform(scale, shiftX, shiftY)
            }
        }
        if (bestCount < max(8, matches.size * 3 / 5)) return null
        val best = matches.filter {
            abs(it.dx - it.x * bestWarp.scale - bestWarp.x) <= INLIER_DISTANCE &&
                abs(it.dy - it.y * bestWarp.scale - bestWarp.y) <= INLIER_DISTANCE
        }
        if (best.maxOf { it.x } - best.minOf { it.x } < width * .19 ||
            best.maxOf { it.y } - best.minOf { it.y } < height * .18) return null
        val sx = best.map { it.x }.average()
        val sy = best.map { it.y }.average()
        val dx = best.map { it.dx }.average()
        val dy = best.map { it.dy }.average()
        val variance = best.sumOf { (it.x - sx) * (it.x - sx) + (it.y - sy) * (it.y - sy) }
        val covariance = best.sumOf { (it.x - sx) * (it.dx - dx) + (it.y - sy) * (it.dy - dy) }
        val scale = covariance / variance
        return Transform(scale, dx - sx * scale, dy - sy * scale).takeIf { scale in .77..1.27 }
    }

    /**
     * Repeated details can make individual patches ambiguous. In that case
     * register the sampled scene as a whole, then require agreement in each
     * populated part of the image.
     */
    private fun fitScene(points: List<Point>, from: Frame, to: Frame, wideSearch: Boolean): Transform? {
        if (points.size < 8) return null
        val cx = (from.width - 1) * .5
        val cy = (from.height - 1) * .5
        val target = blur(to)
        val reference = blur(from)
        val samples = points.flatMap { point ->
            (-4..4 step 4).flatMap { j ->
                (-4..4 step 4).map { i ->
                    val x = point.x + i
                    val y = point.y + j
                    Sample(x - cx, y - cy, reference[y * from.width + x])
                }
            }
        }
        val cells = samples.groupBy { (if (it.x < 0) 0 else 1) + (if (it.y < 0) 0 else 2) }
            .values.filter { it.size >= 18 }
        val requiredCells = if (wideSearch) 2 else 3
        if (cells.size < requiredCells || samples.maxOf { it.x } - samples.minOf { it.x } < from.width * .20 ||
            samples.maxOf { it.y } - samples.minOf { it.y } < from.height * .18) return null
        val coarse = samples.filterIndexed { index, _ -> index % 9 % 2 == 0 }
        fun score(warp: Transform) = sceneScore(samples, target, to.width, to.height, cx, cy, warp)
        val shift = (min(from.width, from.height) * if (wideSearch) .15 else .095).roundToInt()
        val range = if (wideSearch) -9..9 else -7..7
        val grid = if (wideSearch) 4 else 3
        val candidates = ArrayList<Search>()
        var best = Search(Transform.IDENTITY, -1.0)
        for (z in range) for (y in -shift..shift step grid) for (x in -shift..shift step grid) {
            val warp = Transform(1.0 + z * .035, x.toDouble(), y.toDouble())
            val current = Search(warp, sceneScore(coarse, target, to.width, to.height, cx, cy, warp, interpolate = false))
            candidates += current
            if (current.score > best.score) best = current
        }
        if (best.score < .68) return null
        best = Search(best.warp, score(best.warp))
        repeat(2) { iteration ->
            val center = best.warp
            val scaleStep = if (iteration == 0) .012 else .004
            val pixelStep = if (iteration == 0) 1.0 else .5
            for (z in -2..2) for (y in -2..2) for (x in -2..2) {
                val warp = Transform(center.scale + z * scaleStep, center.x + x * pixelStep, center.y + y * pixelStep)
                val score = score(warp)
                if (score > best.score) best = Search(warp, score)
            }
        }
        val warp = best.warp
        val alternative = candidates.maxByOrNull {
            if (abs(it.warp.x - warp.x) > 4 || abs(it.warp.y - warp.y) > 4 ||
                abs(it.warp.scale - warp.scale) > .05) it.score else -1.0
        }
        val ambiguity = alternative?.let { score(it.warp) } ?: -1.0
        val qualifiedCells = cells.count { sceneScore(it, target, to.width, to.height, cx, cy, warp) >= .77 }
        if (best.score < .87 || best.score - ambiguity < .035 || qualifiedCells < requiredCells ||
            (!wideSearch && qualifiedCells != cells.size)) return null
        return warp
    }

    private fun blur(frame: Frame): IntArray {
        val smooth = IntArray(frame.width * frame.height)
        for (y in 1 until frame.height - 1) for (x in 1 until frame.width - 1) {
            var sum = 0
            for (j in -1..1) for (i in -1..1) sum += frame.at(x + i, y + j)
            smooth[y * frame.width + x] = sum / 9
        }
        return smooth
    }

    private fun sceneScore(
        samples: List<Sample>, target: IntArray, width: Int, height: Int,
        cx: Double, cy: Double, warp: Transform, interpolate: Boolean = true,
    ): Double {
        var count = 0
        var sa = 0.0
        var sb = 0.0
        var saa = 0.0
        var sbb = 0.0
        var sab = 0.0
        for (sample in samples) {
            val x = cx + sample.x * warp.scale + warp.x
            val y = cy + sample.y * warp.scale + warp.y
            if (x < 1 || y < 1 || x >= width - 2 || y >= height - 2) continue
            val ix = x.toInt()
            val iy = y.toInt()
            val offset = iy * width + ix
            val b = if (interpolate) {
                val fx = x - ix
                val fy = y - iy
                val top = target[offset] * (1 - fx) + target[offset + 1] * fx
                val bottom = target[offset + width] * (1 - fx) + target[offset + width + 1] * fx
                top * (1 - fy) + bottom * fy
            } else {
                target[(y + .5).toInt() * width + (x + .5).toInt()].toDouble()
            }
            val a = sample.value.toDouble()
            count++
            sa += a
            sb += b
            saa += a * a
            sbb += b * b
            sab += a * b
        }
        if (count < samples.size * .76) return -1.0
        val variance = (count * saa - sa * sa) * (count * sbb - sb * sb)
        return if (variance > 0) (count * sab - sa * sb) / sqrt(variance) else -1.0
    }

    private fun points(frame: Frame): List<Point> = buildList {
        val tileWidth = (frame.width - 24) / 10
        val tileHeight = (frame.height - 24) / 7
        if (tileWidth < 4 || tileHeight < 4) return@buildList
        for (row in 0 until 7) for (column in 0 until 10) {
            val left = 12 + column * tileWidth
            val top = 12 + row * tileHeight
            var best = 140.0
            var bestX = -1
            var bestY = -1
            for (y in top until top + tileHeight step 2) for (x in left until left + tileWidth step 2) {
                var xx = 0.0
                var yy = 0.0
                var xy = 0.0
                for (j in -2..2 step 2) for (i in -2..2 step 2) {
                    val dx = frame.at(x + i + 1, y + j) - frame.at(x + i - 1, y + j)
                    val dy = frame.at(x + i, y + j + 1) - frame.at(x + i, y + j - 1)
                    xx += dx * dx
                    yy += dy * dy
                    xy += dx * dy
                }
                val minimum = (xx + yy - hypot(xx - yy, 2 * xy)) / 2
                if (minimum > best) {
                    best = minimum
                    bestX = x
                    bestY = y
                }
            }
            if (bestX >= 0) {
                val patch = IntArray(PATCH_COUNT) {
                    frame.at(bestX + 2 * (it % 5 - 2), bestY + 2 * (it / 5 - 2))
                }
                add(Point(bestX, bestY, patch))
            }
        }
    }

    private fun track(point: Point, from: Frame, to: Frame, visited: IntArray, stamp: Int): Match? {
        val cx = (from.width - 1) * .5
        val cy = (from.height - 1) * .5
        val px = point.x - cx
        val py = point.y - cy
        val sum = point.patch.sum()
        val norm = point.patch.sumOf { it * it } * PATCH_COUNT - sum * sum
        if (norm < 12000) return null
        val maxShift = (min(from.width, from.height) * .075).roundToInt()
        var best = .81
        var bestX = 0
        var bestY = 0
        var found = false
        for (trial in trials) {
            val tx = (cx + px * trial.scale).roundToInt()
            val ty = (cy + py * trial.scale).roundToInt()
            val left = max(6, tx - maxShift)
            val right = min(to.width - 7, tx + maxShift)
            val top = max(6, ty - maxShift)
            val bottom = min(to.height - 7, ty + maxShift)
            for (y in top..bottom step 2) for (x in left..right step 2) {
                val index = y * to.width + x
                val previous = visited[index]
                if (previous and -256 == stamp) {
                    if (previous and trial.bit != 0) continue
                    visited[index] = previous or trial.bit
                } else {
                    visited[index] = stamp or trial.bit
                }
                val score = similarity(point.patch, sum, norm, to, x, y, trial.offsets)
                if (score > best) {
                    found = true
                    best = score
                    bestX = x
                    bestY = y
                }
            }
        }
        if (!found) return null
        val coarseX = bestX
        val coarseY = bestY
        val regular = intArrayOf(-4, -2, 0, 2, 4)
        for (y in coarseY - 1..coarseY + 1) for (x in coarseX - 1..coarseX + 1) {
            val score = similarity(point.patch, sum, norm, to, x, y, regular)
            if (score > best) {
                best = score
                bestX = x
                bestY = y
            }
        }
        return Match(px, py, bestX - cx, bestY - cy)
    }

    private fun similarity(
        patch: IntArray, sum: Int, norm: Int, frame: Frame, x: Int, y: Int, offset: IntArray,
    ): Double {
        var b = 0
        var bb = 0
        var ab = 0
        var i = 0
        for (dy in offset) for (dx in offset) {
            val pixel = frame.at(x + dx, y + dy)
            b += pixel
            bb += pixel * pixel
            ab += pixel * patch[i++]
        }
        val otherNorm = PATCH_COUNT * bb - b * b
        if (otherNorm < 12000) return 0.0
        return (PATCH_COUNT * ab - sum * b) / sqrt(norm.toDouble() * otherNorm)
    }
}
