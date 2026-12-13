package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGenieProjectionTest {
    @Test
    fun projectedIconKeepsItsAnchorEvenWithAnOffsetCrop() {
        val deformation = AppWindowDeformation(.14f, .08f, .72f, 1.16f, .38f, .57f)
        val matrix = FloatArray(16)
        assertTrue(deformation.writeCenteredMatrix(matrix, 48f, 67f, 136f, 98f))
        val x = 116f
        val y = 116f
        val w = matrix[13] * y + matrix[15]
        assertEquals(x, (x + matrix[1] * y + matrix[3]) / w, .001f)
        assertEquals(y, (matrix[5] * y + matrix[7]) / w, .001f)
        assertNotEquals(0f, matrix[13], .0001f)
    }

    @Test
    fun aSmallIconReceivesTheSameGraduatedTaperAndKeepsItsCenter() {
        val deformation = AppWindowDeformation(.08f, -.06f, .72f, 1.16f, .38f, .57f)
        val matrix = FloatArray(16)
        val left = 96f
        val top = 170f
        val size = 30f
        fun x(x: Float, y: Float) = (x + matrix[1] * y + matrix[3]) / (matrix[13] * y + matrix[15])
        for (weight in listOf(1f, .5f, 0f)) {
            assertTrue(deformation.writeCenteredMatrix(matrix, left, top, size, size, weight))
            val topWidth = x(left + size, top) - x(left, top)
            val bottomWidth = x(left + size, top + size) - x(left, top + size)
            assertEquals(size * (1f + (.72f - 1f) * weight), topWidth, .0001f)
            assertEquals(size * (1f + (1.16f - 1f) * weight), bottomWidth, .0001f)
            assertEquals(left + size / 2, x(left + size / 2, top + size / 2), .0001f)
            if (weight == 0f) assertEquals(left, x(left, top), .0001f)
        }
    }
}
