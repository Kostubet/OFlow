package com.cosmod.launcherglass.community

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal object CommunityAvatar {
    private const val EDGE = 160
    private const val MAX_BYTES = 48 * 1024
    private val cache = LruCache<String, Bitmap>(32)
    private val slots = Semaphore(3)
    private val locks = Array(16) { Mutex() }

    suspend fun load(account: CommunityAccount, key: String): Bitmap? =
        locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            cache.get(key)?.let { return@withLock it }
            slots.withPermit {
                account.avatar(key)?.let(::decode)?.also { cache.put(key, it) }
            }
        }

    private fun decode(base64: String): Bitmap? {
        val jpeg = Base64.decode(base64, Base64.NO_WRAP)
        if (jpeg.size !in 4..MAX_BYTES) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        if (options.outMimeType != "image/jpeg" || options.outWidth !in 1..EDGE ||
            options.outHeight != options.outWidth) return null
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    }

    fun openCrop(resolver: ContentResolver, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val size = info.size
            require(size.width in 1..32_768 && size.height in 1..32_768 &&
                size.width.toLong() * size.height <= 200_000_000L)
            val longEdge = maxOf(size.width, size.height)
            val shortEdge = minOf(size.width, size.height)
            val scale = minOf(1f, 2048f / longEdge, 800f / shortEdge)
            decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1),
                (size.height * scale).roundToInt().coerceAtLeast(1))
        }

    /** Re-encode the previewed square without the original image metadata. */
    fun encode(source: Bitmap, crop: AvatarCrop): String {
        val square = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        try {
            AvatarCropRenderer().draw(Canvas(square), EDGE.toFloat(), source, crop)
            return ByteArrayOutputStream().use { output ->
                for (quality in intArrayOf(88, 75, 58)) {
                    output.reset()
                    check(square.compress(Bitmap.CompressFormat.JPEG, quality, output))
                    if (output.size() <= MAX_BYTES) return@use Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                }
                error("Avatar exceeds the JPEG limit")
            }
        } finally {
            square.recycle()
        }
    }
}

internal data class AvatarCrop(val centerX: Float, val centerY: Float, val zoom: Float = 1f) {
    fun transform(
        source: Bitmap,
        zoom: Float,
        anchorX: Float = 0.5f,
        anchorY: Float = 0.5f,
        panX: Float = 0f,
        panY: Float = 0f,
    ): AvatarCrop {
        val nextZoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val shortEdge = minOf(source.width, source.height).toFloat()
        val before = shortEdge / this.zoom
        val after = shortEdge / nextZoom
        val half = after * 0.5f
        val x = centerX + (anchorX - 0.5f) * before - (anchorX + panX - 0.5f) * after
        val y = centerY + (anchorY - 0.5f) * before - (anchorY + panY - 0.5f) * after
        return AvatarCrop(x.coerceIn(half, source.width - half), y.coerceIn(half, source.height - half), nextZoom)
    }

    companion object {
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 4f

        fun centered(source: Bitmap) = AvatarCrop(source.width * 0.5f, source.height * 0.5f)
    }
}

/** Draw the same square in the interactive preview and in the encoded avatar. */
internal class AvatarCropRenderer {
    private val destination = RectF()
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // The alpha channel must be composited identically in preview and in the opaque JPEG.
    private val backgroundPaint = Paint().apply { color = Color.WHITE }

    fun draw(canvas: Canvas, edge: Float, source: Bitmap, crop: AvatarCrop) {
        val scale = edge * crop.zoom / minOf(source.width, source.height)
        val x = edge * 0.5f - crop.centerX * scale
        val y = edge * 0.5f - crop.centerY * scale
        destination.set(x, y, x + source.width * scale, y + source.height * scale)
        canvas.drawRect(0f, 0f, edge, edge, backgroundPaint)
        canvas.drawBitmap(source, null, destination, imagePaint)
    }
}
