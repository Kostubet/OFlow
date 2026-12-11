package com.kostubet.cpi.design

internal enum class PreviewLayout { Refreshed, Classic }

internal fun Page.refreshedGroups(isEn: Boolean = false): List<Group> = when (id) {
    "settings" -> regroup(
        (if (isEn) "Appearance" else "Оформление") to listOf("appearance-features-style", "appearance-theme", "settings-3-5"),
        (if (isEn) "Effects" else "Эффекты") to listOf("settings-3-1", "settings-3-2", "settings-3-3"),
        (if (isEn) "Module" else "Модуль") to listOf("settings-5-0", "settings-ui_boot_restart_toast"),
        (if (isEn) "Developer" else "Для разработчиков") to listOf(
            "settings-5-1",
            "settings-ui_gpu_effects",
            "settings-ui_color_depth",
            "settings-ui_color_depth_bits",
            "settings-ui_disable_edge_optimization",
            "settings-ui_optimize_mini_icons",
        ),
    )
    "about" -> regroup(
        (if (isEn) "Module" else "Модуль") to listOf("about-3-1", "about-3-2", "about-3-3"),
        (if (isEn) "Project & support" else "Проект и поддержка") to listOf("about-5-0", "about-6-0", "about-6-1", "about-ui_support_project"),
        (if (isEn) "Version info" else "Сведения о версии") to listOf("about-Версия модуля", "about-Сборка модуля", "about-6-2"),
    )
    "overview" -> groups
    else -> groups
}

private fun Page.regroup(
    vararg sections: Pair<String, List<String>>,
    key: (Setting) -> String = Setting::id,
): List<Group> {
    val rows = groups.flatMap(Group::rows).groupBy(key).toMutableMap()
    val sorted = sections.mapNotNull { (title, keys) ->
        keys.flatMap { rows.remove(it).orEmpty() }.takeIf(List<Setting>::isNotEmpty)?.let { Group(title, it) }
    }
    return sorted + groups.mapNotNull { group ->
        group.rows.filter { key(it) in rows }.takeIf(List<Setting>::isNotEmpty)?.let { group.copy(rows = it) }
    }
}
