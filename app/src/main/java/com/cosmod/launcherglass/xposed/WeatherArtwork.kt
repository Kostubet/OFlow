package com.cosmod.launcherglass.xposed

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.view.View
import androidx.annotation.RequiresApi
import java.util.WeakHashMap

/** Continues the artwork into the inset bands while retaining the native silhouette. */
@RequiresApi(33)
internal object WeatherArtwork {
    class Recording(val node: RenderNode, val canvas: Canvas)

    private class Card {
        val node = RenderNode("OFlow.weather")
        val shader = RuntimeShader(SHADER)
        val lastBounds = RectF()
        var lastInset = Float.NaN
        var lastProgress = Float.NaN
    }

    private val cards = WeakHashMap<View, Card>()

    fun begin(view: View, bounds: RectF, progress: Float): Recording? {
        if (view.width <= 0 || view.height <= 0 || bounds.isEmpty || progress <= 0f) return null
        val card = cards[view] ?: Card().also { cards[view] = it }
        val inset = (9.5f * view.resources.displayMetrics.density).coerceAtMost(bounds.height() * 0.1f)
        if (card.lastBounds != bounds || card.lastInset != inset || card.lastProgress != progress) {
            card.shader.setFloatUniform("bounds", bounds.left, bounds.top, bounds.right, bounds.bottom)
            card.shader.setFloatUniform("inset", inset)
            card.shader.setFloatUniform("weight", progress)
            card.node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(card.shader, "artwork"))
            card.lastBounds.set(bounds)
            card.lastInset = inset
            card.lastProgress = progress
        }
        card.node.setPosition(0, 0, view.width, view.height)
        return Recording(card.node, card.node.beginRecording())
    }

    private const val SHADER = """
        uniform shader artwork;
        uniform float4 bounds;
        uniform float inset;
        uniform float weight;

        half4 main(float2 p) {
            half4 original = artwork.eval(p);
            if (p.x < bounds.x || p.x >= bounds.z || p.y < bounds.y || p.y >= bounds.w ||
                original.a <= 0.0001) return original;
            float y = clamp(p.y, bounds.y + inset, bounds.w - inset);
            if (y == p.y) return original;
            half4 color = artwork.eval(float2(p.x, y));
            if (color.a <= 0.0001) return original;
            return half4(mix(original.rgb, color.rgb * (original.a / color.a), half(weight)), original.a);
        }
    """
}
