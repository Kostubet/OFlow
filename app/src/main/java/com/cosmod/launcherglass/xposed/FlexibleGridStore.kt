package com.cosmod.launcherglass.xposed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.cosmod.launcherglass.util.GlassLogger
import java.io.File

internal object FlexibleGridStore {
    private const val STOCK_DATABASE = "SepEditTileRoomDatabase.db"
    private const val MAX_SEED_BYTES = 2L * 1024 * 1024

    fun install(host: FlexibleGrid.Host) {
        val databaseType = host.edit("data.roomdatabase.SepTileRoomDatabase")
        val instance = databaseType.getDeclaredField("INSTANCE").apply { isAccessible = true }
        check(instance.get(null) == null) { "Quick Settings database is already open" }
        val databaseName = databaseType.getDeclaredField("DB_NAME").apply { isAccessible = true }.get(null)
        check(databaseName == STOCK_DATABASE)
        val configuration = host.type("androidx.room.DatabaseConfiguration")
        val context = configuration.getDeclaredField("context").apply { isAccessible = true }
        val fileName = configuration.getDeclaredField("name").apply { isAccessible = true }
        val initialize = databaseType.superclass!!.gridMethod("init", configuration)
        host.avoidInlining(host.type("androidx.room.RoomDatabase\$Builder").gridMethod("build"))

        val mode = host.mode
        val name = "cpi-flexible-qs-v1-${mode.variant}-${mode.reset.toUInt()}.db"
        val prepared = HashSet<File>()
        host.hook(initialize, before = true) { hook ->
            if (!databaseType.isInstance(hook.thisObject)) return@hook
            val config = hook.args[0]
            if (fileName.get(config) != STOCK_DATABASE) return@hook
            val databaseContext = context.get(config) as Context
            val target = databaseContext.getDatabasePath(name)
            runCatching {
                synchronized(prepared) {
                    if (target !in prepared) {
                        val source = databaseContext.getDatabasePath(STOCK_DATABASE)
                        if (target.isFile && (mode.split || mode.resize)) {
                            SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE)
                                .use {
                                    if (mode.split) FlexibleGridSliders.seedCopy(it)
                                    if (mode.resize) FlexibleGridUnified.prepare(it)
                                }
                        } else if (!target.exists() && source.isFile) {
                            seed(source, target) {
                                if (mode.split) FlexibleGridSliders.seedCopy(it)
                                if (mode.resize) FlexibleGridUnified.prepare(it)
                            }
                        }
                        prepared.add(target)
                    }
                }
                fileName.set(config, name)
                GlassLogger.i(FlexibleGrid.TAG, "Using isolated Quick Settings database for mode ${mode.variant}")
            }.onFailure { error ->
                host.active = false
                GlassLogger.e(FlexibleGrid.TAG, "Stock control center: layout storage could not be opened", error)
            }
        }
        keepCompactTiles(host)
    }

    private fun keepCompactTiles(host: FlexibleGrid.Host) {
        val pair = host.type("kotlin.Pair")
        val first = pair.gridMethod("getFirst")
        val second = pair.gridMethod("getSecond")
        val newPair = pair.getConstructor(Any::class.java, Any::class.java)
        val copy = pair.gridMethod("copy\$default", pair, Any::class.java,
            host.type("androidx.compose.ui.text.TextRange"), Int::class.javaPrimitiveType!!)
        val config = host.edit("data.model.TileConfig")
        val size = config.gridMethod("getSize")
        val columns = size.returnType.gridMethod("getColSpan")
        val getSpec = config.gridMethod("getTileSpec")
        val getLoc = config.gridMethod("getLocation")
        val locCache = host.type("com.oplusos.systemui.common.model.LocCache")
        val unplaced = locCache.gridMethod("getINVALID_LOC").invoke(locCache.getField("INSTANCE").get(null))
        val repository = host.edit("data.repo.SepUserTileConfigRepository")
        val loading = ThreadLocal<Int>()
        val load = repository.gridMethod("loadTileUiConfigIfNeeded", host.type("kotlin.coroutines.jvm.internal.ContinuationImpl"))
        host.avoidInlining(load)
        host.scope(load, loading)
        host.hook(copy, before = true) { hook ->
            if (loading.get() == null || hook.args[2] != null || hook.args[3] != 2) return@hook
            val filtered = hook.args[1] as? List<*> ?: return@hook
            val original = first.invoke(hook.args[0]) as? List<*> ?: return@hook
            if (original.size <= filtered.size) return@hook
            val removed = original.filterNot(filtered::contains)
            if (removed.size == original.size - filtered.size &&
                removed.all { config.isInstance(it) && columns.invoke(size.invoke(it)) == 1 }) {
                hook.result = hook.args[0]
            }
        }

        val replace = host.edit("data.repo.changeaction.ReplaceTiles")
        val newTiles = replace.gridMethod("getNewTilesWithLoc")
        val apply = replace.gridMethod("applyAB", List::class.java, host.edit("data.model.GridInfoEntity"),
            List::class.java, host.type("kotlin.coroutines.Continuation"))
        // ColorOS discards placed tiles one column wide when applying the editor's saved layout.
        host.hook(apply) { hook ->
            val result = hook.result ?: return@hook
            val upper = first.invoke(result) as List<*>
            val lower = second.invoke(result) as List<*>
            val input = (newTiles.invoke(hook.thisObject) ?: hook.args[0]) as List<*>
            val upperBySpec = upper.associateBy { getSpec.invoke(it) }
            val seen = lower.mapTo(HashSet()) { getSpec.invoke(it) }
            val restored = buildList {
                for (tile in input) {
                    val spec = getSpec.invoke(tile)
                    if (spec !is String || spec.isEmpty() || !seen.add(spec)) continue
                    val retained = upperBySpec[spec]
                    if (retained != null) {
                        add(retained)
                    } else if (getLoc.invoke(tile) != unplaced && columns.invoke(size.invoke(tile)) == 1) {
                        add(tile)
                    }
                }
                for ((spec, tile) in upperBySpec) if (seen.add(spec)) add(tile)
            }
            if (restored.size > upper.size) hook.result = newPair.newInstance(restored, lower)
        }
    }

    private fun seed(source: File, target: File, transform: (SQLiteDatabase) -> Unit) {
        check(source.length() + File(source.path + "-wal").length() <= MAX_SEED_BYTES) {
            "Quick Settings database is too large for startup migration"
        }
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val pending = File.createTempFile("cpi-flexible-qs-", ".tmp", directory)
        try {
            // SQLite includes committed WAL data in the snapshot and leaves the source untouched.
            SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { stock ->
                stock.execSQL("VACUUM INTO ?", arrayOf(pending.path))
            }
            SQLiteDatabase.openDatabase(pending.path, null, SQLiteDatabase.OPEN_READWRITE).use(transform)
            check(pending.renameTo(target)) { "Could not save the separate Quick Settings layout" }
        } finally {
            pending.delete()
        }
    }
}
