package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlexibleGridResizeMotionTest {
    @Test
    fun aDragMustCrossHalfACellBeforeSelectingAnotherShape() {
        assertEquals(0, FlexibleGridMotion.resizeAxes(110f, 0f, 220f))
        assertEquals(FlexibleGridMotion.HORIZONTAL, FlexibleGridMotion.resizeAxes(111f, 0f, 220f))
    }

    @Test
    fun selectedShapeBecomesTheOriginWhenTheFingerApproachesIt() {
        assertFalse(FlexibleGridMotion.isNearPreview(-90f, 0f, 220f))
        assertTrue(FlexibleGridMotion.isNearPreview(-80f, 0f, 220f))
    }

    @Test
    fun angleChoosesHorizontalVerticalOrDiagonalResize() {
        val horizontal = FlexibleGridMotion.HORIZONTAL
        val vertical = FlexibleGridMotion.VERTICAL
        assertEquals(horizontal, FlexibleGridMotion.resizeAxes(-145f, 45f, 220f))
        assertEquals(vertical, FlexibleGridMotion.resizeAxes(-45f, 145f, 220f))
        assertEquals(horizontal or vertical, FlexibleGridMotion.resizeAxes(100f, -100f, 220f))
    }

    @Test
    fun pointerNoiseDoesNotResetTheAxisOrFlipTheSelectedSize() {
        val horizontal = FlexibleGridMotion.HORIZONTAL
        assertEquals(horizontal, FlexibleGridMotion.resizeAxes(108f, 0f, 220f, horizontal))
        assertEquals(0, FlexibleGridMotion.resizeAxes(90f, 0f, 220f, horizontal))
        assertEquals(horizontal, FlexibleGridMotion.resizeAxes(140f, 61f, 220f, horizontal))
        assertEquals(horizontal or FlexibleGridMotion.VERTICAL,
            FlexibleGridMotion.resizeAxes(140f, 72f, 220f, horizontal))
        assertFalse(FlexibleGridMotion.winsResizeTarget(115f, 0f, 105f * 105f, 220f))
        assertTrue(FlexibleGridMotion.winsResizeTarget(120f, 0f, 100f * 100f, 220f))
    }

    @Test
    fun playerExpansionEasesContinuouslyBetweenTheLayouts() {
        val fraction = (85..130).map { FlexibleGridMedia.smoothFraction(it, 87, 128) }
        assertEquals(0f, fraction.first(), 0f)
        assertEquals(1f, fraction.last(), 0f)
        assertTrue(fraction.zipWithNext().all { (before, after) -> after - before in 0f..0.04f })
        assertTrue(fraction[3] < .01f)
        assertTrue(fraction[fraction.lastIndex - 3] > .99f)
    }
}
