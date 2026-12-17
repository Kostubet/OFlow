package com.cosmod.launcherglass.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import android.util.SparseArray
import android.view.View
import androidx.core.content.ContextCompat
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Component
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Panel
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Profile
import com.cosmod.launcherglass.util.ShadeGlassRenderer
import com.cosmod.launcherglass.xposed.SoftGlassShader

/** Previews the same optical shader on a local sample backdrop. */
internal class ShadeGlassPreview(
    context: Context,
    private val panel: Panel,
    private val dark: Boolean,
    private val readBackground: (() -> Profile)?,
    private val readTileTone: () -> Int,
    private val readOutline: () -> ShadeGlassSettings.Outline?,
    private val read: () -> SoftGlassSettings.Profile?,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private val clip = Path()
    private val scene = Rect(0, 0, 320, 212)
    private var source: ShadeGlassRenderer.Frame? = null
    private val backgroundRenderer = ShadeGlassRenderer()
    private var shader: RuntimeShader? = null
    private var profile = read()
    private var tileProfile = profile?.forControlTile()
    private var tileTone = readTileTone()
    private var outline = readOutline()
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val elementPath = Path()
    private val sourceMatrix = Matrix()
    private val shapeData = FloatArray(8)
    private var backdrop = readBackground?.invoke()
    private var hasRenderer = Build.VERSION.SDK_INT >= 33
    private var playing = false
    private var progress = .48f

    private var cachedFrameImage: Bitmap? = null
    private var cachedFrameShader: BitmapShader? = null
    private var appliedGlassProfile: SoftGlassSettings.Profile? = null
    private var appliedGlassRole = Float.NaN
    private var appliedGlassDark = false
    private val iconCache = SparseArray<Drawable>()
    private val musicLabel = context.getString(R.string.shade_glass_preview_music)
    private val wifiLabel = context.getString(R.string.shade_glass_preview_wifi)
    private val dataLabel = context.getString(R.string.shade_glass_preview_data)
    private val expandedLabel = context.getString(R.string.shade_glass_preview_expanded)
    private val bodyLabel = context.getString(R.string.shade_glass_preview_body)
    private val replyLabel = context.getString(R.string.shade_glass_preview_reply)
    private val readLabel = context.getString(R.string.shade_glass_preview_read)
    private val messageLabel = context.getString(R.string.shade_glass_preview_message)
    private val groupLabel = context.getString(R.string.shade_glass_preview_group)

    init {
        contentDescription = context.getString(R.string.shade_glass_preview)
        setOnClickListener {
            playing = !playing
            progress = if (playing) .74f else .48f
            invalidate()
        }
    }

    fun refresh() {
        profile = read()
        tileProfile = profile?.forControlTile()
        tileTone = readTileTone()
        outline = readOutline()
        backdrop = readBackground?.invoke()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    fun release() {
        backgroundRenderer.clear()
        shader = null
        appliedGlassProfile = null
        appliedGlassRole = Float.NaN
        source = null
        cachedFrameImage = null
        cachedFrameShader = null
        iconCache.clear()
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val frame = source ?: backdrop().also { source = it }
        val restore = canvas.save()
        canvas.scale(width / 320f, height / 212f)
        bounds.set(0f, 0f, 320f, 212f)
        clip.rewind()
        clip.addRoundRect(bounds, 19f, 19f, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawBitmap(frame.image, null, scene, paint)
        val background = backdrop
        if (hasRenderer && background?.enabled == true) {
            runCatching {
                backgroundRenderer.draw(canvas, bounds, bounds, frame, background, 1f, !dark, backdrop = true)
            }.onFailure {
                Log.w("CPI.ShadeGlassPreview", "Background renderer unavailable", it)
                hasRenderer = false
            }
        }
        if (panel == Panel.CONTROL) control(canvas, frame) else notifications(canvas, frame)
        canvas.restoreToCount(restore)
    }

    private fun backdrop(): ShadeGlassRenderer.Frame {
        val image = Bitmap.createBitmap(scene.width(), scene.height(), Bitmap.Config.ARGB_8888)
        val c = Canvas(image)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f,
            0f,
            scene.width().toFloat(),
            scene.height().toFloat(),
            if (dark) intArrayOf(0xff101829.toInt(), 0xff1c2541.toInt(), 0xff28203f.toInt())
            else intArrayOf(0xff8ec5fc.toInt(), 0xffa6c1ee.toInt(), 0xffe0c3fc.toInt()),
            null,
            Shader.TileMode.CLAMP,
        )
        c.drawPaint(p)

        val blobs = if (dark) {
            listOf(
                Triple(68f, 44f, 0xbb3a86ff.toInt()),
                Triple(255f, 52f, 0xb08338ec.toInt()),
                Triple(92f, 170f, 0xa800b4d8.toInt()),
                Triple(246f, 168f, 0xa0ff6b6b.toInt()),
            )
        } else {
            listOf(
                Triple(68f, 44f, 0xbb4895ef.toInt()),
                Triple(255f, 52f, 0xb0f72585.toInt()),
                Triple(92f, 170f, 0xa84cc9f0.toInt()),
                Triple(246f, 168f, 0xa0ff9f1c.toInt()),
            )
        }
        for ((cx, cy, color) in blobs) {
            p.shader = RadialGradient(cx, cy, 118f, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, 118f, p)
        }
        return ShadeGlassRenderer.Frame(image, scene)
    }

    private fun plate(
        c: Canvas,
        frame: ShadeGlassRenderer.Frame,
        kind: Component,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        radius: Float,
        active: Boolean = false,
        circle: Boolean = false,
    ) {
        bounds.set(l, t, r, b)
        paint.color = if (active || !dark) 0xffe9ebf0.toInt() else 0xff282b36.toInt()
        c.drawRoundRect(bounds, radius, radius, paint)
        val regularTile = kind == Component.ROUND || kind == Component.LARGE || kind == Component.OTHER_TILE
        val glass = (if (regularTile) tileProfile else profile)?.forComponent(kind)
        if (glass != null) drawGlass(c, frame, kind, l, t, r, b, radius, active, circle, glass)
        if ((regularTile || kind == Component.MEDIA) && tileTone != Color.TRANSPARENT) {
            paint.color = tileTone
            c.drawRoundRect(bounds, radius, radius, paint)
        }
        if (panel == Panel.CONTROL && kind != Component.BRIGHTNESS && kind != Component.VOLUME) {
            drawOutline(c, radius)
        }
    }

    private fun drawOutline(canvas: Canvas, radius: Float) {
        val current = outline ?: return
        elementPath.rewind()
        elementPath.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(elementPath)
        outlinePaint.color = Color.BLACK
        outlinePaint.alpha = current.alpha
        outlinePaint.strokeWidth = current.widthDp * 2f
        canvas.drawPath(elementPath, outlinePaint)
        canvas.restoreToCount(save)
    }

    private fun drawGlass(
        c: Canvas,
        frame: ShadeGlassRenderer.Frame,
        kind: Component,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        radius: Float,
        active: Boolean,
        circle: Boolean,
        glass: SoftGlassSettings.Profile,
    ) {
        if (Build.VERSION.SDK_INT < 33 || !hasRenderer || !c.isHardwareAccelerated || active && glass.white) return
        val strength = glass[SoftGlassSettings.Parameter.STRENGTH]
        if (strength <= 0f) return
        val role = when (kind) {
            Component.BRIGHTNESS, Component.VOLUME -> 9f
            else -> if (panel == Panel.CONTROL) 1f else 0f
        }
        runCatching {
            val effect = shader ?: RuntimeShader(SoftGlassShader.activitySource()).also {
                shader = it
                appliedGlassProfile = null
            }
            if (appliedGlassProfile != glass || appliedGlassRole != role || appliedGlassDark != dark) {
                SoftGlassShader.applyProfile(effect, glass, role, dark, 1f, 320f, 212f, fullMix = true)
                appliedGlassProfile = glass
                appliedGlassRole = role
                appliedGlassDark = dark
            }
            val source = if (cachedFrameImage === frame.image && cachedFrameShader != null) {
                cachedFrameShader!!
            } else {
                BitmapShader(frame.image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                    cachedFrameImage = frame.image
                    cachedFrameShader = it
                }
            }
            sourceMatrix.setTranslate(-l, -t)
            source.setLocalMatrix(sourceMatrix)
            effect.setInputShader(SoftGlassShader.INPUT, source)
            val width = r - l
            val height = b - t
            shapeData[2] = width * .5f
            shapeData[3] = height * .5f
            shapeData[4] = shapeData[2]
            shapeData[5] = shapeData[3]
            shapeData[6] = if (circle) minOf(shapeData[4], shapeData[5]) else radius
            effect.setFloatUniform("u_size", width, height)
            effect.setFloatUniform("u_commonArray", shapeData)
            val save = c.save()
            try {
                c.translate(l, t)
                paint.shader = effect
                paint.alpha = (255f * strength).toInt()
                c.drawRoundRect(0f, 0f, width, height, radius, radius, paint)
            } finally {
                paint.shader = null
                paint.alpha = 255
                c.restoreToCount(save)
            }
        }.onFailure {
            hasRenderer = false
            Log.w("CPI.ShadeGlassPreview", "Soft glass renderer unavailable", it)
        }
    }

    private fun label(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float = 12f,
        solid: Boolean = false,
        center: Boolean = false,
    ) {
        paint.color = if (dark && !solid) Color.WHITE else 0xff20232e.toInt()
        paint.textSize = size
        paint.textAlign = if (center) Paint.Align.CENTER else Paint.Align.LEFT
        c.drawText(value, x, y, paint)
    }

    private fun drawSystemIcon(c: Canvas, resId: Int, cx: Float, cy: Float, size: Float, solid: Boolean = false) {
        val drawable = iconCache.get(resId) ?: ContextCompat.getDrawable(context, resId)?.mutate()?.also {
            iconCache.put(resId, it)
        } ?: return
        drawable.setTint(if (dark && !solid) Color.WHITE else 0xff20232e.toInt())
        val half = (size * .5f).toInt()
        drawable.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        drawable.draw(c)
    }

    private fun control(c: Canvas, f: ShadeGlassRenderer.Frame) {
        plate(c, f, Component.MEDIA, 14f, 14f, 148f, 100f, 20f)
        paint.color = if (dark) 0x33FFFFFF else 0x1F000000
        c.drawRoundRect(24f, 24f, 54f, 54f, 8f, 8f, paint)
        drawSystemIcon(c, android.R.drawable.ic_media_play, 39f, 39f, 18f)
        label(c, musicLabel, 62f, 43f, 12f)
        drawSystemIcon(c, android.R.drawable.ic_media_previous, 66f, 68f, 14f)
        drawSystemIcon(c, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, 96f, 68f, 16f)
        drawSystemIcon(c, android.R.drawable.ic_media_next, 126f, 68f, 14f)
        paint.color = if (dark) 0x38FFFFFF else 0x26000000
        c.drawRoundRect(26f, 84f, 136f, 88f, 2f, 2f, paint)
        paint.color = if (dark) Color.WHITE else 0xff20232e.toInt()
        c.drawRoundRect(26f, 84f, 26f + 110f * progress, 88f, 2f, 2f, paint)

        plate(c, f, Component.ROUND, 164f, 14f, 215f, 65f, 26f, circle = true)
        drawSystemIcon(c, android.R.drawable.ic_menu_compass, 164f + 25.5f, 39.5f, 22f)
        plate(c, f, Component.ROUND, 237f, 14f, 288f, 65f, 26f, circle = true)
        drawSystemIcon(c, android.R.drawable.ic_lock_silent_mode_off, 237f + 25.5f, 39.5f, 22f)
        plate(c, f, Component.LARGE, 16f, 108f, 148f, 148f, 20f)
        label(c, wifiLabel, 30f, 133f)
        plate(c, f, Component.LARGE, 16f, 158f, 148f, 198f, 20f)
        label(c, dataLabel, 30f, 183f)

        for (i in 0..1) {
            val component = if (i == 0) Component.BRIGHTNESS else Component.VOLUME
            val x = 164f + 57 * i
            plate(c, f, component, x, 77f, x + 44f, 194f, 22f)
            val level = if (i == 0) progress else .35f
            val save = c.save()
            c.clipRect(x, 194f - 117 * level, x + 44f, 194f)
            paint.color = 0xfff2f6ff.toInt()
            c.drawRoundRect(x, 77f, x + 44f, 194f, 22f, 22f, paint)
            c.restoreToCount(save)
            bounds.set(x, 77f, x + 44f, 194f)
            drawOutline(c, 22f)
            drawSystemIcon(
                c,
                if (i == 0) android.R.drawable.ic_menu_day else android.R.drawable.ic_lock_silent_mode_off,
                x + 22f,
                173f,
                18f,
                solid = true,
            )
        }
        plate(c, f, Component.OTHER_TILE, 274f, 99f, 309f, 134f, 18f, circle = true)
        drawSystemIcon(c, android.R.drawable.ic_menu_manage, 291.5f, 116.5f, 18f)
    }

    private fun notifications(c: Canvas, f: ShadeGlassRenderer.Frame) {
        plate(c, f, Component.EXPANDED, 13f, 13f, 307f, 97f, 18f)
        label(c, expandedLabel, 27f, 36f, 13f)
        label(c, bodyLabel, 27f, 55f, 11f)
        plate(c, f, Component.ACTION, 26f, 65f, 105f, 88f, 12f)
        label(c, replyLabel, 66f, 81f, 11f, center = true)
        plate(c, f, Component.ACTION, 114f, 65f, 222f, 88f, 12f)
        label(c, readLabel, 168f, 81f, 11f, center = true)
        plate(c, f, Component.COMPACT, 13f, 103f, 307f, 143f, 16f)
        label(c, messageLabel, 27f, 128f, 13f)
        plate(c, f, Component.GROUP, 13f, 149f, 307f, 189f, 16f)
        label(c, groupLabel, 27f, 174f, 13f)
        plate(c, f, Component.CLEAR, 138f, 181f, 182f, 205f, 12f)
        label(c, "×", 160f, 200f, 20f, center = true)
    }
}
