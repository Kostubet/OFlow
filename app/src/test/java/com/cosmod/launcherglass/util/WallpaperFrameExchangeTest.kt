package com.cosmod.launcherglass.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperFrameExchangeTest {
    @Test
    fun onlySharesFreshFramesInTheCurrentRotation() {
        assertTrue(WallpaperFrameExchange.isFresh(now = 100L, timestamp = 90L, rotation = 0, expectedRotation = 0))
        assertFalse(WallpaperFrameExchange.isFresh(now = 100L, timestamp = 20L, rotation = 0, expectedRotation = 0))
        assertFalse(WallpaperFrameExchange.isFresh(now = 100L, timestamp = 90L, rotation = 1, expectedRotation = 0))
        assertFalse(WallpaperFrameExchange.isFresh(now = 100L, timestamp = 101L, rotation = 0, expectedRotation = 0))
    }

    @Test
    fun acceptsTheIdleFrameThroughoutItsDeliveryInterval() {
        assertTrue(WallpaperFrameExchange.isFresh(now = 125L, timestamp = 0L, rotation = 0, expectedRotation = 0, idle = true))
        assertFalse(WallpaperFrameExchange.isFresh(now = 125L, timestamp = 0L, rotation = 0, expectedRotation = 0))
        assertFalse(WallpaperFrameExchange.isFresh(now = 176L, timestamp = 0L, rotation = 0, expectedRotation = 0, idle = true))
    }

    @Test
    fun keepsOnlyTheAlreadyPresentedWallpaperThroughAShortGap() {
        assertTrue(WallpaperFrameExchange.canHold(now = 180L, timestamp = 20L, serial = 1L, previousSerial = 1L))
        assertFalse(WallpaperFrameExchange.canHold(now = 196L, timestamp = 20L, serial = 1L, previousSerial = 1L))
        assertFalse(WallpaperFrameExchange.canHold(now = 180L, timestamp = 20L, serial = 1L, previousSerial = 0L))
        assertFalse(WallpaperFrameExchange.canHold(now = 180L, timestamp = 20L, serial = 2L, previousSerial = 1L))
    }
}
