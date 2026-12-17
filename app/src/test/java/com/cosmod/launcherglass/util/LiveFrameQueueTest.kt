package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LiveFrameQueueTest {
    private val released = mutableListOf<Int>()
    private val submitted = mutableListOf<Int>()

    private fun session() = LiveFrameQueue<Int>({ released.add(it) }) { frame, _ ->
        submitted.add(frame)
    }

    @Test fun onlyTheNewestPendingFrameFollowsTheActiveOne() {
        val frames = session()
        frames.offer(1)
        frames.offer(2)
        frames.offer(3)
        assertEquals(listOf(1), submitted)
        assertEquals(listOf(2), released)
        frames.finished()
        frames.offer(4)
        assertEquals(listOf(1, 3), submitted)
        frames.finished()
        frames.finished()
        frames.offer(5)
        assertEquals(listOf(1, 3, 4, 5), submitted)
    }

    @Test fun aLateCopyAndCompletionCannotReplaceTheNextSessionsFrame() {
        val old = session()
        old.offer(1)
        old.offer(2)
        old.close()
        assertFalse(old.isOpen)
        val current = session()
        current.offer(3)
        current.offer(4)
        old.offer(5)
        old.finished()
        old.close()
        current.finished()
        assertEquals(listOf(1, 3, 4), submitted)
        assertEquals(listOf(2, 5), released)
    }

    @Test fun failedSubmissionReleasesItsCopyAndDrainsThePendingFrame() {
        val frames = LiveFrameQueue<Int>({ released.add(it) }) { frame, queue ->
            if (frame == 1) {
                queue.offer(2)
                error("Executor rejected the frame")
            }
            submitted.add(frame)
        }
        frames.offer(1)
        assertEquals(listOf(1), released)
        assertEquals(listOf(2), submitted)
        frames.finished()
        frames.offer(3)
        assertEquals(listOf(2, 3), submitted)
    }
}
