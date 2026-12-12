package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RecorderLensClockTest {
    @Test fun findsRealFrameTimesDespiteStartupDelayAndDroppedFrames() {
        val random = Random(23)
        var time = 30_000_000L
        val sensor = LongArray(200) { time.also { time += 33_333L + random.nextInt(-800, 801) } }
        val origin = sensor[7]
        val encoded = (7..197).filter { it !in setOf(32, 63, 139) }.map { i ->
            sensor[i] - origin + random.nextInt(-13, 14)
        }.map { it.coerceAtLeast(0) }
        val result = RecorderLensClock.map(RecorderLensClock.Capture(sensor, listOf(sensor[63], sensor[110])), encoded)
        assertEquals(listOf(encoded.first { it >= sensor[64] - origin - 15 },
            encoded.first { it >= sensor[110] - origin - 15 }), result)
    }

    @Test fun skipsAClockThatCanBeShiftedByAFrameWithoutChangingTheMatch() {
        val sensor = LongArray(200) { 40_000_000L + it * 33_333L }
        val encoded = (0..190).map { it * 33_333L }
        assertTrue(RecorderLensClock.map(RecorderLensClock.Capture(sensor, listOf(sensor[100])), encoded).isEmpty())
    }
}
