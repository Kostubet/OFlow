package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeBlurRadiusPassTest {
    @Test
    fun appliesRadiusOnceWhenColorOSWritesItsCaptureRegion() {
        val drawable = Any()
        val pass = VolumeBlurRadiusPass()
        assertFalse(pass.alreadyApplied(drawable, 140))
        pass.record(drawable, 70)

        assertTrue(pass.alreadyApplied(drawable, 70))
        assertFalse(pass.alreadyApplied(drawable, 140))
        assertFalse(pass.alreadyApplied(Any(), 70))
        assertFalse(VolumeBlurRadiusPass().alreadyApplied(drawable, 70))
    }
}
