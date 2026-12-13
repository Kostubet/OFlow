package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class BannerCornerRadiusTest {
    @Test
    fun expansionKeepsCollapsedRadius() {
        val collapsed = bannerCornerRadius(560, 88, 88, 38)
        assertEquals(collapsed, bannerCornerRadius(560, 144, 88, 38), 0f)
        assertEquals(collapsed, bannerCornerRadius(560, 242, 88, 38), 0f)
    }

    @Test
    fun verySmallBoundsClampRadius() {
        assertEquals(10f, bannerCornerRadius(20, 200, 80, 50), 0f)
        assertEquals(8f, bannerCornerRadius(560, 16, 80, 50), 0f)
    }
}
