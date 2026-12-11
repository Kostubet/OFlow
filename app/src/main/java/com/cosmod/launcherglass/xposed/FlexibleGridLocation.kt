package com.cosmod.launcherglass.xposed

/** Keeps the native placement algorithms, extending their single-page occupancy storage. */
internal object FlexibleGridLocation {
    fun install(host: FlexibleGrid.Host) {
        val int = Int::class.javaPrimitiveType!!
        val helper = host.edit("data.algorithm.LocationAlgHelper")
        val config = host.edit("data.model.TileConfig")
        val grid = host.edit("data.model.GridInfoEntity")
        val location = config.gridMethod("getLocation")
        val size = config.gridMethod("getSize")
        val spec = config.gridMethod("getTileSpec")
        val loc = location.returnType
        val page = loc.gridMethod("getPageIndex")
        val column = loc.gridMethod("getStartCol")
        val row = loc.gridMethod("getStartRow")
        val width = size.returnType.gridMethod("getColSpan")
        val height = size.returnType.gridMethod("getRowSpan")
        val gridColumns = grid.gridMethod("getGridCol")
        val gridRows = grid.gridMethod("getGridRow")
        val dimensions = helper.getDeclaredField("gridInfo").apply { isAccessible = true }
        val indexField = helper.getDeclaredField("tileIndexMap").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val indexes = indexField.get(null) as MutableMap<String, Int>
        val cells = FlexibleGridPageCells<Any>()

        val refresh = helper.gridMethod("refreshPageUseInfos", grid, List::class.java)
        val add = helper.gridMethod("addPageUseInfo", int)
        val get = helper.gridMethod("getLocTile", loc)
        val used = helper.gridMethod("isLocationUsed", loc)
        val update = helper.gridMethod("updateLocUseInfo", config, loc)
        val clear = helper.gridMethod("clearPageUsesInfos")

        // These short storage methods may already be inlined into the OEM algorithms by ART.
        val callers = listOf(helper, host.edit("data.algorithm.DeformAlgHelper"),
            host.edit("viewmodel.interactor.TileRestoreInteractor"))
        for (caller in callers) caller.declaredMethods.forEach(host::avoidInlining)
        host.edit("viewmodel.interactor.TileEditInteractor").declaredMethods
            .filter { it.name == "exitEditMode" }.forEach(host::avoidInlining)

        host.hook(refresh, before = true) { hook ->
            val info = hook.args[0]
            val tiles = hook.args[1] as List<*>
            cells.reset(gridColumns.invoke(info) as Int, gridRows.invoke(info) as Int)
            dimensions.set(null, info)
            indexes.clear()
            for ((index, tile) in tiles.withIndex()) {
                val cell = location.invoke(tile)
                val span = size.invoke(tile)
                cells.fill(page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int,
                    width.invoke(span) as Int, height.invoke(span) as Int, checkNotNull(tile))
                indexes[spec.invoke(tile) as String] = index
            }
            hook.result = null
        }
        host.hook(add, before = true) { hook ->
            cells.addPage(hook.args[0] as Int)
            hook.result = null
        }
        host.hook(get, before = true) { hook ->
            val cell = hook.args[0]
            hook.result = cells[page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int]
        }
        host.hook(used, before = true) { hook ->
            val cell = hook.args[0]
            hook.result = cells[page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int] != null
        }
        host.hook(update, before = true) { hook ->
            val cell = hook.args[1]
            cells[page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int] = hook.args[0]
            hook.result = null
        }
        // The original method still clears the native tile-index map on editor exit.
        host.hook(clear) { cells.clear() }
    }
}

/** Sparse pages avoid a fixed page limit and allocate only when a page is first occupied. */
internal class FlexibleGridPageCells<T : Any> {
    private var columns = 0
    private var rows = 0
    private val pages = HashMap<Int, Array<Any?>>()

    fun reset(columns: Int, rows: Int) {
        require(columns > 0 && rows > 0)
        if (this.columns != columns || this.rows != rows) clear()
        else pages.values.forEach { it.fill(null) }
        this.columns = columns
        this.rows = rows
    }

    fun clear() = pages.clear()

    fun addPage(page: Int) {
        if (page < 0 || columns == 0 || rows == 0) return
        pages.getOrPut(page) { arrayOfNulls(columns * rows) }
    }

    private fun valid(page: Int, column: Int, row: Int) =
        page >= 0 && column >= 0 && column < columns && row >= 0 && row < rows

    @Suppress("UNCHECKED_CAST")
    operator fun get(page: Int, column: Int, row: Int): T? =
        if (valid(page, column, row)) pages[page]?.get(row * columns + column) as T? else null

    operator fun set(page: Int, column: Int, row: Int, tile: T?) {
        if (!valid(page, column, row)) return
        if (tile != null) addPage(page)
        pages[page]?.set(row * columns + column, tile)
    }

    fun fill(page: Int, column: Int, row: Int, width: Int, height: Int, tile: T) {
        if (width <= 0 || height <= 0 || column < 0 || row < 0 ||
            column > columns - width || row > rows - height) return
        for (y in row until row + height) {
            for (x in column until column + width) this[page, x, y] = tile
        }
    }
}
