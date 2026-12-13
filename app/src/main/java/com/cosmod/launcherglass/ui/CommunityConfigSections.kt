package com.cosmod.launcherglass.ui

import com.cosmod.launcherglass.R

internal enum class CommunityConfigSection(val label: Int, private vararg val prefixes: String) {
    ICONS(R.string.community_section_icons, "color_", "icon_", "glyph_", "desktop_", "drawer_"),
    FOLDERS(R.string.community_section_folders, "folder_", "large_folder_", "open_folder_"),
    WIDGETS(R.string.community_section_widgets, "widget_", "photo_widget_"),
    DOCK(R.string.community_section_dock, "dock_", "indicator_"),
    NOTIFICATIONS(R.string.community_section_notifications, "banner_", "island_", "shade_notification_"),
    QUICK_SETTINGS(R.string.community_section_quick_settings, "shade_", "flexible_grid_"),
    LOCKSCREEN(R.string.community_section_lockscreen, "lock_", "lockscreen_", "aod_"),
    MOTION(R.string.community_section_motion, "ba31k_", "app_genie_"),
    CAMERA(R.string.community_section_camera, "camera_"),
    OTHER(R.string.community_section_other);

    companion object {
        fun changed(applied: Map<String, Any>, current: Map<String, Any>): List<CommunityConfigSection> =
            (applied.keys + current.keys).asSequence().filter { key -> applied[key] != current[key] }
                .map { key -> entries.firstOrNull { section -> section.prefixes.any(key::startsWith) } ?: OTHER }
                .distinct().sortedBy { it.ordinal }.toList()
    }
}
