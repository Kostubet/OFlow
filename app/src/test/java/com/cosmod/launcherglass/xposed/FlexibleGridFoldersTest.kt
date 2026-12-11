package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class FlexibleGridFoldersTest {
    @Test fun droppingOnATileCreatesAFolder() {
        assertEquals(mapOf("wifi" to listOf("bluetooth")), FlexibleGridFolders.group(emptyMap(), "bluetooth", "wifi"))
    }

    @Test fun aMemberCanMoveToAnotherFolder() {
        val original = mapOf("wifi" to listOf("bluetooth", "nfc"), "sound" to listOf("torch"))
        val expected = mapOf("wifi" to listOf("nfc"), "sound" to listOf("torch", "bluetooth"))
        assertEquals(expected, FlexibleGridFolders.group(original, "bluetooth", "torch"))
    }

    @Test fun mergingFoldersKeepsEveryMemberAndRejectsCycles() {
        val original = mapOf("wifi" to listOf("bluetooth"), "sound" to listOf("torch"))
        val expected = mapOf("sound" to listOf("torch", "wifi", "bluetooth"))
        assertEquals(expected, FlexibleGridFolders.group(original, "wifi", "sound"))
        assertEquals(original, FlexibleGridFolders.group(original, "wifi", "bluetooth"))
        assertEquals(original, FlexibleGridFolders.group(original, FlexibleGrid.BRIGHTNESS, "wifi"))
    }

    @Test fun twoByTwoFolderLayoutPlacesUpToFourDirectTilesAndOverflowsIntoFourthSlotCluster() {
        assertEquals(FlexibleGridFolders.FolderLayout(0, false, 0), FlexibleGridFolders.slotLayout(0))
        assertEquals(FlexibleGridFolders.FolderLayout(2, false, 0), FlexibleGridFolders.slotLayout(2))
        assertEquals(FlexibleGridFolders.FolderLayout(3, false, 0), FlexibleGridFolders.slotLayout(3))
        assertEquals(FlexibleGridFolders.FolderLayout(4, false, 0), FlexibleGridFolders.slotLayout(4))
        assertEquals(FlexibleGridFolders.FolderLayout(3, true, 2), FlexibleGridFolders.slotLayout(5))
        assertEquals(FlexibleGridFolders.FolderLayout(3, true, 4), FlexibleGridFolders.slotLayout(7))
        assertEquals(FlexibleGridFolders.FolderLayout(3, true, 4), FlexibleGridFolders.slotLayout(10))
    }
}
