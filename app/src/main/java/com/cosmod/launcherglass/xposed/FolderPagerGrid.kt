package com.cosmod.launcherglass.xposed

import android.view.ViewGroup
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.util.WeakHashMap

/** Sets the page capacity on the pager's own organizer, which is recreated for new pages. */
internal object FolderPagerGrid {
    internal const val SIDE = 3
    internal const val CAPACITY = SIDE * SIDE
    private data class Grid(val columns: Int, val rows: Int, val capacity: Int)

    // ColorOS 17.5.5 binds an ArrayList, while earlier launchers declare List.
    internal fun bindMethod(pager: Class<*>) = pager.declaredMethods.singleOrNull { method ->
        method.name == "bindItems" && method.returnType == Void.TYPE &&
            method.parameterCount == 1 && method.parameterTypes[0].let {
                it == List::class.java || it == ArrayList::class.java
            }
    }

    fun install(loader: ClassLoader, folderType: Class<*>, enabled: () -> Boolean) {
        val pagerType = XposedHelpers.findClassIfExists("com.android.launcher3.folder.OplusFolderPagedView", loader)
            ?: return
        val basePager = pagerType.superclass ?: return
        val arrangeType = XposedHelpers.findClassIfExists("com.android.launcher3.folder.FolderPagedViewExtImpV2", loader)
            ?: return
        val int = Int::class.javaPrimitiveType
        val bool = Boolean::class.javaPrimitiveType
        val handled = runCatching {
            val organizerField = basePager.getDeclaredField("mOrganizer").apply { isAccessible = true }
            val folderField = basePager.getDeclaredField("mFolder").apply { isAccessible = true }
            val pagerField = arrangeType.getDeclaredField("mHostView").apply { isAccessible = true }
            val organizerType = organizerField.type
            val columns = organizerType.getDeclaredField("mMaxCountX").apply { isAccessible = true }
            val rows = organizerType.getDeclaredField("mMaxCountY").apply { isAccessible = true }
            val capacity = organizerType.getDeclaredField("mMaxItemsPerPage").apply { isAccessible = true }
            check(listOf(columns, rows, capacity).all { it.type == int })
            val folderInfoType = loader.loadClass("com.android.launcher3.model.data.FolderInfo")
            val setInfo = organizerType.getDeclaredMethod("setFolderInfo", folderInfoType)
            val arrange = arrangeType.getDeclaredMethod("arrangeChildren", List::class.java, bool)
            val bind = checkNotNull(bindMethod(basePager)) { "Unknown folder binding method" }
            val gridRows = basePager.getDeclaredField("mGridCountY").apply { isAccessible = true }
            check(gridRows.type == int)
            val setup = pagerType.getDeclaredMethod("setupContentDimensions", int)
            val newPage = pagerType.getDeclaredMethod("createAndAddNewPage")
            val maxItems = pagerType.getDeclaredMethod("getMaxItemsInFolder")
            val cell = newPage.returnType
            val setGrid = cell.getMethod("setGridSize", int, int)
            val getCountX = cell.getMethod("getCountX")
            val getCountY = cell.getMethod("getCountY")
            val originals = WeakHashMap<Any, Grid>()
            val resizedPages = WeakHashMap<Any, Pair<Int, Int>>()
            val binding = ThreadLocal<Any>()

            fun resizePage(page: Any?) {
                if (page == null || !cell.isInstance(page)) return
                val x = getCountX.invoke(page) as Int
                val y = getCountY.invoke(page) as Int
                if (x == SIDE && y == SIDE) return
                if (x <= 0 || y <= 0) return
                resizedPages[page] = x to y
                setGrid.invoke(page, SIDE, SIDE)
            }

            fun applyGrid(pager: Any): Any? {
                val organizer = organizerField.get(pager) ?: return null
                if (organizer.javaClass != organizerType) return null
                val folder = folderField.get(pager)?.takeIf(folderType::isInstance)
                val active = enabled() && folder != null && NativeIconAccess.call(folder, "isWorkFolder") == false
                if (active) {
                    val stock = originals.getOrPut(organizer) {
                        Grid(columns.getInt(organizer), rows.getInt(organizer), capacity.getInt(organizer))
                    }
                    if (stock.columns <= 0 || stock.rows <= 0 || stock.capacity <= 0) return null
                    columns.setInt(organizer, SIDE)
                    rows.setInt(organizer, SIDE)
                    capacity.setInt(organizer, CAPACITY)
                    return folder
                }
                originals.remove(organizer)?.let { stock ->
                    columns.setInt(organizer, stock.columns)
                    rows.setInt(organizer, stock.rows)
                    capacity.setInt(organizer, stock.capacity)
                }
                return null
            }

            ModuleHooks.hookMethod(bind, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!pagerType.isInstance(param.thisObject)) return
                    param.setObjectExtra("cpiFolderBind", binding.get())
                    binding.set(param.thisObject)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!pagerType.isInstance(param.thisObject)) return
                    val previous = param.getObjectExtra("cpiFolderBind")
                    if (previous == null) binding.remove() else binding.set(previous)
                }
            })
            ModuleHooks.hookMethod(arrange, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pager = pagerField.get(param.thisObject) ?: return
                    if (!pagerType.isInstance(pager) || pager !is ViewGroup) return
                    // ColorOS compares pages against the device profile before
                    // clearing them. Restore the device grid for that check.
                    if (resizedPages.isNotEmpty()) for (index in 0 until pager.childCount) {
                        val page = pager.getChildAt(index)
                        val (x, y) = resizedPages.remove(page) ?: continue
                        setGrid.invoke(page, x, y)
                    }
                    if (applyGrid(pager) == null) return
                    // Opening with a different grid does not rewrite the stock database coordinates.
                    if (binding.get() === pager) param.args[1] = false
                }
            })
            ModuleHooks.hookMethod(setup, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.setObjectExtra("cpiGridActive", applyGrid(param.thisObject) != null)
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || param.getObjectExtra("cpiGridActive") != true) return
                    val pager = param.thisObject as ViewGroup
                    // Keep the panel height stable for the last, partially filled page.
                    if (gridRows.getInt(pager) in 1 until SIDE) gridRows.setInt(pager, SIDE)
                    for (index in 0 until pager.childCount) resizePage(pager.getChildAt(index))
                }
            })
            ModuleHooks.hookMethod(newPage, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || param.result !is ViewGroup) return
                    val folder = applyGrid(param.thisObject) ?: return
                    resizePage(param.result)
                    val info = NativeIconAccess.call(folder, "getInfo") ?: return
                    setInfo.invoke(organizerField.get(param.thisObject), info)
                }
            })
            ModuleHooks.hookMethod(maxItems, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val organizer = organizerField.get(param.thisObject) ?: return
                    val stock = originals[organizer] ?: return
                    val itemsPerPage = capacity.getInt(organizer)
                    if (itemsPerPage in 1..CAPACITY) {
                        param.result = (param.result as Int) / itemsPerPage * stock.capacity
                    }
                }
            })
        }
        handled.onFailure { error ->
            GlassLogger.limited("FolderMaterial", "pager-grid") { "Using native folder page capacity: ${error.message}" }
        }
    }
}
