package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlexibleGridContentMotionTest {
    @Test
    fun eachSupportedShapeKeepsItsOwnGeometry() {
        val widths = intArrayOf(186, 414, 186, 414)
        val heights = intArrayOf(186, 186, 414, 414)
        val weights = FloatArray(widths.size)
        for (i in widths.indices) {
            FlexibleGridContentMotion.shapeWeights(widths[i], heights[i], widths, heights, 186, 186, 414, 414, weights)
            for (j in weights.indices) assertEquals(if (i == j) 1f else 0f, weights[j], 0f)
        }
    }

    @Test
    fun draggingBetweenWideAndTallDoesNotJumpWhenTheNearestShapeChanges() {
        val widths = intArrayOf(186, 414, 186)
        val heights = intArrayOf(186, 186, 414)
        fun weights(width: Int, height: Int) = FloatArray(widths.size).also {
            FlexibleGridContentMotion.shapeWeights(width, height, widths, heights, 186, 186, 414, 414, it)
        }
        val before = weights(301, 299)
        val center = weights(300, 300)
        val after = weights(299, 301)
        assertEquals(1f, center.sum(), .00001f)
        assertEquals(center[1], center[2], .00001f)
        for (i in before.indices) assertEquals(before[i], after[i], .02f)
    }

    @Test
    fun twoShapesBlendInBothDirectionsWithAnUnchangedAxis() {
        val weights = FloatArray(2)
        val widths = intArrayOf(186, 414)
        val heights = intArrayOf(186, 186)
        FlexibleGridContentMotion.shapeWeights(300, 186, widths, heights, 186, 186, 414, 186, weights)
        assertEquals(.5f, weights[1], 0f)
        FlexibleGridContentMotion.shapeWeights(250, 186, widths, heights, 186, 186, 414, 186, weights)
        assertTrue(weights[1] in 0f..<.5f)
    }

    @Test
    fun horizontalDragDoesNotBlendInTallerShapes() {
        val widths = intArrayOf(186, 414, 186, 414)
        val heights = intArrayOf(186, 186, 414, 414)
        val weights = FloatArray(widths.size)
        FlexibleGridContentMotion.shapeWeights(300, 186, widths, heights, 186, 186, 414, 414, weights)
        assertEquals(.5f, weights[0], 0f)
        assertEquals(.5f, weights[1], 0f)
        assertEquals(0f, weights[2], 0f)
        assertEquals(0f, weights[3], 0f)
    }
}
