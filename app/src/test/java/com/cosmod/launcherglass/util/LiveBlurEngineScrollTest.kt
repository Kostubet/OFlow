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
    fun `selectRatio prioritizes fresh computed launcher offset over delayed native callback`() {
        val selected = WallpaperScrollMath.selectRatio(
            nowMs = 1_080L,
            scrolling = true,
            computed = 0.62f,
            computedAt = 1_060L,
            native = 0.50f,
            nativeAt = 1_068L,
            workspaceOffset = 0.48f,
        )
        assertEquals(0.62f, selected, 0.0001f)
    }

    @Test
    fun `selectRatio falls back to newer native offset once settled`() {
        val selected = WallpaperScrollMath.selectRatio(
            nowMs = 1_400L,
            scrolling = false,
            computed = 0.62f,
            computedAt = 1_060L,
            native = 0.65f,
            nativeAt = 1_120L,
            workspaceOffset = 0.48f,
        )
        assertEquals(0.65f, selected, 0.0001f)
    }
}
