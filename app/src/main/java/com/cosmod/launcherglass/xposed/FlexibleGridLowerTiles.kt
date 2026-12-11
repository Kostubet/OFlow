package com.cosmod.launcherglass.xposed

import android.content.res.Configuration
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal class FlexibleGridLowerTiles {
    data class Footprint(val columns: Int, val rows: Int)
    data class Cell(val page: Int, val column: Int, val row: Int)

    private data class Tile(val spec: String, val size: Footprint)
    private data class Page(val columns: Int, val rows: Int, val tiles: List<Tile>, val cells: List<Cell>) {
        val sizes = tiles.map(Tile::size)
        val hasExpandedTiles = sizes.any { it.columns > 1 || it.rows > 1 }
    }
    private data class Change(val spec: String, val size: Any)
    private data class PendingChange(val key: WeakReference<Any>, val change: Change)

    private val previews = WeakHashMap<View, Map<Any, Map<String, FlexibleGridNeighbors.Shift>>>()
    private val pages = WeakHashMap<ViewGroup, Page>()

    fun takePreview(frame: View) = previews.remove(frame).orEmpty()

    fun ownsFrame(frame: View): Boolean = pageFor(frame) != null

    private fun pageFor(frame: View): Page? {
        val recycler = frame.parent as? ViewGroup ?: return null
        return pages[recycler]
    }

    fun install(host: FlexibleGrid.Host, adapter: Class<*>, compact: Any) {
        val int = Int::class.javaPrimitiveType!!
        val flag = Boolean::class.javaPrimitiveType!!
        val span = compact.javaClass
        val columns = span.gridMethod("getColSpan")
        val rows = span.gridMethod("getRowSpan")
        fun footprint(size: Any) = Footprint(columns.invoke(size) as Int, rows.invoke(size) as Int)

        val loc = host.type("com.oplusos.systemui.common.model.Loc")
        val cache = host.type("com.oplusos.systemui.common.model.LocCache")
        val locCache = cache.getField("INSTANCE").get(null)
        val cell = cache.gridMethod("loc", int, int, int)
        val manager = host.type("com.oplus.systemui.qs.base.widget.recyclerview.StaggeredPagerLayoutManager")
        val getRecycler = manager.gridMethod("getRecyclerView")
        val getLayout = manager.gridMethod("getLayoutConfig")
        val setLoc = manager.gridMethod("setLoc", List::class.java)
        val layoutState = manager.getDeclaredField("layoutState").apply { isAccessible = true }
        val rectangles = layoutState.type.gridMethod("getItemLayoutRects")
        val getLocs = getLayout.returnType.gridMethod("getSpecifyLoc")
        val getColumns = getLayout.returnType.gridMethod("getColCount")
        val getRows = getLayout.returnType.gridMethod("getRowCount")
        val mapper = host.edit("viewmodel.TileDataViewModelMapper")
        val mapperCompanion = mapper.getField("Companion").get(null)
        val grid = host.type("com.oplusos.systemui.common.viewholder.GridData")
        val spec = mapperCompanion.javaClass.gridMethod("getSpecFromGridData", grid)
        val size = grid.gridMethod("getSize")
        val id = grid.gridMethod("getUniqueId")
        val copyGrid = grid.gridMethod("copy\$default", grid, span, Any::class.java, int)
        val previousData = adapter.getMethod("getDataList")

        val adapters = WeakHashMap<Any, WeakReference<Any>>()
        val revealAfterResize = WeakHashMap<ViewGroup, Change>()
        val right = host.edit("component.OplusQSTilesComponent")
        val left = host.edit("component.OplusQSLeftBTilesComponent")
        val leftAdapters = WeakHashMap<Any, Unit>()
        val rightManagers = WeakHashMap<Any, WeakReference<Any>>()
        val rebindOnGridChange = WeakHashMap<Any, (Any) -> Unit>()
        val editing = adapter.getDeclaredField("isEditMode").apply { isAccessible = true }
        val enable = adapter.gridMethod("setResizeEnabled", flag)
        val editMode = adapter.gridMethod("updateEditMode\$1", flag)
        val setGridNum = getLayout.returnType.gridMethod("setGridNum", int, int)
        fun flexible(adapter: Any, recycler: View): Boolean =
            adapter !in leftAdapters && recycler.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

        for (component in listOf(right, left)) {
            val getManager = component.gridMethod("getCustomLayoutManager")
            val getAdapter = component.gridMethod("getTileAdapter")
            val bind = component.gridMethod(if (component == right) "bindData" else "bindData\$1", List::class.java)
            val source = component.getDeclaredField("otherAddedTiles").apply { isAccessible = true }
            host.hook(bind, before = true) { hook ->
                val tileAdapter = getAdapter.invoke(hook.thisObject)
                val layoutManager = getManager.invoke(hook.thisObject)
                adapters[tileAdapter] = WeakReference(layoutManager)
                if (component == left) leftAdapters[tileAdapter] = Unit
                else rightManagers[layoutManager] = WeakReference(tileAdapter)
                val recycler = getRecycler.invoke(layoutManager) as View
                if (editing.getBoolean(tileAdapter)) enable.invoke(tileAdapter, flexible(tileAdapter, recycler))
                val owner = WeakReference(hook.thisObject)
                val layout = getLayout.invoke(layoutManager)
                val previousColumns = getColumns.invoke(layout)
                val previousRows = getRows.invoke(layout)
                rebindOnGridChange[layout] = { updated ->
                    if (getColumns.invoke(updated) != previousColumns || getRows.invoke(updated) != previousRows) {
                        owner.get()?.let { bind.invoke(it, source.get(it)) }
                    }
                }
            }
        }

        val submit = adapter.gridMethod("submitList", List::class.java, List::class.java, List::class.java)
        host.hook(submit, before = true) { hook ->
            val layoutManager = adapters[hook.thisObject]?.get() ?: return@hook
            val layout = getLayout.invoke(layoutManager)
            val recycler = getRecycler.invoke(layoutManager) as ViewGroup
            val width = getColumns.invoke(layout) as Int
            val height = getRows.invoke(layout) as Int
            if (width <= 0 || height <= 0) {
                pages.remove(recycler)
                return@hook
            }
            val canResize = flexible(hook.thisObject, recycler)
            val projection = host.projectedRight(hook.thisObject)
            val preserveSpans = canResize || projection != null
            val items = hook.args[0] as List<*>
            val visibleItems = items.map { item ->
                val itemSize = size.invoke(item)
                if (itemSize == compact || preserveSpans && footprint(itemSize).fits(width, height)) item else
                    copyGrid.invoke(null, item, compact, null, 29)
            }
            val tiles = visibleItems.map { Tile(spec.invoke(mapperCompanion, it) as String, footprint(size.invoke(it))) }
            val cells = pack(width, height, tiles.map(Tile::size))
            val placed = if (projection != null && projection.locations.size == items.size && visibleItems == items) {
                projection.locations
            } else {
                cells.map { cell.invoke(locCache, it.page, it.column, it.row) }
            }
            setLoc.invoke(layoutManager, placed)
            if (projection != null) {
                val old = previousData.invoke(hook.thisObject) as List<*>
                if (old.size != visibleItems.size || old.indices.any { i ->
                        id.invoke(old[i]) != id.invoke(visibleItems[i]) || size.invoke(old[i]) != size.invoke(visibleItems[i])
                    }) {
                    (rectangles.invoke(layoutState.get(layoutManager)) as SparseArray<*>).clear()
                    recycler.requestLayout()
                }
            }
            if (canResize) pages[recycler] = Page(width, height, tiles, cells) else pages.remove(recycler)
            if (visibleItems != items) hook.args[0] = visibleItems
        }
        host.hook(setGridNum) { hook ->
            val layout = hook.thisObject ?: return@hook
            rebindOnGridChange[layout]?.invoke(layout)
        }

        val getManager = right.gridMethod("getCustomLayoutManager")
        val getAdapter = right.gridMethod("getTileAdapter")
        val refreshEmptyCell = right.gridMethod("refreshEmptyCell", List::class.java, List::class.java)
        host.hook(refreshEmptyCell, before = true) { hook ->
            val layoutManager = getManager.invoke(hook.thisObject)
            if (getRecycler.invoke(layoutManager) !in pages &&
                host.projectedRight(getAdapter.invoke(hook.thisObject)) == null) return@hook
            hook.args[1] = (getLocs.invoke(getLayout.invoke(layoutManager)) as List<*>).toList()
        }
        val refresh = manager.gridMethod("refreshAllEmptyCell")
        val refreshPages = manager.gridMethod("refreshPageCount", int, flag)
        host.hook(refreshPages, before = true) { hook ->
            val adapter = rightManagers[hook.thisObject]?.get() ?: return@hook
            host.projectedRight(adapter)?.let { hook.args[0] = it.pages }
        }
        val showPage = manager.gridMethod("smoothScrollToPage", int)
        val currentPage = manager.gridMethod("getCurrentPageIndex")
        val pageCount = manager.gridMethod("getPageCount")
        host.hook(refreshEmptyCell) { hook ->
            val layoutManager = getManager.invoke(hook.thisObject)
            val recycler = getRecycler.invoke(layoutManager) as ViewGroup
            val projection = host.projectedRight(getAdapter.invoke(hook.thisObject))
            if (projection != null) {
                refreshPages.invoke(layoutManager, projection.pages, false)
                return@hook
            }
            val page = pages[recycler] ?: return@hook
            refresh.invoke(layoutManager)
            val resized = revealAfterResize[recycler] ?: return@hook
            val resizeIndex = page.tiles.indexOfFirst { it.spec == resized.spec }
            if (resizeIndex < 0) {
                revealAfterResize.remove(recycler)
                return@hook
            }
            if (page.sizes[resizeIndex] != footprint(resized.size)) return@hook
            val destination = page.cells[resizeIndex].page
            if (destination >= (pageCount.invoke(layoutManager) as Int)) return@hook
            revealAfterResize.remove(recycler)
            if (currentPage.invoke(layoutManager) != destination) showPage.invoke(layoutManager, destination)
        }
        val findPageCount = right.gridMethod("getNewPageCount", List::class.java)
        val addingArea = right.getDeclaredField("addingArea").apply { isAccessible = true }
        val others = addingArea.type.getField("OTHER_LIST").get(null)
        host.hook(findPageCount) { hook ->
            if (addingArea.get(hook.thisObject) != others) return@hook
            val layoutManager = getManager.invoke(hook.thisObject)
            val page = pages[getRecycler.invoke(layoutManager)] ?: return@hook
            if (!page.hasExpandedTiles) return@hook
            val last = page.cells.lastOrNull()?.page ?: return@hook
            val filled = page.cells.indices.sumOf { i ->
                if (page.cells[i].page == last) page.tiles[i].size.columns * page.tiles[i].size.rows else 0
            }
            hook.result = last + if (filled == page.columns * page.rows) 2 else 1
        }
        val drag = host.edit("component.proxy.DragCallbackProxy")
        val dragRecycler = drag.getDeclaredField("hostRecyclerView").apply { isAccessible = true }
        val startCol = loc.gridMethod("getStartCol")
        val startRow = loc.gridMethod("getStartRow")
        val pageIndex = loc.gridMethod("getPageIndex")
        host.hook(drag.gridMethod("locToPosition", loc), before = true) { hook ->
            val page = pages[dragRecycler.get(hook.thisObject)] ?: return@hook
            if (!page.hasExpandedTiles) return@hook
            val target = hook.args[0]
            val cellTarget = Cell(pageIndex.invoke(target) as Int, startCol.invoke(target) as Int, startRow.invoke(target) as Int)
            if (cellTarget.page < 0 || cellTarget.column !in 0 until page.columns || cellTarget.row !in 0 until page.rows) {
                return@hook
            }
            hook.result = tileIndexAt(page.cells, page.sizes, cellTarget)
        }

        val holder = host.edit("view.viewholder.BaseEditableViewHolder")
        val getFrame = holder.gridMethod("getDeformationContainer")
        val getData = holder.getMethod("getData")
        val callback = host.edit("view.viewholder.BaseEditableViewHolder\$onViewCreated\$3")
        val owner = callback.getDeclaredField("this\$0").apply { isAccessible = true }
        val lastSize = holder.getDeclaredField("lastSpanSize").apply { isAccessible = true }
        val personal = holder.getDeclaredField("isPersonalArea").apply { isAccessible = true }

        host.hook(callback.gridMethod("getActualSupportSize", List::class.java), before = true) { hook ->
            val viewHolder = owner.get(hook.thisObject)
            if (personal.getBoolean(viewHolder)) return@hook
            val frame = getFrame.invoke(viewHolder) as View
            previews.remove(frame)
            val page = pageFor(frame) ?: return@hook
            val item = getData.invoke(viewHolder) ?: return@hook
            val tileSpec = spec.invoke(mapperCompanion, item)
            val target = page.tiles.indexOfFirst { it.spec == tileSpec }
            if (target < 0) return@hook
            val shapes = page.sizes.toMutableList()
            val actualSize = size.invoke(item)
            lastSize.set(viewHolder, actualSize)
            val supported = ArrayList<Any>()
            val offsets = LinkedHashMap<Any, Map<String, FlexibleGridNeighbors.Shift>>()
            for (candidate in (hook.args[0] as List<*>).filterNotNull()) {
                val shape = footprint(candidate)
                if (!shape.fits(page.columns, page.rows)) continue
                shapes[target] = shape
                val next = pack(page.columns, page.rows, shapes)
                supported.add(candidate)
                if (!host.motion.animationsEnabled || next[target] != page.cells[target]) continue
                val pageIndex = page.cells[target].page
                offsets[candidate] = buildMap {
                    for (i in next.indices) {
                        val current = page.cells[i]
                        val moved = next[i]
                        if (i == target || current.page != pageIndex || moved == current) continue
                        val delta = FlexibleGridNeighbors.Shift(
                            moved.column - current.column,
                            moved.row - current.row,
                            moved.page - current.page,
                        )
                        put(page.tiles[i].spec, delta)
                    }
                }
            }
            if (actualSize !in supported) supported.add(actualSize)
            if (offsets.isNotEmpty()) previews[frame] = offsets
            hook.result = supported
        }

        val continuation = host.type("kotlin.coroutines.Continuation")
        val repository = host.edit("data.repo.SepMemTileConfigRepository")
        val config = host.edit("data.model.TileConfig")
        val getSpec = config.gridMethod("getTileSpec")
        val getSize = config.gridMethod("getSize")
        val getLocation = config.gridMethod("getLocation")
        val getSupport = config.gridMethod("getSupportSizes")
        val copy = config.gridMethod("copy", String::class.java, span, loc, List::class.java)
        fun resize(tile: Any, requested: Any): Any {
            val supported = getSupport.invoke(tile) as List<*>
            if (requested == getSize.invoke(tile) || requested !in supported) return tile
            return copy.invoke(tile, getSpec.invoke(tile), requested, getLocation.invoke(tile), supported)
        }

        val model = host.edit("viewmodel.TileEditViewModel")
        val interactor = model.getDeclaredField("tileEditInteractor").apply { isAccessible = true }
        val currentRepository = interactor.type.getDeclaredField("tileConfigRepoInEdit").apply { isAccessible = true }
        val intent = host.edit("viewmodel.TileEditIntent")
        val deform = host.edit("viewmodel.TileEditIntent\$DeformTileIntent").getConstructor(int, span)
        val send = holder.gridMethod("sendIntent", intent)
        val position = holder.getMethod("getPosition")
        val requests = ArrayList<PendingChange>()
        host.hook(callback.gridMethod("onSizeUpdated", span), before = true) { hook ->
            val viewHolder = owner.get(hook.thisObject)
            if (personal.getBoolean(viewHolder)) return@hook
            val frame = getFrame.invoke(viewHolder) as View
            val recycler = frame.parent as? ViewGroup ?: return@hook
            val page = pages[recycler] ?: return@hook
            val item = getData.invoke(viewHolder) ?: return@hook
            val target = position.invoke(viewHolder) as Int
            if (target >= 0 && hook.args[0] != size.invoke(item)) {
                val key = spec.invoke(mapperCompanion, item) as String
                val destination = page.tiles.indexOfFirst { it.spec == key }
                if (destination >= 0) {
                    val change = Change(key, hook.args[0])
                    val shape = footprint(change.size)
                    if (shape.fits(page.columns, page.rows)) {
                        val sizes = page.sizes.toMutableList()
                        sizes[destination] = shape
                        val newCell = pack(page.columns, page.rows, sizes)[destination]
                        if (newCell.page != page.cells[destination].page) revealAfterResize[recycler] = change
                        else revealAfterResize.remove(recycler)
                        val resizeIntent = deform.newInstance(target, change.size)
                        requests.removeAll { it.key.get() == null }
                        requests.add(PendingChange(WeakReference(resizeIntent), change))
                        send.invoke(viewHolder, resizeIntent)
                    }
                }
            }
            hook.result = null
        }

        val processor = host.edit("viewmodel.TileEditViewModel\$processIntentOfOthers\$2")
        val label = processor.getDeclaredField("label").apply { isAccessible = true }
        val received = processor.getDeclaredField("\$uiIntent").apply { isAccessible = true }
        val viewModel = processor.getDeclaredField("this\$0").apply { isAccessible = true }
        val events = repository.getDeclaredField("changeEvents").apply { isAccessible = true }
        val emit = events.type.gridMethod("emit", Any::class.java, continuation)
        val replace = host.edit("data.repo.changeaction.ReplaceTiles")
        val replaceConstructor = replace.getConstructor(List::class.java, List::class.java)
        // The OEM edit queue applies the requested size to its latest list when this action is consumed.
        val actions = ArrayList<PendingChange>()
        host.hook(processor.gridMethod("invokeSuspend", Any::class.java), before = true) { hook ->
            val task = hook.thisObject
            if (label.getInt(task) != 0) return@hook
            val accepted = received.get(task)
            val requestIndex = requests.indexOfFirst { it.key.get() === accepted }
            if (requestIndex < 0) return@hook
            val change = requests.removeAt(requestIndex).change
            val repo = currentRepository.get(interactor.get(viewModel.get(task)))
            if (!repository.isInstance(repo)) return@hook
            val action = replaceConstructor.newInstance(null, null)
            synchronized(actions) {
                actions.removeAll { it.key.get() == null }
                actions.add(PendingChange(WeakReference(action), change))
            }
            // Label 3 is the stock continuation for an Others drag, which only checks for failure on resumption.
            label.setInt(task, 3)
            hook.result = try {
                emit.invoke(events.get(repo), action, task)
            } catch (error: Exception) {
                label.setInt(task, 0)
                throw error
            }
        }

        val pair = host.type("kotlin.Pair")
        val first = pair.gridMethod("getFirst")
        val second = pair.gridMethod("getSecond")
        val newPair = pair.getConstructor(Any::class.java, Any::class.java)
        val apply = replace.gridMethod("applyAB", List::class.java, host.edit("data.model.GridInfoEntity"),
            List::class.java, continuation)
        host.hook(apply, before = true) { hook ->
            val request = synchronized(actions) {
                val index = actions.indexOfFirst { it.key.get() === hook.thisObject }
                if (index >= 0) actions.removeAt(index).change else null
            } ?: return@hook
            val lower = (hook.args[2] as List<*>).map { tile ->
                if (tile != null && getSpec.invoke(tile) == request.spec) resize(tile, request.size) else tile
            }
            hook.result = newPair.newInstance(hook.args[0], lower)
        }

        val loader = host.edit("data.repo.SepUserTileConfigRepository\$loadTilesFromDb\$3")
        val userId = loader.getDeclaredField("\$userId").apply { isAccessible = true }
        val entityCache = host.edit("data.model.SepTileEntityCache")
        val entities = entityCache.getDeclaredField("sepTiltEntityCache").apply { isAccessible = true }
        val entitySize = host.edit("data.model.SepTileEntity").gridMethod("getTileSize")
        host.hook(loader.gridMethod("invokeSuspend", Any::class.java)) { hook ->
            val loaded = hook.result ?: return@hook
            if (!pair.isInstance(loaded)) return@hook
            val saved = (entities.get(null) as Map<*, *>)[userId.getInt(hook.thisObject)] as? Map<*, *> ?: return@hook
            val lower = second.invoke(loaded) as List<*>
            val restored = lower.map { tile ->
                val entity = saved[getSpec.invoke(tile)] ?: return@map tile
                resize(requireNotNull(tile), entitySize.invoke(entity))
            }
            if (restored != lower) hook.result = newPair.newInstance(first.invoke(loaded), restored)
        }
        host.hook(editMode) { hook ->
            if (hook.args[0] != true) return@hook
            val layoutManager = adapters[hook.thisObject]?.get() ?: return@hook
            enable.invoke(hook.thisObject, flexible(hook.thisObject, getRecycler.invoke(layoutManager) as View))
        }
    }

    companion object {
        fun pack(columns: Int, rows: Int, sizes: List<Footprint>): List<Cell> {
            require(columns > 0 && rows > 0)
            val occupied = BooleanArray(columns * rows)
            var page = 0
            var cursor = 0
            return sizes.map { size ->
                require(size.fits(columns, rows))
                var placed: Cell? = null
                while (placed == null) {
                    if (cursor == occupied.size) {
                        page++
                        occupied.fill(false)
                        cursor = 0
                    }
                    val col = cursor % columns
                    val row = cursor / columns
                    if (col + size.columns <= columns && row + size.rows <= rows &&
                        (row until row + size.rows).all { y ->
                            (col until col + size.columns).none { x -> occupied[y * columns + x] }
                        }
                    ) {
                        for (y in row until row + size.rows) {
                            occupied.fill(true, y * columns + col, y * columns + col + size.columns)
                        }
                        placed = Cell(page, col, row)
                    }
                    cursor++
                }
                placed
            }
        }

        fun tileIndexAt(cells: List<Cell>, sizes: List<Footprint>, target: Cell): Int {
            for (i in cells.indices) {
                val cell = cells[i]
                val size = sizes[i]
                if (cell.page > target.page || cell.page == target.page &&
                    (cell.row > target.row || cell.row == target.row && cell.column > target.column)) return i
                if (cell.page == target.page && target.column in cell.column until cell.column + size.columns &&
                    target.row in cell.row until cell.row + size.rows) return i
            }
            return cells.size
        }

        private fun Footprint.fits(columns: Int, rows: Int) =
            this.columns in 1..columns && this.rows in 1..rows
    }
}
