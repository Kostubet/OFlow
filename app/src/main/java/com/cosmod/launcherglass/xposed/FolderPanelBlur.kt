package com.cosmod.launcherglass.xposed

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import com.cosmod.launcherglass.util.GlassBlur

/** Split one live launcher view by the folder contour. Both filters sample
 * the original view, so a zero panel radius can reveal detail even when the
 * surrounding workspace is blurred. No copy of the desktop is drawn. */
internal class FolderPanelBlur {
    companion object {
        private const val SIZE = 256
        private val mask by lazy {
            Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also { bitmap ->
                val corner = SIZE * FolderGeometry.CORNER
                Canvas(bitmap).drawRoundRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), corner, corner,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            }
        }
    }

    private val matrix = Matrix()
    private val local = RectF()
    private val source = RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat())
    private val shader = BitmapShader(mask, Shader.TileMode.DECAL, Shader.TileMode.DECAL)
    private val identity = RenderEffect.createOffsetEffect(0f, 0f)
    private var inside = identity

    fun prepare(radius: Float, opacity: Int) {
        inside = GlassBlur.effect(radius, opacity) ?: identity
    }

    fun apply(view: View, screen: RectF, outside: RenderEffect?): RenderEffect? {
        matrix.reset()
        view.transformMatrixToLocal(matrix)
        local.set(screen)
        matrix.mapRect(local)
        if (!local.intersects(0f, 0f, view.width.toFloat(), view.height.toFloat())) return outside
        matrix.setRectToRect(source, local, Matrix.ScaleToFit.FILL)
        shader.setLocalMatrix(matrix)
        val cutout = RenderEffect.createShaderEffect(shader)
        val outer = RenderEffect.createBlendModeEffect(outside ?: identity, cutout, BlendMode.DST_OUT)
        val inner = RenderEffect.createBlendModeEffect(inside, cutout, BlendMode.DST_IN)
        return RenderEffect.createBlendModeEffect(outer, inner, BlendMode.PLUS)
    }
}
