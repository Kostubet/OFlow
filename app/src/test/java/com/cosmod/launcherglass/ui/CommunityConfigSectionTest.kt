package com.cosmod.launcherglass.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityConfigSectionTest {
    @Test
    fun includesFolderOverridesRemovedByAnOlderConfig() {
        val current = mapOf("folder_blur" to 12, "banner_glass" to true)
        val applied = mapOf("banner_glass" to true)

        assertEquals(listOf(CommunityConfigSection.FOLDERS), CommunityConfigSection.changed(applied, current))
    }

    @Test
    fun listsEachChangedSectionOnceAndIgnoresUnchangedValues() {
        val current = mapOf("icon_size" to 70, "icon_stroke" to 6, "camera_video_lens_smoothing" to true)
        val applied = mapOf("icon_size" to 64, "icon_stroke" to 4, "camera_video_lens_smoothing" to true)

        assertEquals(listOf(CommunityConfigSection.ICONS), CommunityConfigSection.changed(applied, current))
    }
}
