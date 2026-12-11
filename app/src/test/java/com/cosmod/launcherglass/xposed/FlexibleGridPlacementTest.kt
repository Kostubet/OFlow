package com.cosmod.launcherglass.xposed

import com.cosmod.launcherglass.xposed.FlexibleGridPlacement.Cell
import com.cosmod.launcherglass.xposed.FlexibleGridPlacement.Pane
import com.cosmod.launcherglass.xposed.FlexibleGridPlacement.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlexibleGridPlacementTest {
    private val unplaced = Cell(-1, -1, -1)

    @Test fun landscapeUsesTheRightPaneAlongsideTheWidePlayer() {
        val tiles = listOf(Tile(4, 2, unplaced), Tile(2, 1, unplaced), Tile(1, 2, unplaced)) +
            List(5) { Tile(1, 1, unplaced) }
        val original = tiles.toList()
        val left = Pane(4, 2)
        val right = Pane(4, 3)
        val placements = FlexibleGridPlacement.landscape(tiles, left, right, setOf(0))
        assertEquals(FlexibleGridPlacement.LandscapeCell(false, Cell(0, 0, 0)), placements.first())
        assertEquals(FlexibleGridPlacement.LandscapeCell(true, Cell(0, 0, 0)), placements[1])
        assertEquals(FlexibleGridPlacement.LandscapeCell(true, Cell(0, 2, 0)), placements[2])
        assertTrue(placements.all { it.cell.page == 0 })
        assertEquals(original, tiles)
    }

    @Test fun landscapePreservesWholeTilesWhenBothPanesOverflow() {
        val tiles = List(12) { Tile(2, 2, unplaced) } + Tile(2, 3, unplaced)
        val panes = listOf(Pane(4, 2), Pane(4, 3))
        val placements = FlexibleGridPlacement.landscape(tiles, panes[0], panes[1], emptySet())
        val occupied = HashSet<List<Int>>()
        for ((index, placement) in placements.withIndex()) {
            val pane = if (placement.right) 1 else 0
            val cell = placement.cell
            val tile = tiles[index]
            assertTrue(cell.column + tile.columns <= panes[pane].columns)
            assertTrue(cell.row + tile.rows <= panes[pane].rows)
            for (row in cell.row until cell.row + tile.rows) {
                for (column in cell.column until cell.column + tile.columns) {
                    assertTrue(occupied.add(listOf(pane, cell.page, row, column)))
                }
            }
        }
        assertTrue(placements.last().right)
        assertTrue(placements.maxOf { it.cell.page } >= 3)
    }

    @Test fun landscapeDoesNotMixTilesFromSeparateSavedPages() {
        val tiles = List(3) { Tile(4, 2, Cell(0, 0, 0)) } + Tile(1, 1, Cell(1, 0, 0))
        val panes = Pane(4, 2)
        val placements = FlexibleGridPlacement.landscape(tiles, panes, panes, emptySet())
        assertEquals(listOf(0, 0, 1, 2), placements.map { it.cell.page })
    }

    @Test fun newTilesDoNotMoveSavedTilesOrFillTheirCells() {
        val saved = Cell(0, 1, 2)
        val cells = FlexibleGridPlacement.place(listOf(Tile(1, 1, unplaced), Tile(2, 2, saved)), 4, 8)
        assertEquals(listOf(Cell(0, 0, 0), saved), cells)
    }

    @Test fun preservesHolesAndSeparatePages() {
        val original = listOf(Cell(0, 2, 6), Cell(2, 0, 0), Cell(0, 0, 4))
        assertEquals(original, FlexibleGridPlacement.place(original.map { Tile(1, 2, it) }, 4, 8))
    }

    @Test fun collidingTileMovesWithoutMovingLaterValidTile() {
        val cells = FlexibleGridPlacement.place(listOf(Tile(2, 2, Cell(0, 0, 0)),
            Tile(2, 1, Cell(0, 1, 0)), Tile(2, 2, Cell(0, 2, 0))), 4, 4)
        assertEquals(listOf(Cell(0, 0, 0), Cell(0, 0, 2), Cell(0, 2, 0)), cells)
    }

    @Test fun wideMediaAndCompactTilesContinueOnNextPage() {
        val cells = FlexibleGridPlacement.place(listOf(Tile(4, 2, Cell(0, 0, 0))) +
            List(9) { Tile(1, 1, unplaced) }, 4, 4)
        assertEquals(Cell(0, 0, 2), cells[1])
        assertEquals(Cell(0, 3, 3), cells[8])
        assertEquals(Cell(1, 0, 0), cells[9])
    }

    @Test fun shrinkingGridRelocatesOnlyOutOfBoundsTiles() {
        val cells = FlexibleGridPlacement.place(listOf(Tile(1, 2, Cell(0, 3, 6)),
            Tile(2, 2, Cell(0, 2, 2))), 4, 6)
        assertEquals(listOf(Cell(0, 0, 0), Cell(0, 2, 2)), cells)
    }

    @Test fun landscapeSplitCollisionKeepsEveryWholeTile() {
        val cells = FlexibleGridPlacement.place(listOf(Tile(1, 2, Cell(0, 4, 0)),
            Tile(2, 2, Cell(0, 4, 0)), Tile(4, 2, Cell(0, 0, 2))), 8, 4)
        assertEquals(listOf(Cell(0, 4, 0), Cell(0, 0, 0), Cell(0, 0, 2)), cells)
    }

    @Test fun landscapeCollisionDoesNotMixPagesOrChangeValidColumns() {
        val tiles = listOf(Tile(1, 1, Cell(0, 3, 0)), Tile(2, 2, Cell(1, 4, 0)),
            Tile(1, 2, Cell(1, 5, 0)), Tile(1, 1, Cell(2, 7, 0)))

        assertEquals(listOf(Cell(0, 3, 0), Cell(1, 4, 0), Cell(1, 0, 0), Cell(2, 7, 0)),
            FlexibleGridPlacement.placeByPage(tiles, 8, 2))
    }

    @Test fun landscapeOverflowKeepsLaterPagesSeparate() {
        val tiles = listOf(Tile(4, 2, Cell(0, 0, 0)), Tile(4, 2, Cell(0, 0, 0)),
            Tile(1, 1, Cell(1, 1, 0)))

        assertEquals(listOf(Cell(0, 0, 0), Cell(1, 0, 0), Cell(2, 1, 0)),
            FlexibleGridPlacement.placeByPage(tiles, 4, 2))
    }

    @Test fun fullPageSendsOnlyDisplacedTilesToTheNextPage() {
        val tiles = List(8) { Tile(1, 1, Cell(0, it % 4, it / 4)) } + Tile(2, 1, Cell(1, 0, 0))
        val resized = FlexibleGridPlacement.resize(tiles, 0, 2, 2, 4, 2)
        assertEquals(Tile(2, 2, Cell(0, 0, 0)), resized[0])
        assertEquals(Cell(1, 2, 0), resized[1].cell)
        assertEquals(Cell(1, 3, 0), resized[4].cell)
        assertEquals(Cell(1, 0, 1), resized[5].cell)
        for (index in listOf(2, 3, 6, 7, 8)) assertEquals(tiles[index], resized[index])
    }

    @Test fun resizeAtTheRightAndBottomEdgesStaysOnItsPage() {
        val tiles = listOf(Tile(1, 1, Cell(0, 0, 0)), Tile(1, 1, Cell(1, 3, 3)), Tile(1, 1, Cell(1, 2, 2)))
        val resized = FlexibleGridPlacement.resize(tiles, 1, 2, 2, 4, 4)
        assertEquals(Tile(2, 2, Cell(1, 2, 2)), resized[1])
        assertEquals(Cell(1, 0, 0), resized[2].cell)
        assertEquals(tiles[0], resized[0])
    }

    @Test fun displacedTileDoesNotFillAnEarlierPage() {
        val tiles = listOf(Tile(1, 1, Cell(2, 0, 0)), Tile(1, 1, Cell(2, 1, 0)))
        val resized = FlexibleGridPlacement.resize(tiles, 0, 2, 1, 2, 1)
        assertEquals(Cell(3, 0, 0), resized[1].cell)
    }
}
