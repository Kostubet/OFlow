package com.cosmod.launcherglass.xposed

import android.graphics.*
import android.util.SparseArray

/** Lightweight finish: a dark upper face and a luminous lower bevel, like the timer card. */
internal object GlassFrame {
    private val scratchRect = ThreadLocal.withInitial { RectF() }
    private val scratchPath = ThreadLocal.withInitial { Path() }
    private val scratchPaint = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val scratchMatrix = ThreadLocal.withInitial { Matrix() }
    private val dockRimShaders = SparseArray<LinearGradient>()
    private val shadeShaders = SparseArray<LinearGradient>()
    private val glowShaders = SparseArray<LinearGradient>()
    private val rimShaders = SparseArray<LinearGradient>()
    private val dockFillUnit = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(0x22ffffff, 0x08ffffff, 0x16ffffff),
        floatArrayOf(0f, .5f, 1f),
        Shader.TileMode.CLAMP,
    )

    private fun dockRimShader(alpha: Int): LinearGradient = synchronized(dockRimShaders) {
        dockRimShaders.get(alpha) ?: LinearGradient(
            0f, 0f, 1f, 1f,
            intArrayOf(Color.argb(alpha, 255, 255, 255), Color.argb(alpha / 6, 255, 255, 255), Color.argb(alpha / 2, 255, 255, 255)),
            floatArrayOf(0f, .55f, 1f),
            Shader.TileMode.CLAMP,
        ).also { dockRimShaders.put(alpha, it) }
    }

    private fun shadeShader(alphaFull: Int, alphaMid: Int): LinearGradient {
        val key = (alphaFull shl 8) or alphaMid
        return synchronized(shadeShaders) {
            shadeShaders.get(key) ?: LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(Color.argb(alphaFull, 0, 0, 0), Color.argb(alphaMid, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, .6f, 1f),
                Shader.TileMode.CLAMP,
            ).also { shadeShaders.put(key, it) }
        }
    }

    private fun glowShader(alpha: Int): LinearGradient = synchronized(glowShaders) {
        glowShaders.get(alpha) ?: LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(alpha, 222, 232, 213)),
            floatArrayOf(0f, .65f, 1f),
            Shader.TileMode.CLAMP,
        ).also { glowShaders.put(alpha, it) }
    }

    private fun rimShader(topAlpha: Int, midAlpha: Int, botAlpha: Int): LinearGradient {
        val key = (topAlpha shl 16) or (midAlpha shl 8) or botAlpha
        return synchronized(rimShaders) {
            rimShaders.get(key) ?: LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(Color.argb(topAlpha, 255, 255, 255), Color.argb(midAlpha, 255, 255, 255), Color.argb(botAlpha, 235, 244, 227)),
                floatArrayOf(0f, .45f, 1f),
                Shader.TileMode.CLAMP,
            ).also { rimShaders.put(key, it) }
        }
    }

    fun dock(canvas: Canvas, bounds: Rect, radius: Float, rim: Int, dp: Float) {
        if (bounds.isEmpty) return
        val rect = scratchRect.get()!!.apply { set(bounds) }
        val path = scratchPath.get()!!.apply {
            rewind()
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        val paint = scratchPaint.get()!!.apply {
            reset()
            isAntiAlias = true
        }
        val matrix = scratchMatrix.get()!!
        val save = canvas.save()
        try {
            canvas.clipPath(path)
            matrix.setScale(1f, rect.height().coerceAtLeast(1f))
            matrix.postTranslate(0f, rect.top)
            dockFillUnit.setLocalMatrix(matrix)
            paint.style = Paint.Style.FILL
            paint.shader = dockFillUnit
            canvas.drawRect(rect, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * dp
            val alpha = (rim.coerceIn(0, 100) * 1.5f).toInt()
            val rimGradient = dockRimShader(alpha)
            matrix.setScale(rect.width().coerceAtLeast(1f), rect.height().coerceAtLeast(1f))
            matrix.postTranslate(rect.left, rect.top)
            rimGradient.setLocalMatrix(matrix)
            paint.shader = rimGradient
            canvas.drawPath(path, paint)
        } finally {
            paint.shader = null
            canvas.restoreToCount(save)
        }
    }

    fun draw(canvas: Canvas, bounds: Rect, radius: Float, shade: Int, glow: Int, rim: Int, path: Path? = null) {
        if (bounds.isEmpty) return
        val rect = scratchRect.get()!!.apply { set(bounds) }
        val shape = path ?: scratchPath.get()!!.apply {
            rewind()
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        val paint = scratchPaint.get()!!.apply {
            reset()
            isAntiAlias = true
        }
        val matrix = scratchMatrix.get()!!
        matrix.setScale(1f, rect.height().coerceAtLeast(1f))
        matrix.postTranslate(0f, rect.top)
        val save = canvas.save()
        try {
            canvas.clipPath(shape)
            fun alpha(percent: Int, scale: Float) = ((percent.coerceIn(0, 100) / 100f) * 255 * scale).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            val sShader = shadeShader(alpha(shade, 1f), alpha(shade, .62f))
            sShader.setLocalMatrix(matrix)
            paint.shader = sShader
            canvas.drawRect(rect, paint)
            val gShader = glowShader(alpha(glow, .45f))
            gShader.setLocalMatrix(matrix)
            paint.shader = gShader
            canvas.drawRect(rect, paint)
            paint.style = Paint.Style.STROKE
            // Stroke is clipped to the inside, keeping it within the photo's mask.
            paint.strokeWidth = (minOf(rect.width(), rect.height()) * .012f).coerceIn(1.5f, 4f)
            val rShader = rimShader(alpha(rim, .22f), alpha(rim, .12f), alpha(rim, 1f))
            rShader.setLocalMatrix(matrix)
            paint.shader = rShader
            canvas.drawPath(shape, paint)
        } finally {
            paint.shader = null
            canvas.restoreToCount(save)
        }
    }
}
