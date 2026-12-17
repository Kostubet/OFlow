package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderPagerGridTest {
    @Suppress("UNUSED_PARAMETER")
    private class ColorOs17Pager {
        fun bindItems(items: ArrayList<Any>) {}
    }

    @Suppress("UNUSED_PARAMETER")
    private class LegacyPager {
        fun bindItems(items: List<Any>) {}
    }

    @Suppress("UNUSED_PARAMETER")
    private class UnknownPager {
        fun bindItems(items: Collection<Any>) {}
    }

    @Test
    fun acceptsExactLauncherBindingSignatures() {
        assertEquals(ArrayList::class.java, FolderPagerGrid.bindMethod(ColorOs17Pager::class.java)?.parameterTypes?.single())
        assertEquals(List::class.java, FolderPagerGrid.bindMethod(LegacyPager::class.java)?.parameterTypes?.single())
        assertNull(FolderPagerGrid.bindMethod(UnknownPager::class.java))
    }

    @Test
    fun nativeOrganizerWrapsAfterTheNinthApp() {
        // FolderGridOrganizer.getPosForRank uses the page remainder and mMaxCountX.
        fun position(rank: Int): Triple<Int, Int, Int> {
            val slot = rank % FolderPagerGrid.CAPACITY
            return Triple(rank / FolderPagerGrid.CAPACITY, slot % FolderPagerGrid.SIDE, slot / FolderPagerGrid.SIDE)
        }
        assertEquals(Triple(0, 2, 2), position(8))
        assertEquals(Triple(1, 0, 0), position(9))
        assertEquals(Triple(1, 2, 2), position(17))
        assertEquals(Triple(2, 0, 0), position(18))
    }
}
