package com.cosmod.launcherglass.xposed

import com.cosmod.launcherglass.xposed.FlexibleGridLowerTiles.Cell
import com.cosmod.launcherglass.xposed.FlexibleGridLowerTiles.Footprint
import org.junit.Assert.assertEquals
import org.junit.Test

class FlexibleGridLowerTilesTest {
    private val compact = Footprint(1, 1)

    @Test
    fun resizedTileKeepsItsAnchorAndPushesTilesThatFollow() {
        val compactCells = FlexibleGridLowerTiles.pack(4, 2, List(6) { compact })
        val sizes = listOf(compact, Footprint(2, 2), compact, compact, compact, compact)
        val expandedCells = FlexibleGridLowerTiles.pack(4, 2, sizes)

        assertEquals(compactCells.take(2), expandedCells.take(2))
        assertEquals(
            listOf(Cell(0, 0, 0), Cell(0, 1, 0), Cell(0, 3, 0), Cell(0, 0, 1), Cell(0, 3, 1), Cell(1, 0, 0)),
            expandedCells,
        )
    }

    @Test
    fun tileDoesNotCrossPageBoundary() {
        val firstPage = List(7) { compact }
        val cells = FlexibleGridLowerTiles.pack(4, 2, firstPage + Footprint(1, 2) + compact)

        assertEquals(Cell(0, 2, 1), cells[6])
        assertEquals(Cell(1, 0, 0), cells[7])
        assertEquals(Cell(1, 1, 0), cells[8])
    }

    @Test
    fun draggingAcrossCoveredCellsUsesTileRank() {
        val sizes = listOf(Footprint(2, 2), compact, compact, Footprint(2, 1))
        val cells = FlexibleGridLowerTiles.pack(4, 2, sizes)

        assertEquals(0, FlexibleGridLowerTiles.tileIndexAt(cells, sizes, Cell(0, 1, 1)))
        assertEquals(2, FlexibleGridLowerTiles.tileIndexAt(cells, sizes, Cell(0, 3, 0)))
        assertEquals(3, FlexibleGridLowerTiles.tileIndexAt(cells, sizes, Cell(0, 3, 1)))
        assertEquals(4, FlexibleGridLowerTiles.tileIndexAt(cells, sizes, Cell(1, 0, 0)))
    }
}
