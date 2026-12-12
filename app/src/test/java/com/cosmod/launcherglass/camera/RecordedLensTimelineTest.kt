package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordedLensTimelineTest {
    @Test fun mapsBothDirectionsToTheActualMuxedFrames() {
        val timeline = RecordedLensTimeline()
        val base = 100_000_000L
        val ids = listOf("wide", "wide", "ultra", "ultra", "wide", "wide", "tele", "tele", "wide", "wide")
        for ((i, id) in ids.withIndex()) {
            val timestamp = base + i * 33_333L
            // Writer and camera callbacks need not arrive in the same order.
            if (i % 2 == 0) timeline.packet(timestamp, base)
            timeline.capture(id, timestamp * 1000)
            if (i % 2 != 0) timeline.packet(timestamp, base)
        }
        assertEquals(listOf(66_666L, 133_332L, 199_998L, 266_664L), timeline.snapshot())
    }

    @Test fun skipsGlitchesAndUnknownTimebases() {
        val timeline = RecordedLensTimeline()
        for (i in 0..15) {
            val id = if (i in 2..6) "wide" else "tele"
            timeline.capture(id, (700_000_000L + i * 33_333L) * 1000)
            timeline.packet(500_000_000L + i * 33_333L, 500_000_000L)
        }
        assertTrue(timeline.snapshot().isEmpty())
    }
}
