package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class DarkIconPlateTest {
    @Test
    fun blurKeepsTheSameOverallPlateOpacity() {
        for (alpha in 0..255) {
            for (blur in listOf(0, 25, 50, 75, 100)) {
                val layers = DarkIconPlate.layers(alpha, blur)
                val composed = layers.tintAlpha + layers.backdropAlpha * (1 - layers.tintAlpha / 255f)
                assertEquals(alpha, composed.roundToInt())
            }
        }
    }

    @Test
    fun fullBlurIsVisibleAtDefaultPlateOpacity() {
        assertEquals(DarkIconPlate.Layers(255, 0), DarkIconPlate.layers(255, 0))
        val blurred = DarkIconPlate.layers(255, 100)
        assertTrue(blurred.tintAlpha < 255)
        assertEquals(255, blurred.backdropAlpha)
        assertEquals(DarkIconPlate.Layers(0, 0), DarkIconPlate.layers(0, 100))
    }
}
