package com.kostubet.cpi.design

/** Derive the sections from the catalogue IDs, independent of the translated labels. */
internal fun colorGroups(page: String, groups: List<Group>, en: Boolean): List<Group> {
    if (page == "icons-colors" || page == "widgets-colors") {
        val content = groups.filter { group -> group.rows.any { row ->
            val key = ModuleSettingBindings.get(row.id)?.prefKey.orEmpty()
            key.contains("_logo_") || key.startsWith("glyph_shadow_") || key == "widget_elements_follow_background"
        } }
        if (content.isNotEmpty()) return listOf(
            Group(if (en) "Material and colour" else "Материал и цвет", groups.filterNot { it in content }.flatMap(Group::rows)),
            Group(if (en) "Logos and elements" else "Значки и элементы", content.flatMap(Group::rows)),
        ).filter { it.rows.isNotEmpty() }
    }
    return groups
}

internal enum class GlassSection { COMMON, FROSTED, LIQUID, ENGINE, SOFT, OTHER }

internal fun glassSection(row: Setting): GlassSection {
    val key = ModuleSettingBindings.get(row.id)?.prefKey ?: row.id
    return when {
        row.kind == "dropdownRow" -> GlassSection.COMMON
        key.endsWith("_soft_brightness") || key.endsWith("_soft_saturation") ||
            key.endsWith("_soft_contrast") || key.endsWith("_soft_keep_white") -> GlassSection.COMMON
        row.id.endsWith("-ui_liquid_width") || row.id.endsWith("-open-width") ||
            key.startsWith("lock_") && key.endsWith("_width") && !key.contains("_engine_") && !key.contains("_soft_") -> GlassSection.LIQUID
        key.endsWith("_lens_height") -> GlassSection.ENGINE
        key.endsWith("_soft_width") || key.contains("_soft_") && row.kind != "dropdownRow" || row.id.contains("soft_glass_") ->
            GlassSection.SOFT
        row.id.contains("-optics-") ||
            key.contains("_engine_") && key.endsWith("_power") ||
            key.endsWith("_edge_width") && (key.contains("_engine_") || key.contains("_kyant_")) ||
            key.endsWith("_edge_light") && (key.contains("_engine_") || key.contains("_kyant_")) ||
            key.endsWith("_kyant_engine_blur_radius") || key.endsWith("_lens_height") && (key.contains("_engine_") || key.contains("_kyant_")) -> GlassSection.ENGINE
        key.endsWith("_distortion") || key.endsWith("_strength") && key.startsWith("large_folder") ||
            key.endsWith("_width") && (key.contains("liquid") || key.contains("_glass_")) -> GlassSection.LIQUID
        row.id.endsWith("-shade_glass_radius") -> GlassSection.FROSTED
        row.kind in setOf("arrowRow", "button", "basicRow") -> GlassSection.OTHER
        else -> GlassSection.COMMON
    }
}

internal fun glassGroups(page: String, groups: List<Group>, en: Boolean, filtered: Boolean = false): List<Group> {
    if (!page.endsWith("-style") && page !in setOf("app-menu", "drawer-folders", "shade", "notifications", "sidebar", "folders")) {
        return groups
    }
    fun title(section: GlassSection) = when {
        filtered && section in setOf(GlassSection.LIQUID, GlassSection.FROSTED, GlassSection.ENGINE) ->
            if (en) "Optics" else "Оптика"
        filtered && section == GlassSection.SOFT -> if (en) "Light and colour" else "Свет и цвет"
        else -> when (section) {
        GlassSection.COMMON -> if (en) "Glass and blur" else "Материал и размытие"
        GlassSection.FROSTED -> if (en) "Classic engine" else "Обычный движок"
        GlassSection.LIQUID -> "Liquid Glass"
        GlassSection.ENGINE -> if (en) "New engine" else "Новый движок"
        GlassSection.SOFT -> if (en) "Soft Light" else "Мягкий свет"
        GlassSection.OTHER -> ""
        }
    }
    val standardStyle = page.endsWith("-style") && page !in setOf("lock-style", "dock-style", "folders-style")
    val inputs = if (standardStyle) {
        val (frame, material) = groups.partition { it.rows.any { row -> row.id.contains("photo_widget_fade") || row.id.contains("banner_shadow") } }
        listOf(Group("", material.flatMap(Group::rows))) + frame
    } else groups
    val separated = inputs.flatMap { group ->
        val sections = group.rows.groupBy(::glassSection)
        val mixed = sections.size > 1 || group.title.contains("движок", ignoreCase = true) ||
            group.title.contains("engine", ignoreCase = true)
        GlassSection.entries.mapNotNull { section ->
            val rows = sections[section] ?: return@mapNotNull null
            val scoped = page in setOf("lock-style", "dock-style", "folders-style") &&
                group.title.isNotBlank() && group.rows.any { it.id.startsWith("restore-") ||
                    it.id.contains("engine_indicator_") || it.id.contains("engine_large_folders_") }
            val shared = filtered && group.rows.any { row ->
                row.id.contains("glass_engine_") || row.id.contains("_new_engine_") ||
                    row.id.endsWith("-5-2") || row.id.contains("soft_glass_")
            }
            val caption = if (scoped) group.title
                else if (shared) title(section)
                else if (section == GlassSection.COMMON && group.title.isNotBlank()) group.title
                else if (mixed || section != GlassSection.COMMON || group.title.isBlank()) title(section) else group.title
            Group(caption, rows.sortedWith(compareBy<Setting> { if (it.kind == "dropdownRow" || it.kind == "switchRow") 0 else 1 }
                .thenBy { if (it.id.contains("blur") || it.id.endsWith("-3-1")) 0 else 1 }))
        }
    }
    if (!standardStyle) {
        if (!filtered) return separated
        val result = mutableListOf<Group>()
        for (group in separated) {
            val previous = result.lastOrNull()
            if (previous != null && previous.title.isNotBlank() && previous.title == group.title) {
                result[result.lastIndex] = Group(group.title, previous.rows + group.rows)
            } else result.add(group)
        }
        return result
    }
    return separated.groupBy(Group::title).map { (title, items) -> Group(title, items.flatMap(Group::rows)) }
}


/** Resolve each independent material through the same bindings as its dropdown. */
internal fun activeGlassGroups(
    page: String,
    groups: List<Group>,
    pages: Map<String, Page>,
    en: Boolean,
    selected: (Setting) -> Int,
): List<Group> {
    val base = functionPreviewBase(page)
    val main = when (page) {
        "glass", "glass-style", "shade", "notifications" -> "$base-3-1"
        "sidebar" -> "restore-sidebar_soft_material"
        "app-menu" -> "app-menu-ui_app_menu_material"
        "drawer-folders" -> "drawer-folders-ui_drawer_folders_material"
        "dock", "folders" -> ""
        else -> if (page.endsWith("-style")) "$page-3-0" else return groups
    }
    val choices = (pages[base]?.groups.orEmpty() + groups).flatMap(Group::rows)
        .filter { it.kind == "dropdownRow" }.associateBy(Setting::id)
    val lockChoices = if (page == "lock-style") choices.values.mapNotNull { row ->
        val binding = ModuleSettingBindings.get(row.id) as? PrefBinding.MaterialChoice
        if (binding == null || row.id == main) null else binding.engineKey.removeSuffix("new_engine") to row.id
    }.toMap() else emptyMap()
    val modes = mutableMapOf<String, Int>()
    fun mode(id: String) = modes.getOrPut(id) {
        val row = choices[id] ?: return@getOrPut -2
        val index = selected(row)
        when {
            page == "sidebar" -> (index + 3) % 4
            id == "dock-Стиль индикатора" -> index - 1
            else -> index
        }
    }
    val filtered = groups.mapNotNull { group ->
        val rows = group.rows.filter { row ->
            if (row.kind == "dropdownRow") return@filter true
            val key = ModuleSettingBindings.get(row.id)?.prefKey ?: row.id
            val selector = when {
                base == "dock" && key.contains("indicator_") -> "dock-Стиль индикатора"
                base == "folders" && key.contains("large_folder") -> "folders-large_folder_glass_style"
                page == "folders" && (row.id.startsWith("folders-open-") || key.contains("engine_open_folder")) -> "folders-open-style"
                page == "lock-style" && row.id.startsWith("restore-") -> lockChoices.entries.firstOrNull { key.startsWith(it.key) }?.value ?: main
                else -> main
            }
            val type = mode(selector)
            if (type == -2) return@filter true
            if (type == -1 && key != "indicator_keep_visible") return@filter false
            // The panel shader shares tone, strength and blur across materials.
            val panel = page == "shade" || page == "notifications" || page == "sidebar"
            if (panel && key.contains("_soft_")) {
                return@filter when (key.substringAfter("_soft_")) {
                    "width", "release_035" -> type == 3
                    "shine", "refraction" -> type != 0 && (type != 2 || page == "sidebar")
                    "tilt", "response", "angle" -> type != 0
                    "exposure" -> type != 2 || page == "sidebar"
                    else -> true
                }
            }
            if (key.endsWith("_distortion") || key.endsWith("_lens_height") ||
                key == "large_folder_glass_strength") return@filter type > 0
            when (glassSection(row)) {
                GlassSection.SOFT -> type == 3
                GlassSection.LIQUID -> type == 1 || type == 2
                GlassSection.ENGINE -> type == 2
                GlassSection.FROSTED -> type != 2
                else -> type != 0 || !key.endsWith("_dispersion")
            }
        }
        if (rows.isEmpty()) null else Group(group.title, rows)
    }
    return glassGroups(page, filtered, en, filtered = true)
}
