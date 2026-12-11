// From ONextBox 5e417d7, MiToverG422 and contributors. SPDX-License-Identifier: GPL-3.0-only
package com.cosmod.launcherglass.ui.onextbox

import com.cosmod.launcherglass.ui.ColorOs17ShadowEdgeShader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Floating bottom-bar material with vendor blur and shadows, using Canvas as a fallback. */
// High-API effects are guarded at creation and have a plain fallback.
@SuppressLint("NewApi")
internal class ColorOsBottomBarMaterialView(
    context: Context,
    darkTheme: Boolean,
    fallbackColor: Int,
    private val edgeOpacity: Float = 1f,
    nativeBlurEnabled: Boolean = true,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val colorOsEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (android.os.Build.VERSION.SDK_INT >= 29) blendMode = BlendMode.SRC_OVER
        }
    }
    private val colorOsEdgeShader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(ColorOs17ShadowEdgeShader) }.getOrNull()
    } else {
        null
    }

    private var darkTheme = darkTheme
    private var fallbackColor = fallbackColor
    private var nativeBlurEnabled = nativeBlurEnabled
    private var nativeBackgroundApplied = false
    private var nativeStrokeApplied = false
    private var materialInitialized = false
    private var nativeCornerRadius = Float.NaN
    private var cachedFallbackWidth = -1
    private var cachedFallbackHeight = -1
    private var cachedFallbackShader: LinearGradient? = null
    private var cachedFallbackEdgeShader: SweepGradient? = null

    init {
        fallbackEdgePaint.alpha = (255 * edgeOpacity).roundToInt()
        colorOsEdgePaint.alpha = (255 * edgeOpacity).roundToInt()
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(
                    0,
                    0,
                    view.width,
                    view.height,
                    min(view.width, view.height) / 2f,
                )
            }
        }
        background = ColorDrawable(Color.TRANSPARENT)
    }

    fun updateAppearance(
        darkTheme: Boolean,
        fallbackColor: Int,
        nativeBlurEnabled: Boolean = this.nativeBlurEnabled,
    ) {
        if (this.darkTheme == darkTheme &&
            this.fallbackColor == fallbackColor &&
            this.nativeBlurEnabled == nativeBlurEnabled
        ) return
        this.darkTheme = darkTheme
        this.fallbackColor = fallbackColor
        this.nativeBlurEnabled = nativeBlurEnabled
        cachedFallbackShader = null
        cachedFallbackEdgeShader = null
        updateColorOsEdgeShader(width.toFloat(), height.toFloat())
        applyColorOsMaterial()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyShadowClipExpansion()
        applyColorOsMaterial()
    }

    override fun onDetachedFromWindow() {
        clearBackgroundRenderEffect()
        materialInitialized = false
        nativeCornerRadius = Float.NaN
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateColorOsEdgeShader(width.toFloat(), height.toFloat())
        invalidateOutline()
        if (!materialInitialized) {
            applyColorOsMaterial()
        } else {
            if (nativeStrokeApplied) updateMaterialCorner()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        if (!nativeBackgroundApplied) {
            drawFallbackMaterial(canvas)
        }
        val edgeShader = colorOsEdgeShader
        if (!nativeStrokeApplied && canvas.isHardwareAccelerated && edgeShader != null) {
            colorOsEdgePaint.shader = edgeShader
            canvas.drawPaint(colorOsEdgePaint)
            colorOsEdgePaint.shader = null
        } else if (!nativeStrokeApplied) {
            drawFallbackEdge(canvas)
        }
    }

    private fun applyColorOsMaterial() {
        if (!isAttachedToWindow || width <= 0 || height <= 0) return

        // ColorOS installs the transparent state background before setting the background
        // RenderEffect. Replacing it afterwards can discard the vendor RenderNode state.
        background = ColorDrawable(Color.TRANSPARENT)
        nativeBackgroundApplied = if (nativeBlurEnabled) {
            applyBackgroundRenderEffect()
        } else {
            clearBackgroundRenderEffect()
            false
        }
        // ColorOS's RenderNode stroke is substantially dimmer than drawing its source alpha
        // directly into a Canvas shader. Prefer the same native path used by MMS; the custom
        // shader remains only as a fallback for non-ColorOS builds.
        nativeStrokeApplied = applyMaterialStrokeAndCorner()
        clipToOutline = !nativeStrokeApplied
        applyBottomBarShadow()
        materialInitialized = true
        invalidateOutline()
        invalidate()
    }

    private fun applyBackgroundRenderEffect(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        // Original bottom-bar preset, now also shared by search and toolbar buttons.
        val colorLayer1 = ColorOsToolbarGlass.firstTint(darkTheme)
        val blendModeLayer1 = if (darkTheme) BlendMode.OVERLAY else BlendMode.COLOR_DODGE
        val colorLayer2 = ColorOsToolbarGlass.luminosityTint(darkTheme)
        val blendModeLayer2 = BlendMode.LUMINOSITY
        val blur = RenderEffect.createBlurEffect(
            ColorOsToolbarGlass.BlurRadiusPx, ColorOsToolbarGlass.BlurRadiusPx, Shader.TileMode.MIRROR,
        )
        val firstLayer = RenderEffect.createColorFilterEffect(
            BlendModeColorFilter(colorLayer1, blendModeLayer1),
            blur,
        )
        val material = RenderEffect.createColorFilterEffect(
            BlendModeColorFilter(colorLayer2, blendModeLayer2),
            firstLayer,
        )
        return OplusMaterialCompat.setBackgroundRenderEffect(this, material)
    }

    private fun applyMaterialStrokeAndCorner(): Boolean {
        // TYPE_FRAMEWORK_CAPSULE_3, exactly as BaseBottomFloatingMenuView.V() applies it in MMS.
        val shadowFadeIn = if (darkTheme) 0.03f else 0.1f
        val edgeAlpha = (if (darkTheme) 0.8f else 0.25f) * edgeOpacity
        val radius = min(width, height) / 2f
        val cornerOk = OplusMaterialCompat.setCornerParams(this, radius, 1f)
        val edgeOk = OplusMaterialCompat.setEdgeParams(this, 1, 2.5f * density, edgeAlpha)
        val shadowOk = OplusMaterialCompat.setShadowParams(this, 1, 1f, shadowFadeIn, 1f)
        if (!cornerOk || !edgeOk || !shadowOk) return false
        nativeCornerRadius = radius
        return true
    }

    private fun updateMaterialCorner() {
        val radius = min(width, height) / 2f
        if (radius == nativeCornerRadius) return
        if (OplusMaterialCompat.setCornerParams(this, radius, 1f)) {
            nativeCornerRadius = radius
        }
    }

    private fun updateColorOsEdgeShader(width: Float, height: Float) {
        val shader = colorOsEdgeShader ?: return
        if (width <= 0f || height <= 0f) return

        val radius = min(width, height) / 2f
        shader.setFloatUniform(
            "u_commonArray",
            floatArrayOf(
                width,
                height,
                0f,
                0f,
                width,
                height,
                radius,
                radius,
                radius,
                radius,
                1f,
                1f,
            ),
        )

        // BaseBottomFloatingMenuView's drawable ShadowEdge fallback uses CAPSULE_12.
        val densityScale = max(1f, density) * 0.34f
        val normalizedWidth = max(1f, width) / densityScale
        val normalizedHeight = max(1f, height) / densityScale
        val lineScale = (2f * density) / 8f
        val nearStart = max(2f * lineScale, 2f)
        val nearEnd = nearStart + max(6f * lineScale, 2f)
        val farStart = max(2f * lineScale, 2f)
        val farEnd = farStart + max(3f * lineScale, 2f)
        val nearFade = mapColorOsEdgeFade(
            start = 0.2f,
            extent = 0.4f,
            normalizedWidth = normalizedWidth,
            normalizedHeight = normalizedHeight,
        )
        val farFade = mapColorOsEdgeFade(
            start = 0.15f,
            extent = 0.35f,
            normalizedWidth = normalizedWidth,
            normalizedHeight = normalizedHeight,
        )
        val edgeAlpha = if (darkTheme) 0.15f else 0.8f
        shader.setFloatUniform(
            "u_edgeArray",
            floatArrayOf(
                1f,
                1f,
                1f,
                nearStart,
                nearEnd,
                farStart,
                farEnd,
                0.7f * edgeAlpha,
                edgeAlpha,
                nearFade.first,
                nearFade.second,
                farFade.first,
                farFade.second,
                0f,
                4f,
                0.8f,
            ),
        )
        shader.setFloatUniform("u_shadow", 0f)
        shader.setFloatUniform("u_shadowArray", FloatArray(16))
        shader.setFloatUniform("u_edge", 1f)
        invalidate()
    }

    private fun mapColorOsEdgeFade(
        start: Float,
        extent: Float,
        normalizedWidth: Float,
        normalizedHeight: Float,
    ): Pair<Float, Float> {
        val styleWidth = 400f
        val styleHeight = 100f
        val stylePerimeter = (styleWidth + styleHeight) * 2f
        val actualPerimeter = (normalizedWidth + normalizedHeight) * 2f
        val total = start + extent
        val stylePosition = total * stylePerimeter
        val mappedStart: Float
        val mappedExtent: Float
        if (stylePosition > styleWidth) {
            val styleExtent = extent * stylePerimeter
            mappedStart = ((stylePosition - styleWidth) + normalizedWidth - styleExtent) /
                actualPerimeter
            mappedExtent = styleExtent / actualPerimeter
        } else if (total <= 0f) {
            mappedStart = start
            mappedExtent = extent
        } else {
            val remaining = styleWidth - stylePosition
            val mappedTotal = (normalizedWidth - remaining) / actualPerimeter
            mappedStart = start * mappedTotal / total
            mappedExtent = extent * mappedTotal / total
        }
        return mappedStart to (mappedStart + mappedExtent)
    }

    private fun applyShadowClipExpansion() {
        OplusMaterialCompat.setShadowClippingEnabled(this, true)

        var ancestor = parent
        var remainingLevels = 4
        var directParent = true
        while (ancestor is ViewGroup && remainingLevels-- > 0) {
            if (directParent) {
                ancestor.clipChildren = false
                directParent = false
            }
            ancestor.clipToPadding = false
            // COUIBottomFloatingNavigationBar expands the upper clip by 120 render pixels.
            OplusMaterialCompat.setClipExpandSize(ancestor, 0, 120, 0, 0)
            if (ancestor.id == android.R.id.content) break
            ancestor = ancestor.parent
        }
    }

    private fun applyBottomBarShadow() {
        // ShadowUtils level 7 (caustic-down), used by BaseBottomFloatingMenuView.L().
        elevation = 24f * density
        val standardShadowColor = Color.argb(45, 0, 0, 0)
        outlineAmbientShadowColor = standardShadowColor
        outlineSpotShadowColor = standardShadowColor

        OplusMaterialCompat.applyCausticShadow(
            view = this,
            color = 0x42FFFFFF,
            layoutBottom = (4.899994f * density).roundToInt(),
            radius = 10.399994f * density,
            offsetX = 0.6f,
            offsetY = 0.6f,
            p3 = 18f,
            p4 = 0.45f,
            p5 = 0.6f,
        )

        OplusMaterialCompat.setOverrideLightSourceGeometry(
            this,
            -1f,
            -320f * density,
            0f,
            1600f * density,
            0f,
        )
    }

    private fun clearBackgroundRenderEffect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !nativeBackgroundApplied) return
        OplusMaterialCompat.setBackgroundRenderEffect(this, null)
        nativeBackgroundApplied = false
    }

    private fun ensureFallbackShaders() {
        if (cachedFallbackWidth == width && cachedFallbackHeight == height &&
            cachedFallbackShader != null && cachedFallbackEdgeShader != null
        ) {
            return
        }
        cachedFallbackWidth = width
        cachedFallbackHeight = height
        val surfaceColor = Color.argb(
            ColorOsToolbarGlass.FallbackAlpha,
            Color.red(fallbackColor), Color.green(fallbackColor), Color.blue(fallbackColor),
        )
        cachedFallbackShader = LinearGradient(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            intArrayOf(
                blendColor(surfaceColor, Color.WHITE, if (darkTheme) 0.035f else 0.12f),
                surfaceColor,
                blendColor(surfaceColor, Color.BLACK, if (darkTheme) 0.10f else 0.04f),
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        val strong = if (darkTheme) 0x26FFFFFF else 0xCCFFFFFF.toInt()
        val soft = if (darkTheme) 0x0AFFFFFF else 0x24000000
        cachedFallbackEdgeShader = SweepGradient(
            width / 2f,
            height / 2f,
            intArrayOf(soft, strong, Color.TRANSPARENT, soft, strong, soft),
            floatArrayOf(0f, 0.13f, 0.38f, 0.62f, 0.83f, 1f),
        )
    }

    private fun drawFallbackMaterial(canvas: Canvas) {
        ensureFallbackShaders()
        val radius = min(width, height) / 2f
        fallbackPaint.shader = cachedFallbackShader
        canvas.drawRoundRect(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            radius,
            radius,
            fallbackPaint,
        )
        fallbackPaint.shader = null
    }

    private fun drawFallbackEdge(canvas: Canvas) {
        ensureFallbackShaders()
        val inset = fallbackEdgePaint.strokeWidth / 2f
        val radius = min(width, height) / 2f - inset
        fallbackEdgePaint.shader = cachedFallbackEdgeShader
        canvas.drawRoundRect(
            inset,
            inset,
            width - inset,
            height - inset,
            radius,
            radius,
            fallbackEdgePaint,
        )
        fallbackEdgePaint.shader = null
    }

    private fun blendColor(base: Int, overlay: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        return Color.argb(
            Color.alpha(base),
            (Color.red(base) + (Color.red(overlay) - Color.red(base)) * t).roundToInt(),
            (Color.green(base) + (Color.green(overlay) - Color.green(base)) * t).roundToInt(),
            (Color.blue(base) + (Color.blue(overlay) - Color.blue(base)) * t).roundToInt(),
        )
    }
}
