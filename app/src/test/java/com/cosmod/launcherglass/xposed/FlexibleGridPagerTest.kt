package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlexibleGridPagerTest {
    @Test
    fun leftToRightGridReservesSwipeTowardAnAvailablePage() {
        assertTrue(FlexibleGridPager.canPage(0, 1080, -50f, rtl = false))
        assertTrue(FlexibleGridPager.canPage(1080, 1080, 50f, rtl = false))
        assertFalse(FlexibleGridPager.canPage(0, 1080, 50f, rtl = false))
        assertFalse(FlexibleGridPager.canPage(1080, 1080, -50f, rtl = false))
    }

    @Test
    fun rightToLeftGridReversesSwipeDirections() {
        assertTrue(FlexibleGridPager.canPage(0, 1080, 50f, rtl = true))
        assertTrue(FlexibleGridPager.canPage(-1080, 1080, -50f, rtl = true))
        assertFalse(FlexibleGridPager.canPage(0, 1080, -50f, rtl = true))
        assertFalse(FlexibleGridPager.canPage(-1080, 1080, 50f, rtl = true))
    }

    @Test
    fun aSwipeBetweenPagesCanInterruptSettlingInEitherDirection() {
        assertTrue(FlexibleGridPager.canPage(500, 1080, 50f, rtl = false))
        assertTrue(FlexibleGridPager.canPage(500, 1080, -50f, rtl = false))
        assertTrue(FlexibleGridPager.canPage(-500, 1080, -50f, rtl = true))
    }

    @Test
    fun onePageOrNoHorizontalMotionLeavesTheSwipeToThePanel() {
        assertFalse(FlexibleGridPager.canPage(0, 0, -50f, rtl = false))
        assertFalse(FlexibleGridPager.canPage(500, 1080, 0f, rtl = false))
    }
}
