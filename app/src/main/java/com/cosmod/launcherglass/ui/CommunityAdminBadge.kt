package com.cosmod.launcherglass.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal class CommunityAdminBadge private constructor(val bitmap: Bitmap, val base64: String) {
    companion object {
        private const val EDGE = 72
        private const val MAX_SOURCE_EDGE = 8192
        private const val MAX_SOURCE_PIXELS = 24_000_000L
        private const val MAX_PNG_BYTES = 32 * 1024

        fun read(resolver: ContentResolver, uri: Uri): CommunityAdminBadge {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                require(info.mimeType == "image/png")
                val (width, height) = info.size.let { it.width to it.height }
                require(width in 1..MAX_SOURCE_EDGE && height in 1..MAX_SOURCE_EDGE &&
                    width.toLong() * height <= MAX_SOURCE_PIXELS)
                val scale = minOf(1f, EDGE.toFloat() / maxOf(width, height))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize((width * scale).roundToInt().coerceIn(1, EDGE),
                    (height * scale).roundToInt().coerceIn(1, EDGE))
            }
            try {
                val png = ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    require(output.size() <= MAX_PNG_BYTES)
                    Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                }
                return CommunityAdminBadge(bitmap, png)
            } catch (failure: Exception) {
                bitmap.recycle()
                throw failure
            }
        }
    }
}
