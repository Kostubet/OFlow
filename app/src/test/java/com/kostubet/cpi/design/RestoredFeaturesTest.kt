package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.EdgeSettings
import com.cosmod.launcherglass.ui.LockscreenSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RestoredFeaturesTest {
    private fun catalog(language: String = ""): List<Page> {
        val path = "src/main/assets/preview$language.json"
        val source = JSONArray(listOf(File(path), File("app/$path")).first { it.exists() }.readText())
        return List(source.length()) { i ->
            val page = source.getJSONObject(i)
            val groups = page.getJSONArray("sections")
            Page(page.getString("id"), page.getString("title"), List(groups.length()) { g ->
                val group = groups.getJSONObject(g)
                val items = group.getJSONArray("items")
                Group(group.optString("caption"), List(items.length()) { j ->
                    val row = items.getJSONObject(j)
                    Setting(row.getString("id"), row.getString("kind"), row.getString("label"))
                })
            }, emptyList(), 0)
        }
    }

    private fun bindings(page: Page) = page.groups.flatMap { it.rows }.mapNotNull { ModuleSettingBindings.get(it.id) }

    @Test
    fun independentSurfaceControlsCoverTheOriginalKeysInBothLanguages() {
        for (locale in listOf("", "_en")) {
            val pages = catalog(locale).associateBy { it.id }
            val icons = bindings(pages.getValue("icons")).map { it.prefKey }
            assertTrue(icons.containsAll(listOf("design_enabled", "glyph_stroke", "glyph_stroke_width",
                "glyph_stroke_brightness", "glyph_stroke_opacity", "volume_enabled", "gradient_opacity",
                "icon_logo_size")))
            for (index in 0 until EdgeSettings.count) {
                val section = if (index in LockscreenSettings.Surface.entries.map { it.edgeSurface }) "lock" else "light"
                val controls = bindings(pages.getValue(section))
                if (section == "lock") {
                    assertTrue(controls.none { it.prefKey.startsWith("edge_lock_") })
                    continue
                }
                val fields = mutableListOf("dark_enabled", "dark_width_qdp", "dark_opacity", "dark_softness", "dark_overlap")
                if (index != LockscreenSettings.Surface.CLOCK.edgeSurface) {
                    fields.addAll(listOf("enabled", "motion", "width", "softness", "strength", "direction", "spread"))
                }
                for (field in fields) {
                    val key = EdgeSettings.key(index, field)
                    val binding = controls.single { it.prefKey == key }
                    when (binding) {
                        is PrefBinding.SliderInt -> assertTrue(key, binding.extraKeys.isEmpty())
                        is PrefBinding.Bool -> assertTrue(key, binding.extraKeys.isEmpty())
                        else -> fail(key)
                    }
                }
            }
            val keys = pages.values.flatMap(::bindings).map { it.prefKey }.toSet()
            for (surface in SoftGlassSettings.Surface.entries) {
                for (parameter in SoftGlassSettings.Parameter.entries) {
                    if (surface.panel != null && parameter == SoftGlassSettings.Parameter.EXPOSURE) continue
                    val removed = parameter in listOf(SoftGlassSettings.Parameter.SHINE,
                        SoftGlassSettings.Parameter.RESPONSE, SoftGlassSettings.Parameter.ANGLE)
                    assertEquals(surface.key(parameter), !removed, surface.key(parameter) in keys)
                }
                assertFalse(surface.tilt in keys)
                if (surface.supportsMaterials) assertTrue(surface.material in keys)
                surface.panel?.let { panel ->
                    assertTrue(surface.releaseGlass in keys)
                    for (field in listOf("power", "lens_height",
                        "backdrop_brightness", "blur_radius", "blur_opacity")) {
                        assertTrue("${panel.newEngine}_$field" in keys)
                    }
                }
            }
            val required = listOf("background_radius", "background_blur_opacity", "background_brightness",
                "tile_hue", "tile_saturation", "tile_brightness", "tile_tint_opacity", "tile_blur_radius",
                "soft_keep_white").map { "shade_glass_control_$it" } +
                listOf("shade_glass_disable_backdrop_zoom", "icon_appearance", "blur_color_depth_stage",
                    "glass_engine_app_menu_blur_opacity", "glass_engine_app_menu_soft_width",
                    "glass_engine_drawer_folders_blur_opacity", "glass_engine_drawer_folders_soft_width")
            assertEquals(emptySet<String>(), required.toSet() - keys)
        }
    }

    @Test
    fun logoSizingKeepsLightAndOutlineWhileRemovingOtherRimControls() {
        for (locale in listOf("", "_en")) {
            val pages = catalog(locale)
            val outsideLight = pages.filterNot { it.id == "light" }.flatMap { it.groups }.flatMap(Group::rows)
            assertTrue(outsideLight.none { it.id.endsWith("_glass_rim") || it.id.contains("_engine_edge_") ||
                it.id.endsWith("_edge_light") || it.id.endsWith("_edge_width") || it.id.contains("_highlight_") ||
                it.id.contains("black_outline") || it.id.startsWith("restore-edge_") })
            assertEquals(4, outsideLight.count { it.id.startsWith("light-ui_logo_outline") })
            assertEquals(88 + 3 * 12, bindings(pages.single { it.id == "light" }).size)
            assertTrue(outsideLight.any { it.id == "export-config-share" && it.kind == "button" })
            assertEquals(100, SettingsDefaults.integer("icon_logo_size"))
        }
    }

    @Test
    fun menuColoursAndGeometryAreIndependentOfOpticalControls() {
        for (page in listOf("app-menu", "drawer-folders")) {
            val prefix = page.replace('-', '_') + "_glass_"
            for ((id, key) in mapOf("glass_corner" to "corner", "saturation" to "saturation",
                "hue" to "hue", "coloring_wallpaper" to "wallpaper")) {
                assertEquals(prefix + key, ModuleSettingBindings.get("$page-ui_$id")?.prefKey)
                assertTrue(prefix + key in SettingsDefaults.portable())
            }
        }
    }

    @Test
    fun selectedComponentHasItsOwnSettingsAndFallback() {
        for (component in ShadeGlassSettings.Component.entries) {
            val surface = SoftGlassSettings.Surface.entries.first { it.panel == component.panel }
            val data = mutableMapOf(component.mode to 1, component.radius to 37,
                component.opacity to 46, component.blurOpacity to 84)
            fun profile() = SoftGlassSettings.profile(surface, { key, fallback -> data[key] ?: fallback }, { false })
            val base = profile()
            val custom = requireNotNull(base.forComponent(component))
            assertEquals(37, custom.optics?.radius)
            assertEquals(46, custom.componentOpacity)
            assertEquals(84, custom.optics?.blur?.opacity)
            assertSame(base, base.forComponent(component.panel.components.first { it != component }))
            for (field in listOf("radius", "opacity", "blur_opacity")) {
                val slider = SurfaceControls.component(component, field)
                assertTrue(slider.prefKey in data)
                assertEquals(-1, slider.toPref(0f))
            }
            data[component.mode] = 2
            assertNull(profile().forComponent(component))
            data[component.mode] = 0
            assertTrue(profile().components.isEmpty())
        }
    }

    @Test
    fun styleAndColourGroupsKeepEachControlExactlyOnce() {
        for (locale in listOf("", "_en")) {
            for (page in catalog(locale)) {
                val expected = page.groups.flatMap(Group::rows).map(Setting::id).sorted()
                val colorIds = colorGroups(page.id, page.groups, locale == "_en")
                    .flatMap(Group::rows).map(Setting::id).sorted()
                val styleIds = glassGroups(page.id, page.groups, locale == "_en")
                    .flatMap(Group::rows).map(Setting::id).sorted()
                assertEquals(page.id, expected, colorIds)
                assertEquals(page.id, expected, styleIds)
            }
        }
        val icons = catalog().associateBy(Page::id)
        val colors = colorGroups("icons-colors", icons.getValue("icons-colors").groups, false)
        assertEquals(listOf("Материал и цвет", "Значки и элементы"), colors.map(Group::title))
        val style = glassGroups("icons-style", icons.getValue("icons-style").groups, false)
        assertTrue(style.map(Group::title).containsAll(listOf("Liquid Glass", "Новый движок", "Мягкий свет")))
        val removed = SettingsDefaults.portable().keys.filter {
            it.startsWith("wallpaper_glow_") || it.startsWith("status_bar_blur_")
        }
        assertTrue(removed.isEmpty())
    }

    @Test
    fun onlySelectedEngineControlsAppearWithIndependentMaterials() {
        for (locale in listOf("", "_en")) {
            val pages = catalog(locale).associateBy(Page::id)
            fun visible(page: String, mode: Int, extra: Map<String, Int> = emptyMap()): List<String> =
                activeGlassGroups(page, pages.getValue(page).groups, pages, locale.isNotEmpty()) {
                    extra[it.id] ?: mode
                }.flatMap(Group::rows).map(Setting::id)
            for (page in listOf("icons-style", "widgets-style", "live-style", "volume-style", "banners-style")) {
                for (mode in 0..3) {
                    val ids = visible(page, mode)
                    assertTrue("$page $mode", "$page-3-0" in ids && "$page-3-1" in ids)
                    assertEquals("$page $mode", mode == 1 || mode == 2, "$page-ui_liquid_width" in ids)
                    assertEquals("$page $mode", mode != 0, "$page-ui_liquid_distortion" in ids)
                    assertEquals("$page $mode", mode == 2, ids.any { it.endsWith("_power") })
                    assertEquals("$page $mode", mode == 3, ids.any { it.endsWith("_soft_width") })
                }
            }
            for (mode in 0..3) {
                val sidebar = visible("sidebar", mode)
                assertTrue("restore-sidebar_soft_material" in sidebar)
                assertEquals(mode == 0, "sidebar-soft_glass_width" in sidebar)
                val shade = visible("shade", mode)
                assertTrue("shade-5-1" in shade)
                assertEquals(mode == 2, "restore-shade_glass_control_kyant_engine_power" in shade)
                assertEquals(mode == 3, "shade-soft_glass_width" in shade)
            }
            val dock = visible("dock-style", 1, mapOf("dock-Стиль индикатора" to 4))
            assertTrue("dock-style-ui_liquid_width" in dock)
            assertTrue("dock-style-glass_engine_indicator_soft_width" in dock)
            assertFalse("dock-style-glass_engine_dock_soft_width" in dock)
            val folders = visible("folders-style", 0, mapOf("folders-large_folder_glass_style" to 2))
            assertTrue("folders-style-glass_engine_large_folders_power" in folders)
            assertFalse("folders-style-glass_engine_folders_power" in folders)
            val lock = visible("lock-style", 0, mapOf("lock-style-Материал · Кнопки ввода PIN" to 3))
            assertTrue("restore-lock_pin_new_engine_soft_width" in lock)
            assertFalse("restore-lock_pin_new_engine_power" in lock)
            assertFalse("restore-lock_clock_new_engine_soft_width" in lock)
        }
    }

    @Test
    fun localProfilesRetainTheirOwnStorageAndKeySets() {
        val pages = catalog()
        val portable = SettingsDefaults.portable().keys
        for ((section, legacy) in ProfileScope.sections) {
            val scope = ProfileScope.from("presets/$section", pages)
            assertTrue(scope.keys.isNotEmpty() && scope.keys.size < portable.size)
            assertEquals("named_settings_$legacy", scope.storageKey)
            assertEquals("saved_preset_$legacy", scope.legacyKey)
            assertEquals(section, section == "camera", "camera_zoom_photo_anim" in scope.keys)
        }
        val shade = ProfileScope.from("presets/shade", pages).keys
        for (component in ShadeGlassSettings.Component.entries) {
            assertTrue(shade.containsAll(listOf(component.mode, component.radius, component.opacity, component.blurOpacity)))
        }
        assertEquals(portable, ProfileScope.from("presets", pages).keys)
        assertFalse("folder_blur_enabled" in ProfileScope.from("presets/icons", pages).keys)
        assertTrue("glyph_stroke" in ProfileScope.from("presets/icons", pages).keys)
    }
}
