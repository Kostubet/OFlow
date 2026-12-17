package com.cosmod.launcherglass.haptic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RingtoneIdentityTest {
    private val picked = "content://media/external_primary/audio/media/42"

    @Test
    fun telecomCanUseThePrimaryVolumeAliasAndCanonicalTitle() {
        assertTrue(RingtoneIdentity.same(picked, "content://media/external/audio/media/42?title=Tone"))
        assertTrue(RingtoneIdentity.same(picked, "content://0@media/external/audio/media/42"))
    }

    @Test
    fun unrelatedVolumesUsersAndDocumentsRemainDistinct() {
        assertFalse(RingtoneIdentity.same(picked, "content://media/internal/audio/media/42"))
        assertFalse(RingtoneIdentity.same(picked, "content://media/external/audio/media/43"))
        assertFalse(RingtoneIdentity.same(picked, "content://10@media/external/audio/media/42"))
        assertFalse(RingtoneIdentity.same(picked, "content://provider/document/audio%3A42"))
        assertFalse(RingtoneIdentity.same(picked, null))
        assertFalse(RingtoneIdentity.same(null, null))
    }
}
