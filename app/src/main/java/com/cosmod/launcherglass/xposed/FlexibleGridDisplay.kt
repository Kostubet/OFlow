package com.cosmod.launcherglass.xposed

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Projects the saved layout at the two native render collectors. The edit flow keeps its original indices. */
internal class FlexibleGridDisplay(
    private val host: FlexibleGrid.Host,
    private val context: Context,
    continuation: Class<*>,
) {
    private val int = Int::class.javaPrimitiveType!!
    private val flag = Boolean::class.javaPrimitiveType!!
    private val tileEditState = host.edit("viewmodel.TileEditState")
    private val normal = host.edit("viewmodel.TileEditState\$Normal")
    private val copy = normal.gridMethod("copy", List::class.java, List::class.java, List::class.java, flag, flag)
    private val personal = normal.gridMethod("getAllPersonalTiles")
    private val locations = normal.gridMethod("getAllPersonalTilesLoc")
    private val other = normal.gridMethod("getOtherAddedTiles")
    private val names = normal.gridMethod("getTileNameEnabled")
    private val editing = normal.getDeclaredField("isEditMode").apply { isAccessible = true }
    private val grid = host.type("com.oplusos.systemui.common.viewholder.GridData")
    private val size = grid.gridMethod("getSize")
    private val span = size.returnType
    private val copyGrid = grid.gridMethod("copy\$default", grid, span, Any::class.java, int)
    private val columns = span.gridMethod("getColSpan")
    private val rows = span.gridMethod("getRowSpan")
    private val loc = host.type("com.oplusos.systemui.common.model.Loc")
    private val page = loc.gridMethod("getPageIndex")
    private val startColumn = loc.gridMethod("getStartCol")
    private val startRow = loc.gridMethod("getStartRow")
    private val data = grid.gridMethod("getData")
    private val model = host.edit("view.viewholder.TileViewModel")
    private val spec = model.gridMethod("getSpec")
    private val locate = host.type("com.oplusos.systemui.common.model.LocCache").let {
        it.gridMethod("loc", int, int, int) to it.getField("INSTANCE").get(null)
    }
    private val spanCache = host.type("com.oplusos.systemui.common.model.SpanCache").let {
        it.gridMethod("spanSize", int, int) to it.getField("INSTANCE").get(null)
    }
    private val folderSpan by lazy { spanCache.first.invoke(spanCache.second, 2, 2) }
    private val calculatorType = host.qs("CellCalculatorManager")
    private var calculator = WeakReference<Any>(null)
    @Volatile private var calculatorLandscape = false
    private val dimensions = calculatorType.gridMethod("getGridInfo", flag, flag)
    private val leftRows = calculatorType.gridMethod("getPersonalRowCount")
    private val provider = host.qs("OplusQSSpecialModeProvider")
    private val mode by lazy {
        val instance = provider.gridMethod("getInstance").invoke(null)
        provider.gridMethod("isLandSplitMode").invoke(instance)
    }
    private val user by lazy {
        val instance = provider.gridMethod("getInstance").invoke(null)
        provider.gridMethod("getUserId").invoke(instance)
    }
    private val flowValue = host.type("kotlinx.coroutines.flow.StateFlow").getMethod("getValue")
    private val right = host.edit("component.OplusQSTilesComponent")
    private val rightCollector = collector("OplusQSTilesComponent", continuation)
    private val leftCollector = collector("OplusQSPersonalComponent", continuation)
    private val rightAdapter = right.gridMethod("getTileAdapter")
    private val adapterEditing = rightAdapter.returnType.getDeclaredField("isEditMode").apply { isAccessible = true }
    private val rightAdapters = WeakHashMap<Any, FlexibleGrid.RightProjection>()
    private val rightBinding = ThreadLocal<Int>()
    private val main = Handler(Looper.getMainLooper())
    private var geometry: Pair<FlexibleGridPlacement.Pane, FlexibleGridPlacement.Pane>? = null
    var personalPageCount = -1
        private set
    private val folders = runCatching {
        FlexibleGridFolders(host, context, grid, model, ::specOf, currentUser = { flowValue.invoke(user) as Int }, ::schedule)
    }
        .onFailure { GlassLogger.e(FlexibleGrid.TAG, "Native tile folder contract unavailable", it) }.getOrNull()
    private val refresh = Runnable {
        if (host.active) {
            runCatching { leftCollector.replay() }.onFailure { report(it) }
            runCatching { rightCollector.replay() }.onFailure { report(it) }
        }
    }

    private fun report(error: Throwable) {
        GlassLogger.limited(FlexibleGrid.TAG, "tile_projection") { "Quick Settings display: $error" }
    }

    fun install() {
        val bind = right.gridMethod("bindData", List::class.java)
        val update = calculatorType.gridMethod("updateGridInfo", flag, flag, flag)
        val allocate = calculatorType.gridMethod("allocateCellSpace", int, flag)
        val allocateRight = calculatorType.gridMethod("allocateCellSpaceForLandRight", int)
        host.avoidInlining(bind)
        host.avoidInlining(rightCollector.emit)
        host.hook(rightCollector.emit, before = true) { hook ->
            if (!rightCollector.accepts(hook.thisObject, hook.args[0])) return@hook
            val adapter = rightAdapter.invoke(rightCollector.owner.get(hook.thisObject)) ?: return@hook
            rightAdapters.remove(adapter)
            val state = hook.args[0]
            hook.args[0] = project(state, adapter)
        }
        host.hook(bind, before = true) { hook ->
            if (rightProjection(rightAdapter.invoke(hook.thisObject)) != null) {
                rightBinding.set((rightBinding.get() ?: 0) + 1)
                hook.setObjectExtra("cpi.landscapeRight", true)
            }
        }
        host.cleanup(bind) { hook ->
            if (hook.getObjectExtra("cpi.landscapeRight") != true) return@cleanup
            val depth = rightBinding.get() ?: 1
            if (depth == 1) rightBinding.remove() else rightBinding.set(depth - 1)
        }
        host.hook(dimensions) { hook ->
            if (rightBinding.get() == null || hook.args[0] != true || hook.args[1] != false) return@hook
            val dims = hook.result as? List<*> ?: return@hook
            if (dims.size != 2) return@hook
            val empty = spanCache.first.invoke(spanCache.second, columns.invoke(dims[0]), 0)
            hook.result = listOf(empty, dims[1])
        }
        host.hook(update) { hook ->
            if (rightBinding.get() != null) return@hook
            calculatorLandscape = hook.args[0] == true
            observeCalculator(hook.thisObject)
        }
        host.hook(allocate) { hook ->
            if (rightBinding.get() != null) return@hook
            calculatorLandscape = hook.args[1] == true
            observeCalculator(hook.thisObject)
        }
        host.hook(allocateRight) { hook ->
            if (rightBinding.get() != null) return@hook
            observeCalculator(hook.thisObject)
        }
        host.projectedRight = ::rightProjection
    }

    private fun observeCalculator(instance: Any) {
        if (calculator.get() !== instance) calculator = WeakReference(instance)
        val next = panes()
        if (geometry != next) {
            geometry = next
            schedule()
        }
    }

    fun personalState(receiver: Any, state: Any?): Any? =
        runCatching {
            if (leftCollector.accepts(receiver, state)) project(requireNotNull(state), null) else state
        }.onFailure(::report).getOrDefault(state)

    private fun schedule() {
        main.removeCallbacks(refresh)
        main.post(refresh)
    }

    private fun rightProjection(adapter: Any?): FlexibleGrid.RightProjection? =
        rightAdapters[adapter]?.takeIf { !adapterEditing.getBoolean(adapter) && isLandscapeActive() }

    private fun landSplit() = runCatching { flowValue.invoke(mode) == true }.getOrDefault(false)

    private fun isLandscapeActive(): Boolean {
        val orientation = context.resources.configuration.orientation
        if (orientation == Configuration.ORIENTATION_PORTRAIT) return false
        return orientation == Configuration.ORIENTATION_LANDSCAPE || landSplit() || calculatorLandscape
    }

    private fun panes(): Pair<FlexibleGridPlacement.Pane, FlexibleGridPlacement.Pane>? {
        if (!isLandscapeActive()) return null
        val manager = calculator.get() ?: return null
        val bounds = (dimensions.invoke(manager, true, false) as? List<*>)?.getOrNull(1) ?: return null
        val rightRows = rows.invoke(bounds) as Int
        val rightColumns = columns.invoke(bounds) as Int
        val leftHeight = leftRows.invoke(manager) as Int
        if (leftHeight <= 0 || rightRows <= 0 || rightColumns <= 0) return null
        return FlexibleGridPlacement.Pane(4, leftHeight) to FlexibleGridPlacement.Pane(rightColumns, rightRows)
    }

    private fun specOf(item: Any?): String? {
        if (!grid.isInstance(item)) return null
        val tile = data.invoke(item)
        return if (model.isInstance(tile)) spec.invoke(tile) as? String else null
    }

    private fun project(state: Any, adapter: Any?): Any {
        if (adapter == null) personalPageCount = -1
        if (editing.getBoolean(state)) return state
        val original = personal.invoke(state) as List<*>
        val cells = locations.invoke(state) as List<*>
        val otherTiles = other.invoke(state) as List<*>
        if (original.size != cells.size) return state
        val hidden = folders?.hiddenMembers(original).orEmpty()
        val folderAnchors = folders?.folderAnchors(original).orEmpty()
        val shown = original.indices.filter { specOf(original[it]) !in hidden }
        val ordered = shown.map { index ->
            val item = original[index]
            if (specOf(item) in folderAnchors && size.invoke(item) != folderSpan) {
                copyGrid.invoke(null, item, folderSpan, null, 29)
            } else {
                item
            }
        }
        val panes = panes()
        if (panes == null || otherTiles.isNotEmpty()) {
            if (adapter != null || (hidden.isEmpty() && folderAnchors.isEmpty())) return state
            val portraitCells = if (folderAnchors.isEmpty()) {
                shown.map(cells::get)
            } else {
                val portraitRows = calculator.get()?.let { (leftRows.invoke(it) as Int).takeIf { rows -> rows >= 2 } } ?: 8
                val footprints = shown.indices.map { i ->
                    val bounds = size.invoke(ordered[i])
                    val saved = cells[shown[i]]
                    FlexibleGridPlacement.Tile(
                        (columns.invoke(bounds) as Int).coerceIn(1, 4),
                        (rows.invoke(bounds) as Int).coerceIn(1, portraitRows),
                        FlexibleGridPlacement.Cell(
                            page.invoke(saved) as Int,
                            startColumn.invoke(saved) as Int,
                            startRow.invoke(saved) as Int,
                        ),
                    )
                }
                FlexibleGridPlacement.place(footprints, 4, portraitRows).map { cell ->
                    locate.first.invoke(locate.second, cell.page, cell.column, cell.row)
                }
            }
            return checkNotNull(copy.invoke(state, ordered, portraitCells, otherTiles, names.invoke(state), false))
        }
        val (left, right) = panes
        val footprints = shown.indices.map { i ->
            val bounds = size.invoke(ordered[i])
            FlexibleGridPlacement.Tile(
                columns.invoke(bounds) as Int,
                rows.invoke(bounds) as Int,
                FlexibleGridPlacement.Cell(page.invoke(cells[shown[i]]) as Int, 0, 0),
            )
        }
        val fixedLeft = ordered.indices.filterTo(HashSet()) { specOf(ordered[it])?.startsWith("innerFake_") != false }
        if (footprints.indices.any { i ->
                val tile = footprints[i]
                val fitsLeft = tile.columns in 1..left.columns && tile.rows in 1..left.rows
                val fitsRight = tile.columns in 1..right.columns && tile.rows in 1..right.rows
                !fitsLeft && (i in fixedLeft || !fitsRight)
            }) return state
        val placements = FlexibleGridPlacement.landscape(footprints, left, right, fixedLeft)
        val selected = placements.indices.filter { placements[it].right == (adapter != null) }
        val pageCount = (placements.maxOfOrNull { it.cell.page } ?: -1) + 1
        val placed = selected.map { placements[it].cell }.map { locate.first.invoke(locate.second, it.page, it.column, it.row) }
        if (adapter != null) {
            if (selected.isEmpty()) return state
            GlassLogger.limited(FlexibleGrid.TAG, "landscape_right_pane") {
                "Landscape projection: left=${left.columns}x${left.rows}, right=${right.columns}x${right.rows}, rightTiles=${selected.size}, pages=$pageCount"
            }
            val projected = checkNotNull(copy.invoke(state, original, cells, selected.map(ordered::get), names.invoke(state), false))
            rightAdapters[adapter] = FlexibleGrid.RightProjection(placed, pageCount)
            return projected
        }
        personalPageCount = pageCount
        return checkNotNull(copy.invoke(state, selected.map(ordered::get), placed, otherTiles, names.invoke(state), false))
    }

    private fun collector(name: String, continuation: Class<*>): Collector {
        val type = host.edit("component.${name}\$collectFlow\$1\$1\$1\$2")
        val owner = type.getDeclaredField("this\$0").apply { isAccessible = true }
        val emit = type.gridMethod("emit", Any::class.java, continuation)
        return Collector(owner, emit)
    }

    private inner class Collector(val owner: java.lang.reflect.Field, val emit: Method) {
        private var target = WeakReference<Any>(null)
        private var latest = WeakReference<Any>(null)

        fun accepts(receiver: Any, state: Any?): Boolean {
            if (!tileEditState.isInstance(state)) return false
            if (!normal.isInstance(state)) {
                target.clear()
                latest.clear()
                return false
            }
            target = WeakReference(receiver)
            latest = WeakReference(state)
            return true
        }

        fun replay() {
            val receiver = target.get() ?: return
            val state = latest.get() ?: return
            if (!editing.getBoolean(state)) emit.invoke(receiver, state, null)
        }
    }
}
