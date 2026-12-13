package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGenieTrajectoryTest {
    @Test
    fun gestureReleaseStartsWithoutMovingTheNativeWindow() {
        val path = AppGenieTrajectory()
        assertEquals(0f, path.sample(.65f, false, .4f)!!.blend, 0f)
        assertEquals(1f, path.sample(.45f, false, .4f)!!.blend, 0f)
        val end = path.sample(0f, false, .4f)!!
        assertEquals(0f, end.center, 0f)
        assertEquals(0f, end.size, 0f)
    }

    @Test
    fun stagedPathReachesTheCenterBeforeTheMainExpansionInBothDirections() {
        for (opening in listOf(false, true)) {
            val path = AppGenieTrajectory()
            assertEquals(0f, path.sample(if (opening) 0f else 1f, opening, .4f)!!.blend, 0f)
            val phase = path.sample(.48f, opening, .4f)!!
            assertEquals(1f, phase.center, 0f)
            assertEquals(.22f, phase.size, .001f)
            val before = path.sample(.479f, opening, .4f)!!
            val after = path.sample(.481f, opening, .4f)!!
            assertEquals((phase.size - before.size) / .001f, (after.size - phase.size) / .001f, .02f)
        }
    }

    @Test
    fun pathStaysContinuousAndMonotonicThroughTheFinalCurve() {
        val path = AppGenieTrajectory()
        var lastCenter = 0f
        var lastSize = 0f
        for (frame in 0..1000) {
            val progress = frame / 1000f
            val position = path.sample(progress, true, .4f)!!
            val center = progress + (position.center - progress) * position.blend
            val size = position.size
            assertTrue(center in lastCenter..1f)
            assertTrue(size in lastSize..1f)
            assertTrue(center - lastCenter < .008f)
            assertTrue(size - lastSize < .008f)
            lastCenter = center
            lastSize = size
        }
        assertEquals(1f, lastCenter, 0f)
        assertEquals(1f, lastSize, 0f)
    }

    @Test
    fun pathBlendsBackToNativeGeometryNearTheCenterOfTheScreen() {
        val path = AppGenieTrajectory()
        assertNull(path.sample(0f, true, 0f))
        path.sample(0f, true, .12f)
        val near = path.sample(.35f, true, .12f)!!
        val far = path.sample(.35f, true, .4f)!!
        assertTrue(near.blend in .25f.. .45f)
        assertTrue(far.blend > near.blend)
    }

    @Test
    fun lateStartKeepsTheNativeSizeAndDoesNotShrinkDuringOpening() {
        val path = AppGenieTrajectory()
        val start = .07f
        val initial = path.sample(start, true, .4f)!!
        assertEquals(start, initial.size, 0f)
        var previous = initial.size
        for (frame in 71..1000) {
            val size = path.sample(frame / 1000f, true, .4f)!!.size
            assertTrue(size in previous..1f)
            previous = size
        }
        assertEquals(1f, previous, 0f)
    }
}
