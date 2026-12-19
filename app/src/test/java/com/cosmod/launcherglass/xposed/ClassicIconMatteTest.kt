package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClassicIconMatteTest {
    @Test
    fun isolatedSparklesAreNotPartOfTheLogo() {
        val pixels = IntArray(14400) { i ->
            if (i % 120 in 38..80 && i / 120 in 35..85 || i % 313 == 0) -1 else 0xff222222.toInt()
        }
        val logo = ClassicIconMatte.extract(pixels, 120, ClassicIconMatte.bounds(pixels, 120)!!)!!
        assertEquals(0, logo[313] ushr 24)
        assertEquals(255, logo[60 * 120 + 60] ushr 24)
    }

    @Test
    fun paddedGradientStillHasAPlate() {
        val pixels = IntArray(10000) { i ->
            val x = i % 100
            val y = i / 100
            when {
                x !in 20..79 || y !in 20..79 -> 0
                x in 40..60 && y in 40..60 -> -1
                else -> 0xff000000.toInt() or (x * 0x010101)
            }
        }
        val bounds = ClassicIconMatte.bounds(pixels, 100)!!
        org.junit.Assert.assertTrue(bounds.isPlate(pixels, 100))
        val logo = ClassicIconMatte.extract(pixels, 100, bounds)!!
        assertEquals(255, logo[5050] ushr 24)
        assertEquals(0, logo[5030] ushr 24)
    }

    @Test
    fun transparentHoleDoesNotBendTheGlass() {
        val pixels = IntArray(10000) { i ->
            if (i % 100 in 32..67 && i / 100 in 32..67) 0 else -1
        }
        org.junit.Assert.assertFalse(ClassicIconMatte.bounds(pixels, 100)!!.isPlate(pixels, 100))
    }

    @Test
    fun backingDoesNotFollowLogoAtTheEdgesOfARow() {
        val width = 80
        val pixels = IntArray(width * width) { index ->
            val x = index % width
            val y = index / width
            if (x in 4..54 && y in 31..43) 0xffebe5df.toInt()
            else 0xff000000.toInt() or ((34 + x / 4 + y / 3) * 0x010101)
        }
        val result = ClassicIconMatte.extract(pixels, width, ClassicIconMatte.bounds(pixels, width)!!)!!
        assertEquals(255, result[37 * width + 30] ushr 24)
        assertEquals(0, result[37 * width + 64] ushr 24)
        assertEquals(0, result[29 * width + 30] ushr 24)
    }

    @Test
    fun denselyTexturedTileKeepsItsArtwork() {
        val width = 80
        val pixels = IntArray(width * width) { i ->
            when (i % 3) {
                0 -> 0xfff04825.toInt()
                1 -> 0xff154bd8.toInt()
                else -> 0xff28d649.toInt()
            }
        }
        // A dense tile with no isolated logo must not generate a silhouette.
        assertNull(ClassicIconMatte.extract(pixels, width, ClassicIconMatte.bounds(pixels, width)!!))
        assertNotNull(ClassicIconMatte.bounds(pixels, width))
    }
}
