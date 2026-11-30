package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlTileFillTest {
    @Test
    fun unchangedSelectionDoesNotFollowUnrelatedAnimation() {
        val tile = ControlTileFill(initiallyActive = true)
        for (progress in listOf(null, 0f, .3f, .8f, 1f)) {
            assertEquals(1f, tile.selection(active = true, toggleProgress = progress), 0f)
        }
    }

    @Test
    fun interruptedToggleRestartsFromTheDisplayedSelection() {
        val tile = ControlTileFill(initiallyActive = false)
        assertEquals(.5f, tile.selection(active = true, toggleProgress = .5f), 0f)
        assertEquals(.5f, tile.selection(active = false, toggleProgress = 0f), 0f)
        assertEquals(.25f, tile.selection(active = false, toggleProgress = .5f), 0f)
        assertEquals(0f, tile.selection(active = false, toggleProgress = null), 0f)
    }

    @Test
    fun laterAnimationCannotReplayACompletedToggle() {
        val tile = ControlTileFill(initiallyActive = false)
        assertEquals(.5f, tile.selection(active = true, toggleProgress = .5f), 0f)
        assertEquals(1f, tile.selection(active = true, toggleProgress = null), 0f)
        assertEquals(1f, tile.selection(active = true, toggleProgress = .2f), 0f)
    }

    @Test
    fun restartedNativeAnimatorDoesNotReplayTheLastVisibleToggleFrame() {
        val tile = ControlTileFill(initiallyActive = false)
        assertEquals(.9f, tile.selection(active = true, toggleProgress = .9f), .0001f)
        assertEquals(1f, tile.selection(active = true, toggleProgress = .1f), 0f)
    }
}
