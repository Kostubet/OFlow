package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCornerLimitTest {
    private fun inside(x: Float, y: Float, radius: Float) =
        (radius - x) * (radius - x) + (radius - y) * (radius - y) <= radius * radius

    @Test
    fun limitIsTheLargestRadiusThatContainsTheIconCorner() {
        for ((x, y) in listOf(45f to 45f, 16f to 10f, 12f to 40f)) {
            val limit = contentSafeCornerRadius(x, y)
            assertTrue(inside(x, y, limit - .1f))
            assertTrue(!inside(x, y, limit + .1f))
        }
        assertEquals(153.64f, contentSafeCornerRadius(45f, 45f), .01f)
    }

    @Test
    fun bannerRadiusStopsAtTheLimit() {
        assertEquals(100f, bannerCornerRadius(1000, 600, 400, 50, limit = 100f), 0f)
        assertEquals(40f, bannerCornerRadius(1000, 600, 400, 10, limit = 100f), .001f)
    }
}
