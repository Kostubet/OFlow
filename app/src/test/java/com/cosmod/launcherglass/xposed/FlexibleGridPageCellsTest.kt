package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlexibleGridPageCellsTest {
    private val cells = FlexibleGridPageCells<String>().apply { reset(4, 8) }

    @Test fun editorCanIndexTheSecondPageIndependently() {
        cells[0, 0, 0] = "wifi"
        cells.fill(1, 0, 0, 4, 2, "media")
        assertEquals("wifi", cells[0, 0, 0])
        assertEquals("media", cells[1, 0, 0])
        assertEquals("media", cells[1, 3, 1])
        assertNull(cells[1, 0, 2])
    }

    @Test fun dragCanAllocateAnotherPageAfterEditorEntry() {
        cells[1, 2, 3] = "flashlight"
        cells[1, 2, 3] = null
        cells[2, 2, 3] = "flashlight"
        assertNull(cells[1, 2, 3])
        assertEquals("flashlight", cells[2, 2, 3])
    }

    @Test fun savedPageGapsDoNotRequireContiguousPages() {
        cells[1000, 3, 7] = "saved"
        assertEquals("saved", cells[1000, 3, 7])
        assertNull(cells[999, 3, 7])
    }

    @Test fun refreshRemovesPreviousOccupancyOnEveryPage() {
        cells[0, 0, 0] = "old"
        cells[2, 3, 7] = "old"
        cells.reset(4, 8)
        cells[2, 1, 2] = "new"
        assertNull(cells[0, 0, 0])
        assertNull(cells[2, 3, 7])
        assertEquals("new", cells[2, 1, 2])
    }

    @Test fun changedGridRecreatesPagesWithTheNewDimensions() {
        cells[1, 3, 7] = "portrait"
        cells.reset(8, 4)
        cells.fill(1, 4, 2, 4, 2, "landscape")
        assertNull(cells[1, 3, 7])
        assertEquals("landscape", cells[1, 7, 3])
    }

    @Test fun closingEditorClearsEveryPageBeforeReentry() {
        cells[0, 0, 0] = "old"
        cells[1, 0, 0] = "old"
        cells.clear()
        assertNull(cells[0, 0, 0])
        assertNull(cells[1, 0, 0])
        cells[1, 0, 0] = "new"
        assertEquals("new", cells[1, 0, 0])
    }

    @Test fun transientOutOfBoundsCellsDoNotIndexAnArray() {
        cells[-1, 0, 0] = "invalid"
        cells[0, 4, 0] = "invalid"
        cells[0, 0, 8] = "invalid"
        assertNull(cells[-1, 0, 0])
        assertNull(cells[0, 4, 0])
        assertNull(cells[0, 0, 8])
    }
}
