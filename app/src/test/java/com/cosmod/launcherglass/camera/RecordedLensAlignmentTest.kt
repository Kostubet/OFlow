package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class RecordedLensAlignmentTest {
    private val width = 224
    private val height = 144
    private val surface = ByteArray(width * height)

    init {
        val random = Random(87)
        for (i in 0..150) {
            val x = random.nextInt(width - 13)
            val y = random.nextInt(height - 13)
            val value = random.nextInt(78, 250).toByte()
            for (row in y until y + random.nextInt(3, 13)) {
                for (column in x until x + random.nextInt(3, 12)) surface[row * width + column] = value
            }
        }
    }

    private fun frame(x: Int, y: Int) = RecordedLensAlignment.Frame(
        width, height,
        ByteArray(width * height) { index ->
            val sx = index % width - x
            val sy = index / width - y
            if (sx in 0 until width && sy in 0 until height) surface[sy * width + sx] else 0
        },
    )

    @Test fun removesSensorJumpButKeepsSceneMotion() {
        val before = (0..3).map { frame(it, 0) }
        val after = (4..7).map { frame(it + 4, -3) }
        val correction = RecordedLensAlignment.correction(before, after)
        assertNotNull(correction)
        checkNotNull(correction)
        assertEquals(1.0, correction.scale, .02)
        assertEquals(-4.0, correction.x, .85)
        assertEquals(3.0, correction.y, .85)
        assertEquals(1.0, RecordedLensAlignment.remaining(0, 180_000), 0.000001)
        assertEquals(0.0, RecordedLensAlignment.remaining(180_000, 180_000), 0.000001)
    }

    @Test fun keepsConsistentMotionAndSkipsDarkUnmatchableFrames() {
        val smooth = (0..7).map { frame(it, 0) }
        assertNull(RecordedLensAlignment.correction(smooth.take(4), smooth.takeLast(4)))
        val dark = RecordedLensAlignment.Frame(width, height, ByteArray(width * height))
        assertNull(RecordedLensAlignment.correction(smooth.take(4), List(4) { dark }))
    }

    @Test fun estimatesAConfirmedCutWhenItsFirstFrameHasNoUsableFeatures() {
        val before = (0..3).map { frame(it, 0) }
        val unreadable = RecordedLensAlignment.Frame(width, height, ByteArray(width * height))
        val after = listOf(unreadable) + (5..7).map { frame(it + 4, -3) }
        val correction = RecordedLensAlignment.correction(before, after)
        assertNotNull(correction)
        checkNotNull(correction)
        assertEquals(-4.0, correction.x, 1.0)
        assertEquals(3.0, correction.y, 1.0)
    }
}
