package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class FlexibleGridSlidersTest {
    @Test
    fun usesTheRightHalfOfTheExistingBlockAtTheEdge() {
        assertEquals("0,3,2", FlexibleGridSliders.volumeLocation("0,2,2", "2,2", 4, 4))
    }

    @Test
    fun keepsTheUnplacedLocationOfACompactAreaItem() {
        assertEquals("-1,-1,-1", FlexibleGridSliders.volumeLocation("-1,-1,-1", "2,2", 4, 4))
    }

    @Test
    fun keepsExistingTilesInPlaceWhenOneSliderIsMissing() {
        val tiles = listOf("0,0,2" to "2,2", "0,2,3" to "1,1", "-1,-1,-1" to "1,1")
        assertEquals("-1,-1,-1", FlexibleGridSliders.freeSliderLocation("0,1,1", tiles))
        assertEquals("-1,-1,-1", FlexibleGridSliders.freeSliderLocation("0,2,2", tiles))
        assertEquals("0,3,2", FlexibleGridSliders.freeSliderLocation("0,3,2", tiles))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAnOutOfBoundsBlockBeforeWritingItsSecondHalf() {
        FlexibleGridSliders.volumeLocation("0,3,2", "2,2", 4, 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAnUnrecognizedStockSpan() {
        FlexibleGridSliders.volumeLocation("0,0,0", "1,2", 4, 4)
    }
}
