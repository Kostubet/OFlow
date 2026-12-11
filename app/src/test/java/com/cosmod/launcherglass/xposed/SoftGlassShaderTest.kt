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
        assertTrue(source.contains("cpiControlSurface() ? shapeResult.sdf : max("))
        assertTrue(source.contains("u_size.y*.5), cpiControlSurface());"))
        assertTrue(source.contains("return outputCol;"))
        assertFalse(source.contains("false || onbPanelSurface.x"))
    }

    @Test
    fun nativeRoundedPlatesKeepTheExistingMaskAndDistanceField() {
        val source = checkNotNull(SoftGlassShader.extend(stockShader(true)))
        assertTrue(source.contains("matrixScale, shapeResult.sdf, true);"))
        assertTrue(source.contains("return outputCol*shape;"))
        assertTrue(source.contains("cpiShadeAppearance.y < .5 || u_commonArray[6] > .5 || onbPanelSurface.x >= 2.0"))
    }

    @Test
    fun nativeTileMixUsesTheAnimatedNativeTintOnlyWhenTheShaderExposesIt() {
        val stock = stockShader(true)
        val withTint = stock.replace("ShapeResult shapeResult", "half4 inputColor = getColor(rectData);\n    ShapeResult shapeResult")
        val extended = checkNotNull(SoftGlassShader.extend(withTint))
        assertTrue(extended.contains("smoothstep(.18,.65,inputColor.a)"))
        assertTrue(extended.contains("tileTint*max(onbOptics.x,keepWhite)"))
        assertFalse(extended.contains("float3(.94)"))
        assertFalse(checkNotNull(SoftGlassShader.extend(stock)).contains("inputColor"))
    }

    @Test
    fun controlLensUsesDisplacedBackdropSamplesInBothRenderingPaths() {
        val sources = listOf(SoftGlassShader.activitySource(), checkNotNull(SoftGlassShader.extend(stockShader(true))))
        for (source in sources) {
            assertTrue(source.contains("onbPanelSurface.x == 1.0 || onbPanelSurface.x == 9.0"))
            assertTrue(source.contains("if (cpiControlSurface() && cpiMaterialStyle != 1.0)"))
            assertTrue(source.contains("onbRefract(uv,scale,displacement,center)"))
            assertTrue(source.contains("onbSample(uv,scale,displacement+axis,color)"))
        }
    }

    @Test
    fun preservingWhiteDoesNotFlattenColoredTileFills() {
        val source = SoftGlassShader.activitySource()
        assertTrue(source.contains("step(.94,neutral) * smoothstep(.70,1.0,cpiTileTone.y)"))
        assertTrue(source.contains("max(stockWhite,onbKeepWhite * smoothstep(.89,.99,neutral))"))
        assertTrue(source.contains("mix(.66,.16*whiteRim,keepWhite)"))
    }

    @Test
    fun activeWhiteControlTilesPreserveStockWhiteBeforeControlGlassMaterial() {
        val sources = listOf(SoftGlassShader.activitySource(), checkNotNull(SoftGlassShader.extend(stockShader(true))))
        for (source in sources) {
            val preserveIndex = source.indexOf("if (onbPreservesWhite(stock)) return stock;")
            val controlIndex = source.indexOf("if (cpiControlSurface() && cpiMaterialStyle != 1.0)")
            assertTrue("Expected onbPreservesWhite guard", preserveIndex >= 0)
            assertTrue("Expected cpiControlGlass branch", controlIndex >= 0)
            assertTrue("Expected onbPreservesWhite before cpiControlGlass", preserveIndex < controlIndex)
        }
    }
}
