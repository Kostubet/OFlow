package com.cosmod.launcherglass.xposed

import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.SparseArray
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One placed list, using the OEM personal pager and the OEM landscape mapper. */
internal object FlexibleGridUnified {
    @Volatile private var logicalRows = 8

    fun prepare(database: SQLiteDatabase) {
        // Move no tile records here: the repository restores B's order from expand_info links.
        database.execSQL("UPDATE sep_edit_grid_size_table SET grid_col = 4, grid_row = ?", arrayOf(logicalRows))
    }

    fun install(host: FlexibleGrid.Host, context: Context) {
        FlexibleGridLocation.install(host)
        val int = Int::class.javaPrimitiveType!!
        val flag = Boolean::class.javaPrimitiveType!!
        val continuation = host.type("kotlin.coroutines.Continuation")
        val continuationImpl = host.type("kotlin.coroutines.jvm.internal.ContinuationImpl")
        val pair = host.type("kotlin.Pair")
        val first = pair.gridMethod("getFirst")
        val second = pair.gridMethod("getSecond")
        val newPair = pair.getConstructor(Any::class.java, Any::class.java)
        val config = host.edit("data.model.TileConfig")
        val spec = config.gridMethod("getTileSpec")
        val size = config.gridMethod("getSize")
        val location = config.gridMethod("getLocation")
        val support = config.gridMethod("getSupportSizes")
        val span = size.returnType
        val columns = span.gridMethod("getColSpan")
        val rows = span.gridMethod("getRowSpan")
        val loc = location.returnType
        val page = loc.gridMethod("getPageIndex")
        val column = loc.gridMethod("getStartCol")
        val row = loc.gridMethod("getStartRow")
        val locCache = host.type("com.oplusos.systemui.common.model.LocCache")
        val cache = locCache.getField("INSTANCE").get(null)
        val newLoc = locCache.gridMethod("loc", int, int, int)
        val newConfig = config.getConstructor(String::class.java, span, loc, List::class.java)

        fun footprint(tile: Any?): FlexibleGridPlacement.Tile {
            val bounds = size.invoke(tile)
            val cell = location.invoke(tile)
            return FlexibleGridPlacement.Tile(columns.invoke(bounds) as Int, rows.invoke(bounds) as Int,
                FlexibleGridPlacement.Cell(page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int))
        }

        fun placed(input: List<*>, columnCount: Int = 4, rowCount: Int = logicalRows,
            separatePages: Boolean = false): List<*> {
            val tiles = input.map(::footprint)
            val cells = if (separatePages) FlexibleGridPlacement.placeByPage(tiles, columnCount, rowCount)
                else FlexibleGridPlacement.place(tiles, columnCount, rowCount)
            var changed = false
            val result = input.mapIndexed { index, tile ->
                val cell = cells[index]
                if (cell == tiles[index].cell) tile else {
                    changed = true
                    newConfig.newInstance(spec.invoke(tile), size.invoke(tile),
                        newLoc.invoke(cache, cell.page, cell.column, cell.row), support.invoke(tile))
                }
            }
            return if (changed) result else input
        }
        fun normalize(value: Any?): Any? {
            if (!pair.isInstance(value)) return value
            val top = first.invoke(value) as List<*>
            val bottom = second.invoke(value) as List<*>
            val seen = HashSet<String>()
            val all = (top.asSequence() + bottom.asSequence()).filter { tile ->
                config.isInstance(tile) && (spec.invoke(tile) as String).let { it.isNotEmpty() && seen.add(it) }
            }.toList()
            val output = placed(all)
            return if (bottom.isEmpty() && output == top) value else newPair.newInstance(output, emptyList<Any>())
        }

        val repository = host.edit("data.repo.SepUserTileConfigRepository")
        val grid = host.edit("data.model.GridInfoEntity")
        val gridUser = grid.gridMethod("getUserId")
        val gridColumns = grid.gridMethod("getGridCol")
        val gridRows = grid.gridMethod("getGridRow")
        val newGrid = grid.getConstructor(int, int, int)
        fun currentGrid(value: Any): Any =
            if (gridColumns.invoke(value) == 4 && gridRows.invoke(value) == logicalRows) value
            else newGrid.newInstance(gridUser.invoke(value), 4, logicalRows)
        val gridSync = GridSync(host, repository, grid, continuation)
        val defaults = host.edit("data.repo.SepDefaultGridInfoRepository").gridMethod("getDefaultGridInfo")
        host.hook(defaults) { hook ->
            val dimensions = hook.result as? List<*> ?: return@hook
            if (dimensions.size == 2) hook.result = listOf("4", logicalRows.toString())
        }
        host.hook(repository.gridMethod("changeGridInfo", int, int, continuation), before = true) { hook ->
            hook.args[0] = 4
            hook.args[1] = logicalRows
        }
        // ColorOS's implementation returns emptyList() here, discarding every placed tile.
        val gridChange = host.edit("data.repo.changeaction.ChangeGridInfoAction")
        host.hook(gridChange.gridMethod("apply", List::class.java, grid, continuation), before = true) { hook ->
            val input = hook.args[0] as List<*>
            hook.result = input // An unknown footprint must never fall through to the OEM's empty list.
            hook.result = placed(input)
        }
        host.hook(repository.gridMethod("loadTilesFromDbOrDefault", int, continuationImpl)) { hook ->
            if (pair.isInstance(hook.result)) gridSync.attach(hook.thisObject)
            hook.result = normalize(hook.result)
        }
        host.hook(repository.gridMethod("setTileConfigs", List::class.java, List::class.java, continuation), before = true) { hook ->
            // Null is an OEM partial update; never turn it into an empty list.
            val top = hook.args[0] as? List<*> ?: return@hook
            val bottom = hook.args[1] as? List<*> ?: return@hook
            val result = normalize(newPair.newInstance(top, bottom))
            hook.args[0] = first.invoke(result)
            hook.args[1] = second.invoke(result)
        }

        val locationHelper = host.edit("data.algorithm.LocationAlgHelper")
        val locationHelperInstance = locationHelper.getField("INSTANCE").get(null)
        val refreshCells = locationHelper.gridMethod("refreshPageUseInfos", grid, List::class.java)
        val sortTiles = locationHelper.gridMethod("sortTilesByLocation", List::class.java)
        fun resize(input: List<*>, index: Int, requested: Any): List<*>? {
            val target = input.getOrNull(index) ?: return null
            if (requested == size.invoke(target) || requested !in (support.invoke(target) as List<*>)) return null
            val width = columns.invoke(requested) as Int
            val height = rows.invoke(requested) as Int
            if (width !in 1..4 || height !in 1..logicalRows) return null
            val before = input.map(::footprint)
            val resized = FlexibleGridPlacement.resize(before, index, width, height, 4, logicalRows)
            val result = input.mapIndexed { i, tile ->
                if (before[i] == resized[i]) tile else {
                    val cell = resized[i].cell
                    newConfig.newInstance(spec.invoke(tile), if (i == index) requested else size.invoke(tile),
                        newLoc.invoke(cache, cell.page, cell.column, cell.row), support.invoke(tile))
                }
            }
            return sortTiles.invoke(locationHelperInstance, result) as List<*>
        }

        val reducing = ThreadLocal<Int>()
        for (name in listOf("SepUserTileConfigRepository\$loadTileUiConfigIfNeeded\$2\$2",
            "SepMemTileConfigRepository\$initFlow\$2\$1")) {
            val reducer = host.edit("data.repo.$name")
            val label = reducer.getDeclaredField("label").apply { isAccessible = true }
            val invoke = reducer.gridMethod("invokeSuspend", Any::class.java)
            host.avoidInlining(invoke)
            host.scope(invoke, reducing)
            host.hook(invoke, before = true) { hook ->
                if (label.getInt(hook.thisObject) == 1) hook.args[0] = normalize(hook.args[0])
            }
            host.hook(invoke) { hook -> hook.result = normalize(hook.result) }
        }
        val memory = host.edit("data.repo.SepMemTileConfigRepository")
        val deform = host.edit("data.repo.changeaction.DeformAction")
        val newDeform = deform.getConstructor(int, span, flag)
        val replace = host.edit("data.repo.changeaction.ReplaceTiles")
        val replacementTop = replace.gridMethod("getNewTilesWithLoc")
        val replacementBottom = replace.gridMethod("getNewTilesNonLoc")
        val pending = WeakHashMap<Any, Pair<String, Any>>()
        for (name in listOf("BaseActionForA", "BaseActionForB", "BaseActionForAB")) {
            val action = host.edit("data.repo.changeaction.$name")
            val apply = action.gridMethod("apply", List::class.java, grid, List::class.java, continuation)
            host.hook(apply, before = true) { hook ->
                if (reducing.get() != null) {
                    hook.args[1]?.let { hook.args[1] = currentGrid(it) }
                    if (replace.isInstance(hook.thisObject)) {
                        val top = replacementTop.invoke(hook.thisObject) as? List<*>
                        if (top != null) {
                            // Native replacement drops one-column tiles when persisting a full editor layout.
                            val bottom = replacementBottom.invoke(hook.thisObject) ?: hook.args[2] ?: emptyList<Any>()
                            hook.result = normalize(newPair.newInstance(top, bottom))
                            return@hook
                        }
                    }
                }
                if (!deform.isInstance(hook.thisObject)) return@hook
                val request = synchronized(pending) { pending.remove(hook.thisObject) } ?: return@hook
                val previous = hook.args[0] as List<*>
                val index = previous.indexOfFirst { spec.invoke(it) == request.first }
                val next = resize(previous, index, request.second) ?: previous
                refreshCells.invoke(null, currentGrid(hook.args[1]), next)
                hook.result = newPair.newInstance(next, hook.args[2] ?: emptyList<Any>())
                GlassLogger.limited(FlexibleGrid.TAG, "personal_resize_commit") { "Committed Quick Settings resize ${request.second}" }
            }
            host.hook(apply) { hook ->
                // The mapper is intentionally outside this scope: it owns the landscape projection.
                if (reducing.get() != null) hook.result = normalize(hook.result)
            }
        }
        val memoryConstructor = memory.declaredConstructors.single {
            it.parameterCount == 6 && it.parameterTypes[2] == grid
        }
        host.hook(memoryConstructor, before = true) { hook -> hook.args[2] = currentGrid(hook.args[2]) }
        val editCollector = host.edit("viewmodel.interactor.TileEditInteractor\$enterEditMode\$2\$2")
        host.hook(editCollector.getDeclaredConstructor(grid, continuation), before = true) { hook ->
            hook.args[0] = currentGrid(hook.args[0])
        }
        val interactor = host.edit("viewmodel.interactor.TileEditInteractor")
        val holder = host.edit("view.viewholder.BaseEditableViewHolder")
        val callback = host.edit("view.viewholder.BaseEditableViewHolder\$onViewCreated\$3")
        val callbackOwner = callback.getDeclaredField("this\$0").apply { isAccessible = true }
        val personal = holder.getDeclaredField("isPersonalArea").apply { isAccessible = true }
        val lastSize = holder.getDeclaredField("lastSpanSize").apply { isAccessible = true }
        val holderFrame = holder.gridMethod("getDeformationContainer")
        val holderPosition = holder.getMethod("getPosition")
        val holderModel = holder.getMethod("getViewModel")
        val modelInteractor = host.edit("viewmodel.TileEditViewModel")
            .getDeclaredField("tileEditInteractor").apply { isAccessible = true }
        val flow = interactor.getDeclaredField("tileConfigs").apply { isAccessible = true }
        val gridValue = flow.type.getMethod("getValue")
        fun editingInteractor(owner: Any): Any? {
            val model = holderModel.invoke(owner)
            return if (modelInteractor.declaringClass.isInstance(model)) modelInteractor.get(model) else null
        }
        fun tilesInEditor(edit: Any): List<*>? {
            val latest = flow.get(edit)?.let { gridValue.invoke(it) } ?: return null
            return first.invoke(latest) as List<*>
        }

        val editRepository = interactor.getDeclaredField("tileConfigRepoInEdit").apply { isAccessible = true }
        val editEvents = memory.getDeclaredField("changeEvents").apply { isAccessible = true }
        val emitDecision = editEvents.type.gridMethod("emit", Any::class.java, continuation)
        val finishDrag = host.edit("viewmodel.TileEditIntent\$DragEndIntent").getField("INSTANCE").get(null)
        val send = holder.gridMethod("sendIntent", host.edit("viewmodel.TileEditIntent"))
        val emptyContext = host.type("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null)
        val suspended = host.type("kotlin.coroutines.intrinsics.CoroutineSingletons")
            .getField("COROUTINE_SUSPENDED").get(null)
        val throwOnFailure = host.type("kotlin.ResultKt").getMethod("throwOnFailure", Any::class.java)
        val main = Handler(Looper.getMainLooper())
        val updateInner = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
            .gridMethod("updateInnerView", View::class.java, span)
        host.avoidInlining(updateInner)
        host.hook(callback.gridMethod("onSizeUpdated", span), before = true) { hook ->
            val owner = callbackOwner.get(hook.thisObject)
            if (!personal.getBoolean(owner)) return@hook
            val requested = hook.args[0]
            GlassLogger.limited(FlexibleGrid.TAG, "personal_resize_release") { "Released Quick Settings resize $requested" }
            val edit = editingInteractor(owner) ?: return@hook
            val store = editRepository.get(edit)
            if (!memory.isInstance(store)) return@hook
            val tiles = tilesInEditor(edit) ?: return@hook
            val index = holderPosition.invoke(owner) as Int
            val tile = tiles.getOrNull(index) ?: return@hook
            if (requested == size.invoke(tile) || requested !in (support.invoke(tile) as List<*>)) return@hook
            val action = newDeform.newInstance(index, requested, false)
            synchronized(pending) { pending[action] = (spec.invoke(tile) as String) to requested }
            val finish = {
                if (editRepository.get(edit) === store) send.invoke(owner, finishDrag)
            }
            val completion = Proxy.newProxyInstance(continuation.classLoader, arrayOf(continuation)) { _, method, args ->
                when (method.name) {
                    "getContext" -> emptyContext
                    "resumeWith" -> {
                        runCatching { throwOnFailure.invoke(null, args!![0]) }
                            .onFailure { GlassLogger.e(FlexibleGrid.TAG, "Quick Settings resize could not be saved", it) }
                        main.post { finish() }
                        null
                    }
                    else -> null
                }
            }
            // Apply the span by tile spec against the latest list when the stock edit queue consumes the action.
            val result = emitDecision.invoke(editEvents.get(store), action, completion)
            hook.result = null
            GlassLogger.limited(FlexibleGrid.TAG, "personal_resize_queue") { "Queued Quick Settings resize $requested" }
            if (result !== suspended) main.post { finish() }
        }
        val previews = WeakHashMap<View, Map<Any, Map<String, FlexibleGridNeighbors.Shift>>>()
        host.personalResizePreview = { previews.remove(it).orEmpty() }
        host.avoidInlining(holderFrame.returnType.gridMethod("getCurrSupportSize"))
        host.hook(callback.gridMethod("getActualSupportSize", List::class.java), before = true) { hook ->
            val owner = callbackOwner.get(hook.thisObject)
            if (!personal.getBoolean(owner)) return@hook
            val frame = holderFrame.invoke(owner) as View
            previews.remove(frame)
            val edit = editingInteractor(owner) ?: return@hook
            val tiles = tilesInEditor(edit) ?: return@hook
            val index = holderPosition.invoke(owner) as Int
            val tile = tiles.getOrNull(index) ?: return@hook
            val allowed = support.invoke(tile) as List<*>
            val saved = size.invoke(tile)
            lastSize.set(owner, saved)
            val options = (hook.args[0] as List<*>).filterNotNull().filter { candidate ->
                (candidate == saved || candidate in allowed) &&
                    (columns.invoke(candidate) as Int) in 1..4 && (rows.invoke(candidate) as Int) in 1..logicalRows
            }
            if (options.isEmpty()) return@hook
            val before = tiles.map(::footprint)
            if (host.motion.animationsEnabled) {
                val originPage = before[index].cell.page
                previews[frame] = options.associateWith { candidate ->
                    val planned = FlexibleGridPlacement.resize(before, index, columns.invoke(candidate) as Int,
                        rows.invoke(candidate) as Int, 4, logicalRows)
                    buildMap {
                        for (i in before.indices) {
                            val oldCell = before[i].cell
                            val next = planned[i].cell
                            if (i == index || oldCell.page != originPage || next == oldCell) continue
                            put(spec.invoke(tiles[i]) as String, FlexibleGridNeighbors.Shift(
                                next.column - oldCell.column, next.row - oldCell.row, next.page - oldCell.page))
                        }
                    }
                }
            }
            hook.result = options
        }
        runCatching { installLandscapeMapper(host, { currentGrid(it) }) { input, width, height ->
            sortTiles.invoke(locationHelperInstance, placed(input, width, height, separatePages = true)) as List<*>
        } }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "landscape_mapper") { "Native landscape projection: $error" }
        }
        installGeometry(host, int, flag, gridSync::request)
        val display = runCatching { FlexibleGridDisplay(host, context, continuation).also { it.install() } }
            .onFailure { GlassLogger.e(FlexibleGrid.TAG, "Native tile display projection unavailable", it) }.getOrNull()
        preserveSavedCells(host, continuation, display)
        runCatching { installTilePicker(host, flag) }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "tile_picker") { "Native tile picker sizing: $error" }
        }
        FlexibleGridPager.install(host)
    }

    private fun installTilePicker(host: FlexibleGrid.Host, flag: Class<*>) {
        val picker = host.qs("addtile.AddTileComponent")
        val personalHeight = picker.gridMethod("getAHeight")
        val lowerHeight = picker.gridMethod("getBHeight")
        val transitions = listOf(picker.gridMethod("onEnterEditMode", flag), picker.gridMethod("onExitAddingMode", flag),
            picker.gridMethod("onEnterAddingMode", flag, flag, android.os.Bundle::class.java))
        transitions.forEach(host::avoidInlining)
        host.hook(lowerHeight) { hook ->
            // In the combined grid the lower area can have zero rows. The native picker still
            // uses that area to size itself when invoked from an empty personal cell.
            hook.result = maxOf(hook.result as Int, personalHeight.invoke(hook.thisObject) as Int)
        }
    }

    private fun installLandscapeMapper(host: FlexibleGrid.Host, currentGrid: (Any) -> Any,
        place: (List<*>, Int, Int) -> List<*>) {
        val grid = host.edit("data.model.GridInfoEntity")
        val gridColumns = grid.gridMethod("getGridCol")
        val gridRows = grid.gridMethod("getGridRow")
        val size = host.edit("data.model.TileConfig").gridMethod("getSize")
        val columns = size.returnType.gridMethod("getColSpan")
        val rows = size.returnType.gridMethod("getRowSpan")
        val landInput = host.edit("data.algorithm.LandscapeInputData")
        val newLandInput = landInput.getConstructor(List::class.java, grid, grid)
        val destination = landInput.gridMethod("getDstGridInfo")
        val algorithmInput = host.edit("data.algorithm.BaseInputData")
        val source = algorithmInput.gridMethod("getGridInfo")
        val sourceTiles = algorithmInput.gridMethod("getTiles")
        val landAlgorithm = host.edit("data.algorithm.LandscapeMappingAlg")
        val project = landAlgorithm.gridMethod("process", landInput)
        val algorithms = host.edit("data.algorithm.LocationAlgManager")
        val registry = algorithms.getDeclaredField("algorithms").apply { isAccessible = true }.get(null) as Map<*, *>
        val landscapeAction = "ACTION_LAND_MAP"
        val mapper = (registry[landscapeAction] as? List<*>)?.singleOrNull(landAlgorithm::isInstance) ?: return
        val map = algorithms.gridMethod("startLocationAlgorithm", String::class.java, algorithmInput)
        val mapperFlow = host.edit("data.repo.SepTileConfigMapperRepository\$initFlow\$2\$2")
        host.avoidInlining(mapperFlow.gridMethod("invokeSuspend", Any::class.java))
        host.hook(map, before = true) { hook ->
            val input = hook.args[1] ?: return@hook
            if (hook.args[0] != landscapeAction || !landInput.isInstance(input)) return@hook
            val dimensions = destination.invoke(input)
            val columnCount = gridColumns.invoke(dimensions) as Int
            val rowCount = gridRows.invoke(dimensions) as Int
            val tiles = sourceTiles.invoke(input) as List<*>
            if (columnCount <= 0 || rowCount <= 0 || tiles.any { tile ->
                    val spanSize = size.invoke(tile)
                    (columns.invoke(spanSize) as Int) !in 1..columnCount ||
                        (rows.invoke(spanSize) as Int) !in 1..rowCount
                }) return@hook
            // The stock dispatcher halves all column counts before invoking the mapper. Use whole cells
            // so that odd-column positions and one-column tiles can survive the projection.
            val savedGrid = source.invoke(input) ?: return@hook
            val projected = project.invoke(mapper,
                newLandInput.newInstance(tiles, currentGrid(savedGrid), dimensions)) as List<*>
            hook.result = place(projected, columnCount, rowCount)
        }
    }

    private fun installGeometry(host: FlexibleGrid.Host, int: Class<*>, flag: Class<*>, syncGrid: () -> Unit) {
        val calculator = host.qs("CellCalculatorManager")
        val personalRows = calculator.getDeclaredField("personalRowCount").apply { isAccessible = true }
        val dp = calculator.gridMethod("dpToPxWithInitialDensity", Float::class.javaPrimitiveType!!)
        val update = calculator.gridMethod("updateGridInfo", flag, flag, flag)
        val allocation = calculator.gridMethod("allocateCellSpace", int, flag)
        val landscape = WeakHashMap<Any, Boolean>()
        val changed = ThreadLocal<Boolean>()
        host.hook(allocation, before = true) { hook ->
            val land = hook.args[1] as Boolean
            landscape[hook.thisObject] = land
            val cellHeight = dp.invoke(hook.thisObject, 76f) as Int
            if (cellHeight <= 0 || (hook.args[0] as Int) < cellHeight * 2) return@hook
            val availableRows = ((hook.args[0] as Int) / cellHeight).coerceIn(2, 8)
            if (!land) logicalRows = availableRows
            val visibleRows = if (land) minOf(4, availableRows) else logicalRows
            changed.set(personalRows.getInt(hook.thisObject) != visibleRows)
            personalRows.setInt(hook.thisObject, visibleRows)
        }
        host.cleanup(allocation) { hook ->
            try {
                if (!hook.hasThrowable() && changed.get() == true) update.invoke(hook.thisObject, hook.args[1], true, false)
                if (!hook.hasThrowable()) syncGrid()
            } finally {
                changed.remove()
            }
        }
        host.hook(calculator.gridMethod("updatePersonalAreaRow", int), before = true) { hook ->
            hook.args[0] = if (landscape[hook.thisObject] == true) personalRows.getInt(hook.thisObject) else logicalRows
        }
    }

    /** Calls the OEM suspend API, keeping grid metadata and its serial action/persistence flow together. */
    private class GridSync(
        private val host: FlexibleGrid.Host,
        repository: Class<*>,
        grid: Class<*>,
        continuation: Class<*>,
    ) {
        private val main = Handler(Looper.getMainLooper())
        private val source = AtomicReference(WeakReference<Any>(null))
        private val running = AtomicBoolean()
        private val gridFlow = repository.getDeclaredField("_gridInfo").apply { isAccessible = true }
        private val value = host.type("kotlinx.coroutines.flow.StateFlow").getMethod("getValue")
        private val columns = grid.gridMethod("getGridCol")
        private val rows = grid.gridMethod("getGridRow")
        private val change = repository.gridMethod("changeGridInfo", Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!, continuation)
        private val suspended = host.type("kotlin.coroutines.intrinsics.CoroutineSingletons")
            .getField("COROUTINE_SUSPENDED").get(null)
        private val emptyContext = host.type("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null)
        private val throwOnFailure = host.type("kotlin.ResultKt").getMethod("throwOnFailure", Any::class.java)
        private val completion = Proxy.newProxyInstance(continuation.classLoader, arrayOf(continuation)) { proxy, method, args ->
            when (method.name) {
                "getContext" -> emptyContext
                "resumeWith" -> {
                    val success = runCatching { throwOnFailure.invoke(null, args!![0]) }
                    success.onFailure { GlassLogger.e(FlexibleGrid.TAG, "Grid metadata update failed", it) }
                    finish(success.isSuccess)
                    null
                }
                "toString" -> "CPI grid metadata continuation"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                else -> null
            }
        }

        fun attach(repository: Any) {
            source.set(WeakReference(repository))
            request()
        }

        fun request() {
            main.post {
                if (!host.active || !running.compareAndSet(false, true)) return@post
                runCatching {
                    val repository = source.get().get()
                    val flow = repository?.let(gridFlow::get)
                    val dimensions = flow?.let { value.invoke(it) }
                    if (repository == null || dimensions == null ||
                        columns.invoke(dimensions) == 4 && rows.invoke(dimensions) == logicalRows) {
                        finish(false)
                        return@runCatching
                    }
                    if (change.invoke(repository, 4, logicalRows, completion) !== suspended) finish(true)
                }.onFailure {
                    GlassLogger.e(FlexibleGrid.TAG, "Grid metadata update failed", it)
                    finish(false)
                }
            }
        }

        private fun finish(success: Boolean) {
            running.set(false)
            // A later allocation may have changed the target while the suspend call was in flight.
            if (success) request()
        }
    }

    private fun preserveSavedCells(host: FlexibleGrid.Host, continuation: Class<*>, display: FlexibleGridDisplay?) {
        val personal = host.edit("component.OplusQSPersonalComponent")
        val manager = personal.gridMethod("getCustomLayoutManager")
        val adapter = personal.gridMethod("getTileAdapter")
        val recycler = manager.returnType.gridMethod("getRecyclerView")
        val normal = host.edit("viewmodel.TileEditState\$Normal")
        val locations = normal.gridMethod("getAllPersonalTilesLoc")
        val collector = host.edit("component.OplusQSPersonalComponent\$collectFlow\$1\$1\$1\$2")
        val owner = collector.getDeclaredField("this\$0").apply { isAccessible = true }
        val branch = collector.getDeclaredField("\$r8\$classId").apply { isAccessible = true }
        val emitting = collector.gridMethod("emit", Any::class.java, continuation)
        host.avoidInlining(emitting)
        val layoutState = manager.returnType.getDeclaredField("layoutState").apply { isAccessible = true }
        val itemRects = layoutState.type.gridMethod("getItemLayoutRects")
        val getLayout = manager.returnType.gridMethod("getLayoutConfig")
        val getColumns = getLayout.returnType.gridMethod("getColCount")
        val getRows = getLayout.returnType.gridMethod("getRowCount")
        val setLoc = manager.returnType.gridMethod("setLoc", List::class.java)
        val refreshCells = manager.returnType.gridMethod("refreshEmptyCell", Int::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!)
        val getTiles = normal.gridMethod("getAllPersonalTiles")
        val isEditing = normal.getDeclaredField("isEditMode").apply { isAccessible = true }
        val gridData = host.type("com.oplusos.systemui.common.viewholder.GridData")
        val tileId = gridData.gridMethod("getUniqueId")
        val tileSize = gridData.gridMethod("getSize")
        val columns = tileSize.returnType.gridMethod("getColSpan")
        val rows = tileSize.returnType.gridMethod("getRowSpan")
        val loc = host.type("com.oplusos.systemui.common.model.Loc")
        val page = loc.gridMethod("getPageIndex")
        val row = loc.gridMethod("getStartRow")
        val column = loc.gridMethod("getStartCol")
        val locCache = host.type("com.oplusos.systemui.common.model.LocCache")
        val cache = locCache.getField("INSTANCE").get(null)
        val int = Int::class.javaPrimitiveType!!
        val newLoc = locCache.gridMethod("loc", int, int, int)
        val previousData = adapter.returnType.getMethod("getDataList")

        fun reflow(tiles: List<*>, saved: List<*>, layout: Any): List<*> {
            val width = getColumns.invoke(layout) as Int
            val height = getRows.invoke(layout) as Int
            if (width <= 0 || height <= 0 || tiles.size != saved.size) return saved
            val spans = tiles.zip(saved) { tile, cell ->
                val size = tileSize.invoke(tile)
                FlexibleGridPlacement.Tile(columns.invoke(size) as Int, rows.invoke(size) as Int,
                    FlexibleGridPlacement.Cell(page.invoke(cell) as Int, column.invoke(cell) as Int, row.invoke(cell) as Int))
            }
            if (spans.any { it.columns !in 1..width || it.rows !in 1..height }) return saved
            return FlexibleGridPlacement.placeByPage(spans, width, height).map { cell ->
                newLoc.invoke(cache, cell.page, cell.column, cell.row)
            }
        }

        // Landscape can use a four-column viewport without activating the OEM landscape mapper.
        // Reflow the saved pages against the actual geometry and prevent the adjacent page drawing outside it.
        class LandscapeViewport(val pager: Any, val view: View) : View.OnLayoutChangeListener {
            lateinit var tiles: List<*>
            lateinit var saved: List<*>
            var editing = false
            var pages = -1
            private var clipped = false
            private var previousClip: Rect? = null
            private var pending = false
            private val refresh = Runnable {
                pending = false
                runCatching { sync() }.onFailure { error ->
                    GlassLogger.limited(FlexibleGrid.TAG, "landscape_viewport") { "Landscape viewport: $error" }
                }
            }

            private fun landscape() = view.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

            fun locations(): List<*> {
                if (!landscape()) return saved
                val layout = getLayout.invoke(pager) ?: return saved
                return reflow(tiles, saved, layout)
            }

            fun schedule() {
                if (!pending) pending = view.post(refresh)
            }

            private fun sync() {
                if (!host.active || !view.isAttachedToWindow || !::saved.isInitialized) return
                if (landscape()) {
                    if (!clipped) previousClip = view.clipBounds
                    if (view.width > 0 && view.height > 0) {
                        val bounds = Rect(0, 0, view.width, view.height)
                        previousClip?.let { if (!bounds.intersect(it)) bounds.setEmpty() }
                        if (view.clipBounds != bounds) view.clipBounds = bounds
                        clipped = true
                    }
                } else if (clipped) {
                    view.clipBounds = previousClip
                    previousClip = null
                    clipped = false
                }
                if (editing) return
                if (setLoc.invoke(pager, locations()) == true) refreshCells.invoke(pager, pages, false)
            }

            override fun onLayoutChange(v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) = schedule()
        }

        val viewports = WeakHashMap<Any, WeakReference<LandscapeViewport>>()
        host.hook(getLayout.returnType.gridMethod("setGridNum", int, int)) { hook ->
            viewports[hook.thisObject]?.get()?.schedule()
        }
        val refreshPageCount = manager.returnType.gridMethod("refreshPageCount", int, Boolean::class.javaPrimitiveType!!)
        host.hook(refreshPageCount, before = true) { hook ->
            val viewport = viewports[getLayout.invoke(hook.thisObject)]?.get() ?: return@hook
            if (!viewport.editing && viewport.pages > 0) hook.args[0] = viewport.pages
        }
        data class Emission(val manager: Any, val adapter: Any, val locations: List<*>, val editing: Boolean, val pages: Int)
        val current = ThreadLocal<Emission>()
        val scopeKey = "cpi.unified.previousEmission"
        host.hook(emitting, before = true) { hook ->
            hook.setObjectExtra(scopeKey, current.get())
            current.remove()
            display?.let { hook.args[0] = it.personalState(hook.thisObject, hook.args[0]) }
            if (branch.getInt(hook.thisObject) != 0 || !normal.isInstance(hook.args[0])) return@hook
            val component = owner.get(hook.thisObject)
            val pager = manager.invoke(component) ?: return@hook
            val tileAdapter = adapter.invoke(component) ?: return@hook
            val view = recycler.invoke(pager) as View
            val layout = getLayout.invoke(pager)
            val viewport = viewports[layout]?.get() ?: LandscapeViewport(pager, view).also {
                view.addOnLayoutChangeListener(it)
                viewports[layout] = WeakReference(it)
            }
            viewport.tiles = getTiles.invoke(hook.args[0]) as List<*>
            viewport.saved = locations.invoke(hook.args[0]) as List<*>
            viewport.editing = isEditing.getBoolean(hook.args[0])
            viewport.pages = display?.personalPageCount ?: -1
            viewport.schedule()
            current.set(Emission(pager, tileAdapter, if (viewport.editing) viewport.saved else viewport.locations(),
                viewport.editing, viewport.pages))
        }
        host.cleanup(emitting) { hook ->
            val previous = hook.getObjectExtra(scopeKey) as? Emission
            if (previous == null) current.remove() else current.set(previous)
        }
        host.hook(personal.gridMethod("saveLatestNoEditModeLocList", List::class.java), before = true) { hook ->
            current.get()?.let { hook.args[0] = it.locations }
        }
        host.hook(setLoc, before = true) { hook ->
            current.get()?.takeIf { hook.thisObject == it.manager }?.let { hook.args[0] = it.locations }
        }
        val submit = adapter.returnType.gridMethod("submitList", List::class.java, List::class.java, List::class.java)
        host.hook(submit, before = true) { hook ->
            val emission = current.get()?.takeIf { hook.thisObject == it.adapter } ?: return@hook
            hook.args[2] = emission.locations
            val old = previousData.invoke(hook.thisObject) as List<*>
            val next = hook.args[0] as List<*>
            if (old.size != next.size || next.indices.any { i ->
                    tileId.invoke(old[i]) != tileId.invoke(next[i]) || tileSize.invoke(old[i]) != tileSize.invoke(next[i])
                }) {
                // ColorOS caches bounds by adapter position, even when the location list stays equal.
                (itemRects.invoke(layoutState.get(emission.manager)) as SparseArray<*>).clear()
                (recycler.invoke(emission.manager) as View).requestLayout()
            }
        }
        val refresh = personal.gridMethod("access\$refreshEmptyCell", personal, List::class.java, List::class.java,
            List::class.java, List::class.java)
        host.avoidInlining(refresh)
        val refreshing = ThreadLocal<Any>()
        val refreshScopeKey = "cpi.unified.previousRefresh"
        host.hook(refresh, before = true) { hook ->
            hook.setObjectExtra(refreshScopeKey, refreshing.get())
            refreshing.remove()
            manager.invoke(hook.args[0])?.let(refreshing::set)
            current.get()?.let { hook.args[2] = it.locations }
        }
        host.cleanup(refresh) { hook ->
            val previous = hook.getObjectExtra(refreshScopeKey)
            if (previous == null) refreshing.remove() else refreshing.set(previous)
        }
        host.hook(refreshCells, before = true) { hook ->
            // The personal component hard-codes one page. Let the pager count the actual locations.
            if (hook.thisObject !== refreshing.get()) return@hook
            val emission = current.get()
            hook.args[0] = if (emission?.editing == true && emission.locations.isEmpty()) 1 else emission?.pages ?: -1
            // The incremental native refresh retains the old occupancy when the location list is equal,
            // even after growing the editor or creating a page with tiles already on it.
            if (emission?.editing == true) hook.args[1] = true
        }

        runCatching {
            val hitTest = manager.returnType.gridMethod("findUnderCapsule", int, int)
            val currentPage = manager.returnType.gridMethod("getCurrentPageIndex")
            val isEmpty = manager.returnType.gridMethod("isEmptyCell", loc)
            // The OEM tap listener may have inlined the hit test into its synthetic callback.
            personal.declaredMethods.filter { method ->
                method.parameterTypes.lastOrNull() == android.view.MotionEvent::class.java
            }.forEach(host::avoidInlining)
            host.hook(hitTest) { hook ->
                val cell = hook.result ?: return@hook
                if (viewports[getLayout.invoke(hook.thisObject)]?.get()?.editing != true) return@hook
                // Hit testing uses page-local coordinates and its native Loc always has page zero.
                val target = newLoc.invoke(cache, currentPage.invoke(hook.thisObject), column.invoke(cell), row.invoke(cell))
                hook.result = target.takeIf { isEmpty.invoke(hook.thisObject, it) == true }
            }
        }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "tile_cell_hit") { "Native tile cell hit test: $error" }
        }
    }
}
