package com.cosmod.launcherglass.xposed

import android.view.ViewGroup
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import java.util.WeakHashMap

/** Sets the page capacity on the pager's own organizer, which is recreated for new pages. */
internal object FolderPagerGrid {
    private const val SIDE = 3
    private const val CAPACITY = SIDE * SIDE
    private data class Grid(val columns: Int, val rows: Int, val capacity: Int)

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
            val bind = basePager.getDeclaredMethod("bindItems", List::class.java)
            val setup = pagerType.getDeclaredMethod("setupContentDimensions", int)
            val newPage = pagerType.getDeclaredMethod("createAndAddNewPage")
            val maxItems = pagerType.getDeclaredMethod("getMaxItemsInFolder")
            val originals = WeakHashMap<Any, Grid>()
            val binding = ThreadLocal<Any>()

            fun folderFor(pager: Any): Any? = folderField.get(pager)?.takeIf { it.javaClass == folderType }

            fun applyGrid(pager: Any): Any? {
                val organizer = organizerField.get(pager) ?: return null
                if (organizer.javaClass != organizerType) return null
                val folder = folderFor(pager)
                val active = enabled() && folder != null && NativeIconAccess.call(folder, "isWorkFolder") == false
                if (active) {
                    val stock = originals.getOrPut(organizer) {
                        Grid(columns.getInt(organizer), rows.getInt(organizer), capacity.getInt(organizer))
                    }
                    if (stock.columns <= 0 || stock.rows <= 0 || stock.capacity <= 0) return null
                    val countX = stock.columns.coerceAtMost(SIDE)
                    val countY = stock.rows.coerceAtMost(SIDE)
                    columns.setInt(organizer, countX)
                    rows.setInt(organizer, countY)
                    capacity.setInt(organizer, countX * countY)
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
                    if (!pagerType.isInstance(pager) || applyGrid(pager) == null) return
                    // Opening with a different grid does not rewrite the stock database coordinates.
                    if (binding.get() === pager) param.args[1] = false
                }
            })
            ModuleHooks.hookMethod(setup, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    applyGrid(param.thisObject)
                }
            })
            ModuleHooks.hookMethod(newPage, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || param.result !is ViewGroup) return
                    val folder = applyGrid(param.thisObject) ?: return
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
