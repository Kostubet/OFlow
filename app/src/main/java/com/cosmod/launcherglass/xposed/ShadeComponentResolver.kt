package com.cosmod.launcherglass.xposed

import android.view.View
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Component
import java.util.WeakHashMap

/** Only called for existing material hosts with per-component overrides. */
internal class ShadeComponentResolver {
    private val expanded = mutableMapOf<Class<*>, java.lang.reflect.Method?>()

    private fun expandedRow(row: View): Boolean {
        val type = row.javaClass
        if (!expanded.containsKey(type)) {
            expanded[type] = type.methods.firstOrNull {
                it.name == "isExpanded" && it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }
        }
        return runCatching { expanded[type]?.invoke(row, false) == true }.getOrDefault(false)
    }

    private val ids = WeakHashMap<View, Pair<Int, String>>()

    private fun resource(view: View): String {
        if (view.id <= 0) return ""
        val old = ids[view]
        if (old?.first == view.id) return old.second
        val name = runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")
        ids[view] = view.id to name
        return name
    }

    fun resolve(host: View?, notifications: Boolean, tile: Boolean): Component? {
        var current = host
        for (depth in 0 until 12) {
            val view = current ?: break
            val name = view.javaClass.name
            val id = resource(view)
            if (notifications) {
                when {
                    name.endsWith("DismissView") || id == "dismiss_text" || id == "clear_all" -> return Component.CLEAR
                    name.endsWith("NotificationActionListLayout") || id == "actions" -> return Component.ACTION
                    name.endsWith("NotificationChildrenContainer") -> return Component.GROUP
                    name.endsWith("ExpandableNotificationRow") -> return when {
                        NativeIconAccess.call(view, "isSummaryWithChildren") == true -> Component.GROUP
                        NativeIconAccess.call(view, "isExpanded") == true ||
                            expandedRow(view) -> Component.EXPANDED
                        else -> Component.COMPACT
                    }
                }
            } else {
                when {
                    id.contains("brightness") || name.contains("Brightness") -> return Component.BRIGHTNESS
                    id.contains("volume") || name.contains("Volume") -> return Component.VOLUME
                    id.contains("media_panel") || name.contains("MediaPanel") -> return Component.MEDIA
                    name.endsWith("QSHighlightTileView") -> return Component.LARGE
                    tile && name.contains("Tile") && view.height > 0 && view.width > 0 -> return when {
                        view.width > view.height * 1.4f -> Component.LARGE
                        view.width in (view.height * .8f).toInt()..(view.height * 1.2f).toInt() -> Component.ROUND
                        else -> Component.OTHER_TILE
                    }
                }
            }
            current = view.parent as? View
        }
        return if (!notifications && tile) Component.OTHER_TILE else null
    }
}
