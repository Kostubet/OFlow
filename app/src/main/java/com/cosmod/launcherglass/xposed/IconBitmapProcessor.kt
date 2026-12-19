package com.cosmod.launcherglass.xposed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import kotlin.math.abs
import com.cosmod.launcherglass.util.GlassLogger
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.sqrt

data class ProcessedIcon(
    val glyphBitmap: Bitmap,
    val plateMaskBitmap: Bitmap,
    val bgColor: Int,
    val artwork: Boolean = false,
    val glyphTint: PorterDuffColorFilter? = null,
    val rasterized: Boolean = false,
)

internal fun shadedIconGlyph(color: Int, depth: Float): ColorMatrixColorFilter {
    val luma = floatArrayOf(.2126f, .7152f, .0722f)
    val matrix = FloatArray(20)
    for ((row, channel) in intArrayOf(Color.red(color), Color.green(color), Color.blue(color)).withIndex()) {
        for (column in luma.indices) matrix[row * 5 + column] = luma[column] * (channel / 255f) * depth
        matrix[row * 5 + 4] = channel * (1f - depth)
    }
    matrix[18] = 1f
    return ColorMatrixColorFilter(matrix)
}

object IconBitmapProcessor {

    private data class CachedIcon(val generation: Int, val classic: Boolean, val icon: ProcessedIcon?,
        var palette: com.cosmod.launcherglass.util.IconPalette? = null, var colored: ProcessedIcon? = null)
    private val cache = WeakHashMap<Bitmap, CachedIcon>()
    private val layeredSources=WeakHashMap<Bitmap,Boolean>()
    @Synchronized fun markLayeredSource(bitmap:Bitmap){
        if(layeredSources.put(bitmap,true)!=true)cache.remove(bitmap)
    }
    private fun applyPalette(cached: CachedIcon): ProcessedIcon? {
        val icon = cached.icon ?: return null
        val palette = PrefsHelper.iconPalette
        if (!palette.custom && !palette.whiteGlyph) return icon
        if (cached.palette == palette) return cached.colored
        val glyph = Bitmap.createBitmap(icon.glyphBitmap.width, icon.glyphBitmap.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = if (icon.artwork) shadedIconGlyph(palette.foreground, .72f) else palette.filter
        }
        android.graphics.Canvas(glyph).drawBitmap(icon.glyphBitmap, 0f, 0f, paint)
        return icon.copy(glyphBitmap = glyph, bgColor = if (palette.custom) palette.background else icon.bgColor).also {
            cached.palette = palette; cached.colored = it
        }
    }
    private var processLogCount = 0

    @Synchronized
    fun clearCache() {
        cache.clear()
    }

    @Synchronized
    fun nativeLayers(src: Bitmap, bgOpacity: Int): ProcessedIcon? {
        getOrProcess(src, bgOpacity)
        return cache[src]?.icon
    }

    @Synchronized
    fun previewLayers(src: Bitmap, opacity: Int): ProcessedIcon? =
        drawerLayers(src, opacity, PrefsHelper.nativeClassicIcons, layeredSources[src] == true)

    @Synchronized
    fun getOrProcess(src: Bitmap, bgOpacity: Int): ProcessedIcon? {
        if (src.isRecycled) return null
        val layered = layeredSources[src] == true
        val classic = PrefsHelper.nativeClassicIcons && !layered
        val cached = cache[src]
        if (cached != null && cached.generation == src.generationId && cached.classic == classic) {
            return applyPalette(cached)
        }

        val processed = processIcon(src, bgOpacity, classic, layered)
        val entry = CachedIcon(src.generationId, classic, processed)
        cache[src] = entry
        return applyPalette(entry)
    }

    /** Classic app art may have a gradient backing or a transparent, standalone logo. */
    private fun classicLayers(pixels: IntArray, width: Int, height: Int): ProcessedIcon? {
        val bounds = ClassicIconMatte.bounds(pixels, width) ?: return null
        val tile = bounds.isPlate(pixels, width)
        val extracted = if (tile) ClassicIconMatte.extract(pixels, width, bounds) else pixels
        val glyph = Bitmap.createBitmap(extracted ?: pixels, width, height, Bitmap.Config.ARGB_8888)
        // A photograph has no reliable matte. Keep its detail and expose a glass margin.
        val logo = if (extracted != null) glyph else {
            val inset = minOf(width, height) * .105f
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(glyph, null, RectF(inset, inset, width - inset, height - inset),
                    Paint(Paint.FILTER_BITMAP_FLAG))
                glyph.recycle()
            }
        }
        val mask = if (tile) IntArray(pixels.size) { i -> (pixels[i] and -0x1000000) or 0xffffff } else null
        val plate = if (mask != null) Bitmap.createBitmap(mask, width, height, Bitmap.Config.ARGB_8888)
            else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
                val path = Path()
                val context = IconGlassHook.appContext
                if (context != null) NativeIconAppearance.iconOutline(context, path, rect)
                else path.addRoundRect(rect, width * .23f, height * .23f, Path.Direction.CW)
                Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            }
        return ProcessedIcon(logo, plate, Color.rgb(46, 46, 49), artwork = extracted == null, rasterized = true)
    }

    internal fun drawerLayers(src: Bitmap, opacity: Int, classic: Boolean, layered: Boolean): ProcessedIcon? =
        processIcon(src, opacity, classic && !layered, layered)

    internal fun hasDistinctGlyph(glyph: Bitmap, plate: Bitmap): Boolean {
        var glyphSamples = 0
        var plateSamples = 0
        var uncoveredPlate = 0
        // A small normalized grid also compares native layers with different bitmap densities.
        for (y in 1..12) for (x in 1..12) {
            val logoAlpha = glyph.getPixel(x * glyph.width / 13, y * glyph.height / 13) ushr 24
            val plateAlpha = plate.getPixel(x * plate.width / 13, y * plate.height / 13) ushr 24
            if (logoAlpha >= 32) glyphSamples++
            if (plateAlpha >= 128) {
                plateSamples++
                if (logoAlpha < 32) uncoveredPlate++
            }
        }
        return glyphSamples > 0 && plateSamples > 0 && uncoveredPlate * 20 >= plateSamples
    }

    internal fun hasDrawerArtwork(icon: ProcessedIcon): Boolean {
        val glyph = icon.glyphBitmap
        if (hasDistinctGlyph(glyph, icon.plateMaskBitmap)) return true
        if (!icon.artwork) return false
        var reference = 0
        for (y in 2..10) for (x in 2..10) {
            val sample = glyph.getPixel(x * glyph.width / 12, y * glyph.height / 12)
            if (sample ushr 24 < 220) continue
            if (reference == 0) reference = sample
            else if (abs(Color.red(sample) - Color.red(reference)) >= 20 ||
                abs(Color.green(sample) - Color.green(reference)) >= 20 ||
                abs(Color.blue(sample) - Color.blue(reference)) >= 20) return true
        }
        return false
    }

    private fun processIcon(
        src: Bitmap, bgOpacity: Int, classic: Boolean = false, layered: Boolean = false,
    ): ProcessedIcon? {
        if (src.isRecycled) return null
        val width = src.width
        val height = src.height
        if (width <= 0 || height <= 0) return null

        val pixels = IntArray(width * height)
        val readable: Bitmap

        if (src.config == Bitmap.Config.HARDWARE) {
            try {
                val copy = src.copy(Bitmap.Config.ARGB_8888, false)
                if (copy == null || copy.isRecycled) {
                    GlassLogger.e("IconProcessor", "src.copy returned null or recycled bitmap")
                    return null
                }
                readable = copy
            } catch (t: Throwable) {
                GlassLogger.e("IconProcessor", "Failed to copy HARDWARE bitmap", t)
                return null
            }
        } else {
            readable = src
        }

        try {
            if (readable.isRecycled) return null
            readable.getPixels(pixels, 0, width, 0, 0, width, height)
        } catch (t: Throwable) {
            GlassLogger.e("IconProcessor", "Failed to getPixels", t)
            return null
        } finally {
            if (readable !== src && !readable.isRecycled) readable.recycle()
        }

        if (classic) return classicLayers(pixels, width, height)
        if (!layered) {
            val bounds = ClassicIconMatte.bounds(pixels, width) ?: return null
            if (!bounds.isPlate(pixels, width)) return classicLayers(pixels, width, height)
        }

        fun fallback() = classicLayers(pixels, width, height)

        // 1. Find dominant opaque color (the background squircle plate)
        val buckets = IntArray(32768)
        var opaqueCount = 0
        for (p in pixels) {
            val a = (p ushr 24) and 0xff
            if (a < 180) continue
            opaqueCount++
            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val key = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            buckets[key]++
        }
        // Only the three native layered-icon exceptions use a rim-derived
        // plate. Ordinary Flux processing remains the 0.1.64 algorithm.
        if(layered) {
            buckets.fill(0);opaqueCount=0
            for(y in height/4 until height*3/4) {
                val left=(0 until width).firstOrNull {pixels[y*width+it] ushr 24>=240} ?: continue
                val right=(width-1 downTo 0).firstOrNull {pixels[y*width+it] ushr 24>=240} ?: continue
                for(x in listOf((left+1).coerceAtMost(right),(right-1).coerceAtLeast(left))) {
                    val p=pixels[y*width+x]
                    val key=(((p ushr 19) and 31) shl 10) or (((p ushr 11) and 31) shl 5) or ((p ushr 3) and 31)
                    buckets[key]++;opaqueCount++
                }
            }
        }
        if (opaqueCount < if(layered)8 else 50) return fallback()
        var maxBucketCount = 0
        var topKey = -1
        for (i in buckets.indices) {
            if (buckets[i] > maxBucketCount) {
                maxBucketCount = buckets[i]
                topKey = i
            }
        }
        val topRatio = maxBucketCount.toFloat() / opaqueCount
        if (topRatio < 0.10f || topKey < 0) return fallback()
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var matchCount = 0
        for (p in pixels) {
            val a = (p ushr 24) and 0xff
            if (a < 180) continue
            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val key = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            if (key == topKey) {
                sumR += r
                sumG += g
                sumB += b
                matchCount++
            }
        }
        if (matchCount == 0) return fallback()
        val bgR = (sumR / matchCount).toInt()
        val bgG = (sumG / matchCount).toInt()
        val bgB = (sumB / matchCount).toInt()
        val bgColorInt = (0xFF shl 24) or (bgR shl 16) or (bgG shl 8) or bgB

        // 2. Find maximum contrast (glyph color)
        var maxDist = 0.0
        var fgR = 255
        var fgG = 255
        var fgB = 255

        for (p in pixels) {
            val a = (p ushr 24) and 0xff
            if (a < 180) continue
            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val dr = (r - bgR).toDouble()
            val dg = (g - bgG).toDouble()
            val db = (b - bgB).toDouble()
            val d = sqrt(dr * dr + dg * dg + db * db)
            if (d > maxDist) {
                maxDist = d
                fgR = r
                fgG = g
                fgB = b
            }
        }

        if (maxDist < 25.0) return fallback()

        val bgThreshold = max(16.0, maxDist * 0.08)
        val glyphPixels = IntArray(pixels.size)
        val maskPixels = IntArray(pixels.size)

        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xff
            if (a == 0) {
                glyphPixels[i] = 0
                maskPixels[i] = 0
                continue
            }

            // Squircle mask preserves edge anti-aliasing of the icon outline
            maskPixels[i] = (a shl 24) or 0x00FFFFFF

            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val dr = (r - bgR).toDouble()
            val dg = (g - bgG).toDouble()
            val db = (b - bgB).toDouble()
            val d = sqrt(dr * dr + dg * dg + db * db)

            if (d <= bgThreshold) {
                // Background plate pixel
                glyphPixels[i] = 0 // Transparent in glyph layer

            } else {
                // Glyph pixel or anti-aliased edge
                val t = ((d - bgThreshold) / (maxDist - bgThreshold)).coerceIn(0.0, 1.0)
                val glyphAlpha = (t * (a / 255.0) * 255).toInt().coerceIn(0, 255)
                val unblendedR = if (t > 0.15) ((r - (1 - t) * bgR) / t).toInt().coerceIn(0, 255) else fgR
                val unblendedG = if (t > 0.15) ((g - (1 - t) * bgG) / t).toInt().coerceIn(0, 255) else fgG
                val unblendedB = if (t > 0.15) ((b - (1 - t) * bgB) / t).toInt().coerceIn(0, 255) else fgB

                glyphPixels[i] = (glyphAlpha shl 24) or (unblendedR shl 16) or (unblendedG shl 8) or unblendedB

            }
        }

        // A dominant logo colour can be mistaken for the backing on gradients.
        if (!layered) {
            var painted = 0
            var visible = 0
            for (i in pixels.indices) {
                if (pixels[i] ushr 24 < 160) continue
                painted++
                if (glyphPixels[i] ushr 24 >= 56) visible++
            }
            if (visible < painted * .015f || visible > painted * .62f) return fallback()
        }

        try {
            val glyphBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            glyphBmp.setPixels(glyphPixels, 0, width, 0, 0, width, height)

            val maskBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            maskBmp.setPixels(maskPixels, 0, width, 0, 0, width, height)

            if (processLogCount < 10) {
                GlassLogger.i(
                    "IconProcessor",
                    "Processed frosted icon ${width}x$height: BG=($bgR,$bgG,$bgB) ratio=${String.format(java.util.Locale.ROOT, "%.2f", topRatio)}, opacity=$bgOpacity%"
                )
                processLogCount++
            }

            return ProcessedIcon(
                glyphBitmap = glyphBmp,
                plateMaskBitmap = maskBmp,
                bgColor = bgColorInt,
                rasterized = !layered,
            )
        } catch (t: Throwable) {
            GlassLogger.e("IconProcessor", "Failed to create output bitmaps", t)
            return fallback()
        }
    }
}
