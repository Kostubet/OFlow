package com.cosmod.launcherglass.util

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Bundle
import androidx.annotation.RequiresApi
import kotlin.math.min

/** Distances are proportional to the icon size, including in folders and previews. */
internal data class GlyphShadow(val color: Int, val blur: Int, val x: Int, val y: Int) {
    companion object {
        const val ENABLED = "glyph_shadow_enabled"
        const val HUE = "glyph_shadow_hue"
        const val SATURATION = "glyph_shadow_saturation"
        const val BRIGHTNESS = "glyph_shadow_brightness"
        const val OPACITY = "glyph_shadow_opacity"
        const val BLUR = "glyph_shadow_blur"
        const val X = "glyph_shadow_x"
        const val Y = "glyph_shadow_y"
        val defaults = mapOf(HUE to 0, SATURATION to 0, BRIGHTNESS to 0, OPACITY to 45, BLUR to 4, X to 0, Y to 3)

        fun read(bundle: Bundle): GlyphShadow? {
            if (!bundle.getBoolean(ENABLED)) return null
            fun value(key: String) = bundle.getInt(key, defaults.getValue(key))
            val alpha = value(OPACITY).coerceIn(0, 100) * 255 / 100
            if (alpha == 0) return null
            val color = Color.HSVToColor(alpha, floatArrayOf(value(HUE).coerceIn(0, 360).toFloat(),
                value(SATURATION).coerceIn(0, 100) / 100f, value(BRIGHTNESS).coerceIn(0, 100) / 100f))
            return GlyphShadow(color, value(BLUR).coerceIn(0, 15), value(X).coerceIn(-15, 15), value(Y).coerceIn(-15, 15))
        }
    }

    // Only on a glyph cache miss. The source alpha keeps holes and antialiased edges.
    fun mask(glyph: Bitmap): Bitmap {
        val scale = min(glyph.width, glyph.height) / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (blur > 0) paint.maskFilter = BlurMaskFilter(blur * scale, BlurMaskFilter.Blur.NORMAL)
        val offsets = IntArray(2)
        val alpha = glyph.extractAlpha(paint, offsets)
        val result = Bitmap.createBitmap(glyph.width, glyph.height, Bitmap.Config.ALPHA_8)
        result.density = Bitmap.DENSITY_NONE
        Canvas(result).drawBitmap(alpha, offsets[0] + x * scale, offsets[1] + y * scale, null)
        alpha.recycle()
        return result
    }

    @RequiresApi(31)
    fun effect(glyph: RenderEffect, size: Int): RenderEffect {
        val scale = size / 100f
        val tint = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        val colored = RenderEffect.createColorFilterEffect(tint, glyph)
        val shadow = if (blur == 0) colored else RenderEffect.createBlurEffect(
            blur * scale, blur * scale, colored, Shader.TileMode.DECAL,
        )
        return RenderEffect.createBlendModeEffect(
            RenderEffect.createOffsetEffect(x * scale, y * scale, shadow), glyph, android.graphics.BlendMode.SRC_OVER,
        )
    }
}
