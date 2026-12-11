package com.cosmod.launcherglass.xposed

/** Event-time packing for the native personal pager; valid saved cells always take priority. */
internal object FlexibleGridPlacement {
    data class Cell(val page: Int, val column: Int, val row: Int)
    data class Tile(val columns: Int, val rows: Int, val cell: Cell)
    data class Pane(val columns: Int, val rows: Int)
    data class LandscapeCell(val right: Boolean, val cell: Cell)

    fun landscape(tiles: List<Tile>, left: Pane, right: Pane, fixedLeft: Set<Int>): List<LandscapeCell> {
        require(left.columns > 0 && left.rows > 0 && right.columns > 0 && right.rows > 0)
        class Occupancy(val pane: Pane) {
            private val pages = ArrayList<BooleanArray>()
            private var next = 0

            fun find(tile: Tile): Cell? {
                if (tile.columns !in 1..pane.columns || tile.rows !in 1..pane.rows) return null
                val capacity = pane.columns * pane.rows
                for (offset in next..((pages.size + 1) * capacity)) {
                    val page = offset / capacity
                    val row = (offset % capacity) / pane.columns
                    val col = offset % pane.columns
                    if (col + tile.columns > pane.columns || row + tile.rows > pane.rows) continue
                    val occupied = pages.getOrNull(page)
                    if (occupied == null || (row until row + tile.rows).all { y ->
                            (col until col + tile.columns).none { x -> occupied[y * pane.columns + x] }
                        }) return Cell(page, col, row)
                }
                error("No available landscape cell")
            }

            fun reserve(tile: Tile, cell: Cell) {
                while (pages.size <= cell.page) pages.add(BooleanArray(pane.columns * pane.rows))
                val occupied = pages[cell.page]
                for (row in cell.row until cell.row + tile.rows) {
                    occupied.fill(true, row * pane.columns + cell.column, row * pane.columns + cell.column + tile.columns)
                }
                next = cell.page * occupied.size + cell.row * pane.columns + cell.column + 1
            }
        }
        val result = arrayOfNulls<LandscapeCell>(tiles.size)
        val groups = tiles.indices.groupBy { tiles[it].cell.page }.toSortedMap()
        var nextPage = 0
        for ((savedPage, indices) in groups) {
            val base = maxOf(savedPage, nextPage)
            val a = Occupancy(left)
            val b = Occupancy(right)
            for (index in indices) {
                val tile = tiles[index]
                val first = a.find(tile)
                val second = if (index in fixedLeft) null else b.find(tile)
                val useRight = second != null && (first == null || second.page < first.page ||
                    second.page == first.page && second.row < first.row)
                val cell = checkNotNull(if (useRight) second else first)
                (if (useRight) b else a).reserve(tile, cell)
                result[index] = LandscapeCell(useRight, cell.copy(page = base + cell.page))
                nextPage = maxOf(nextPage, base + cell.page + 1)
            }
        }
        return result.map { checkNotNull(it) }
    }

    fun place(tiles: List<Tile>, columns: Int, rows: Int): List<Cell> =
        place(tiles, columns, rows, resizedIndex = null)

    fun placeByPage(tiles: List<Tile>, columns: Int, rows: Int): List<Cell> {
        val groups = tiles.indices.groupBy { tiles[it].cell.page }.toSortedMap()
        val result = arrayOfNulls<Cell>(tiles.size)
        var nextPage = 0
        for ((page, indexes) in groups) {
            val base = maxOf(nextPage, page)
            val local = indexes.map { index ->
                val tile = tiles[index]
                tile.copy(cell = tile.cell.copy(page = 0))
            }
            val cells = place(local, columns, rows)
            for ((position, index) in indexes.withIndex()) {
                val cell = cells[position]
                result[index] = cell.copy(page = base + cell.page)
            }
            nextPage = base + cells.maxOf { it.page } + 1
        }
        return result.map { checkNotNull(it) }
    }

    fun resize(tiles: List<Tile>, index: Int, width: Int, height: Int, columns: Int, rows: Int): List<Tile> {
        require(width in 1..columns && height in 1..rows)
        val original = tiles[index]
        if (original.columns == width && original.rows == height) return tiles
        val anchor = original.cell
        val resized = tiles.toMutableList()
        resized[index] = Tile(width, height, Cell(anchor.page.coerceAtLeast(0),
            anchor.column.coerceIn(0, columns - width), anchor.row.coerceIn(0, rows - height)))
        val cells = place(resized, columns, rows, index)
        return resized.mapIndexed { i, tile -> tile.copy(cell = cells[i]) }
    }

    private fun place(tiles: List<Tile>, columns: Int, rows: Int, resizedIndex: Int?): List<Cell> {
        require(columns > 0 && rows > 0)
        require(tiles.all { it.columns in 1..columns && it.rows in 1..rows })
        val pages = HashMap<Int, BooleanArray>()
        val result = arrayOfNulls<Cell>(tiles.size)
        fun fits(tile: Tile, cell: Cell): Boolean {
            if (cell.page < 0 || cell.column < 0 || cell.row < 0 ||
                cell.column > columns - tile.columns || cell.row > rows - tile.rows) return false
            val occupied = pages[cell.page] ?: return true
            for (row in cell.row until cell.row + tile.rows) {
                for (column in cell.column until cell.column + tile.columns) {
                    if (occupied[row * columns + column]) return false
                }
            }
            return true
        }
        fun reserve(index: Int, cell: Cell) {
            val tile = tiles[index]
            val occupied = pages.getOrPut(cell.page) { BooleanArray(columns * rows) }
            for (row in cell.row until cell.row + tile.rows) {
                for (column in cell.column until cell.column + tile.columns) {
                    occupied[row * columns + column] = true
                }
            }
            result[index] = cell
        }
        // The dragged tile owns its new footprint. Other tiles keep their cells whenever they still fit.
        if (resizedIndex != null) reserve(resizedIndex, tiles[resizedIndex].cell)
        for (index in tiles.indices) {
            if (result[index] == null && fits(tiles[index], tiles[index].cell)) reserve(index, tiles[index].cell)
        }
        for (index in tiles.indices) {
            if (result[index] != null) continue
            val tile = tiles[index]
            val firstPage = if (resizedIndex == null) 0 else tile.cell.page.coerceAtLeast(0)
            search@ for (page in firstPage..firstPage + tiles.size) {
                for (row in 0..rows - tile.rows) {
                    for (column in 0..columns - tile.columns) {
                        val cell = Cell(page, column, row)
                        if (fits(tile, cell)) {
                            reserve(index, cell)
                            break@search
                        }
                    }
                }
            }
            check(result[index] != null)
        }
        return result.map { checkNotNull(it) }
    }
}
