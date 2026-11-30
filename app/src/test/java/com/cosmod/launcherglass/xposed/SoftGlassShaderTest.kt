package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftGlassShaderTest {
    private fun stockShader(producesMask: Boolean) = """
        uniform shader uniBDFBitmap;
        uniform float u_commonArray[8];
        half4 main(float2 position) {
            half4 outputCol = half4(uniBDFBitmap.eval(mapCoords).rgb, 1.0);
            ShapeResult shapeResult = ShapeResult(0.0, 1.0);
            ${if (producesMask) "return outputCol*shape;" else "return outputCol;"}
        }
    """.trimIndent()

    @Test
    fun externallyClippedPlatesUseTheMaterialWithoutAnInternalMask() {
        val source = checkNotNull(SoftGlassShader.extend(stockShader(false)))
        assertTrue(SoftGlassShader.owns(source))
        assertTrue(source.contains("u_size.y*.5), false);"))
        assertTrue(source.contains("return outputCol;"))
        assertFalse(source.contains("false || onbPanelSurface.x"))
    }

    @Test
    fun nativeRoundedPlatesKeepTheExistingMaskAndDistanceField() {
        val source = checkNotNull(SoftGlassShader.extend(stockShader(true)))
        assertTrue(source.contains("matrixScale, shapeResult.sdf, true);"))
        assertTrue(source.contains("return outputCol*shape;"))
        assertFalse(source.contains("u_commonArray[6] > .5"))
    }
}
