package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

class LiquidGlassMathTest {

    private fun originalOnbHeight(x: Double, power: Double = 3.8): Double {
        val clamped = x.coerceIn(0.0, 1.0)
        val t = 0.5 + 0.5 * sqrt(clamped)
        val smoothHeight = 2.0 * t * t * t * (t * (t * 6.0 - 15.0) + 10.0) - 1.0
        return 1.0 - (1.0 - smoothHeight).coerceIn(0.0, 1.0).pow(power)
    }

    private fun analyticalOnbHeightSlope(inset: Double, reach: Double): Triple<Double, Double, Double> {
        val u = (inset / reach).coerceIn(0.0, 1.0)
        val r = sqrt(u)
        val t = 0.5 + 0.5 * r
        val smoothHeight = 2.0 * t * t * t * (t * (t * 6.0 - 15.0) + 10.0) - 1.0
        val q = (1.0 - smoothHeight).coerceIn(0.0, 1.0)
        val q28 = if (q > 0.0) q.pow(2.8) else 0.0
        val depth = 1.0 - q28 * q
        val omt = 1.0 - t
        val slope = 57.0 * q28 * t * t * omt * omt / max(r, sqrt(0.5 / max(reach, 1.0)))
        return Triple(depth, slope, q)
    }

    @Test
    fun `analytical onbHeightSlope matches original depth reflection and slope`() {
        val reach = 48.0
        val eps = 1e-4
        for (i in 1 until 48) {
            val inset = i.toDouble()
            val expectedDepth = originalOnbHeight(inset / reach, 3.8)
            val expectedReflection = (1.0 - expectedDepth).coerceAtLeast(0.0).pow(1.0 / 3.8)
            val exactSlope = reach * (originalOnbHeight((inset + eps) / reach) - originalOnbHeight((inset - eps) / reach)) / (2.0 * eps)

            val (depth, slope, q) = analyticalOnbHeightSlope(inset, reach)
            assertEquals("Depth mismatch at inset=$inset", expectedDepth, depth, 1e-6)
            assertEquals("Reflection identity mismatch at inset=$inset", expectedReflection, q, 5e-5)
            assertEquals("Analytical slope mismatch at inset=$inset", exactSlope, slope, max(1e-3, exactSlope * 1e-3))

            if (i in 5..46) {
                val coarseSlope = 0.5 * reach * (originalOnbHeight((inset + 1.0) / reach) - originalOnbHeight((inset - 1.0) / reach))
                assertTrue(
                    "Interior slope ($slope) drifted from finite difference ($coarseSlope) at inset=$inset",
                    abs(slope - coarseSlope) < max(0.06, coarseSlope * 0.08),
                )
            }
        }
    }

    @Test
    fun `computeLensMargin stays tightly bounded even at extreme distortion`() {
        val edge = 200
        val radius = 24f
        val scale = 0.86f
        val density = 3.5f

        val normal = AlertGlassLens.computeLensMargin(edge, distortion = 80, heightScale = 1f, radius = radius, scale = scale, density = density, frosted = false)
        val extreme = AlertGlassLens.computeLensMargin(edge, distortion = 300, heightScale = 1.6f, radius = radius, scale = scale, density = density, frosted = false)
        val frosted = AlertGlassLens.computeLensMargin(edge, distortion = 300, heightScale = 1.6f, radius = radius, scale = scale, density = density, frosted = true)

        val upperBound = ceil(edge * 0.36f + 2.25f * radius + max(4f, 2f * scale * density)).toInt()
        assertTrue("Extreme distortion margin ($extreme) should not exceed $upperBound", extreme <= upperBound)
        assertTrue("Normal distortion margin ($normal) should be <= extreme ($extreme)", normal <= extreme)
        assertTrue("Frosted margin ($frosted) should skip warp padding", frosted < normal)
        assertTrue("Frosted margin should match 2.25*r + pad", frosted == ceil(2.25f * radius + max(4f, 2f * scale * density)).toInt())
    }

    @Test
    fun `shader sources retain required AGSL uniforms and analytical helpers`() {
        val extended = checkNotNull(
            SoftGlassShader.extend(
                """
                uniform shader uniBDFBitmap;
                uniform float u_commonArray[8];
                half4 main(float2 position) {
                    half4 outputCol = half4(uniBDFBitmap.eval(mapCoords).rgb, 1.0);
                    ShapeResult shapeResult = ShapeResult(0.0, 1.0);
                    return outputCol*shape;
                }
                """.trimIndent(),
            ),
        )
        assertTrue(extended.contains("float q28 = qH > 0.0 ? pow(qH, 2.8) : 0.0;"))
        assertTrue(extended.contains("if (amount == 0.0)"))

        val shaderFields = (LiquidGlassShader::class.java.declaredFields.toList() +
            LiquidGlassShader::class.java.declaredClasses.flatMap { it.declaredFields.toList() })
            .filter { it.type == String::class.java && java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
            .mapNotNull { it.get(null) as? String }
            .joinToString("\n")
        assertTrue(shaderFields.contains("hasColorMatrix"))
        assertTrue("nativeBase" !in shaderFields)
        assertTrue(shaderFields.contains("uniform float blurPx;"))
        assertTrue("mask.eval(xy).a" in shaderFields)
        assertTrue(shaderFields.contains("sampleBackdrop("))
        assertTrue(shaderFields.contains("sampleBackdropFast("))
        assertTrue(shaderFields.contains("sampleLifted("))
        assertTrue("nativeOpticalMask" !in shaderFields)
        assertTrue(shaderFields.contains("lensSampleWithShoulder"))
        assertTrue(shaderFields.contains("softLensWithShoulder"))
        assertTrue(shaderFields.contains("float3 onbHeightSlope(float inset, float reach)"))
        val plate = SoftGlassShader.activitySource()
        assertTrue("cpiNativeLensAlpha" !in plate)
        assertTrue("cpiEngineBlur" in plate)
        assertEquals(min(1, 2), 1)
    }
}
