package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBlurEngineScrollTest {

    @Test
    fun `isScrolling stays active across 240ms fling deceleration tail`() {
        assertFalse(WallpaperScrollMath.isScrolling(nowMs = 1_000L, lastScrollMs = 0L))
        assertTrue(WallpaperScrollMath.isScrolling(nowMs = 1_150L, lastScrollMs = 1_000L))
        assertTrue(WallpaperScrollMath.isScrolling(nowMs = 1_239L, lastScrollMs = 1_000L))
        assertFalse(WallpaperScrollMath.isScrolling(nowMs = 1_240L, lastScrollMs = 1_000L))
    }

    @Test
    fun `selectRatio follows the wallpaper update during launcher interpolation`() {
        assertEquals(0.50f, WallpaperScrollMath.selectRatio(native = 0.50f, computed = 0.62f, workspaceOffset = 0.64f), 0.0001f)
        assertEquals(0.64f, WallpaperScrollMath.selectRatio(native = 0.64f, computed = 0.62f, workspaceOffset = 0.64f), 0.0001f)
    }

    @Test
    fun `selectRatio uses launcher and workspace fallbacks until wallpaper offsets arrive`() {
        assertEquals(0.62f, WallpaperScrollMath.selectRatio(native = null, computed = 0.62f, workspaceOffset = 0.64f), 0.0001f)
        assertEquals(0.64f, WallpaperScrollMath.selectRatio(native = null, computed = null, workspaceOffset = 0.64f), 0.0001f)
    }
}
