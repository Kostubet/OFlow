package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.FlexibleGridSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.SettingsTransfer
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModuleBindingsCoverageTest {
    private val localUiControlIds = setOf(
        "appearance-layout",
        "appearance-features-style",
        "settings-3-5",
        "shade-shade_glass_component",
        "notifications-shade_glass_component",
    )

    private val customHandledPages = setOf(
        "haptic",
        "community",
        "account",
        "presets",
        "export-config",
    )

    private fun assetFile(name: String): File {
        val direct = File("src/main/assets/$name")
        if (direct.isFile) return direct
        val fromRoot = File("app/src/main/assets/$name")
        check(fromRoot.isFile) { "Unable to locate asset $name from ${File("").absolutePath}" }
        return fromRoot
    }

    @Test
    fun allSettingControlsInRuAndEnCatalogsAreBound() {
        val ru = JSONArray(assetFile("preview.json").readText())
        val en = JSONArray(assetFile("preview_en.json").readText())
        val ruIds = collectInteractiveIds(ru)
        val enIds = collectInteractiveIds(en)
        assertEquals("RU and EN catalog controls must stay identical", ruIds, enIds)

        val bound = ModuleSettingBindings.allRowIds() + localUiControlIds
        assertEquals("Bindings without a catalog row", emptySet<String>(), ModuleSettingBindings.allRowIds() - ruIds.keys)
        val missing = ruIds.filterKeys { it !in bound }
        assertTrue(
            "Unbound setting controls: ${missing.entries.joinToString { "${it.key} (${it.value})" }}",
            missing.isEmpty(),
        )
    }

    @Test
    fun restoredControlsAreReachableAndKeepTheirTypes() {
        val pages = JSONArray(assetFile("preview.json").readText())
        val rows = collectInteractiveIds(pages)
        val features = (0 until pages.length()).map(pages::getJSONObject).first { it.getString("id") == "features" }
        val sections = features.getJSONArray("sections")
        val routes = (0 until sections.length()).flatMap { section ->
            val items = sections.getJSONObject(section).getJSONArray("items")
            (0 until items.length()).map { items.getJSONObject(it).optString("to") }
        }
        assertTrue(routes.containsAll(listOf("icons", "light")))
        assertTrue(routes.none { it == "status-bar" || it == "wallpaper-glow" })
        val required = listOf("light-edge_strength_value", "light-edge_dark_opacity", "icons-colors-shadow-blur")
        for (id in required) {
            assertTrue(id, rows[id]?.endsWith(":sliderRow") == true)
            assertTrue(id, ModuleSettingBindings.get(id) is PrefBinding.SliderInt)
        }
        assertTrue(ModuleSettingBindings.get("light-edge_strength") is PrefBinding.Bool)
        val width = ModuleSettingBindings.get("light-edge_dark_width_qdp") as PrefBinding.SliderInt
        assertEquals("0.25 dp", width.format(0f))
        assertEquals("8.0 dp", width.format(100f))
    }

    @Test
    fun featureTabsDoNotRepeatEquivalentControls() {
        val catalog = JSONArray(assetFile("preview.json").readText())
        val featureByPage = buildMap {
            for (index in 0 until catalog.length()) {
                val page = catalog.getJSONObject(index)
                val id = page.getString("id")
                val root = page.optJSONArray("tabs")?.optJSONObject(0)?.optString("to").orEmpty()
                put(id, root.ifEmpty { id })
            }
        }
        val controlsByFeature = collectInteractiveIds(catalog).entries.groupBy { (_, pageAndKind) ->
            featureByPage.getValue(pageAndKind.substringBefore(':'))
        }
        val duplicates = controlsByFeature.values.flatMap { controls ->
            controls.mapNotNull { (id, _) -> ModuleSettingBindings.get(id)?.let { it to id } }
                .groupBy({ it.first }, { it.second })
                .values.filter { it.size > 1 }
        }
        assertTrue("Duplicate controls: $duplicates", duplicates.isEmpty())
    }

    @Test
    fun allPortableControlsStayWithinImportRanges() {
        val portable = SettingsDefaults.portable()
        val problems = mutableListOf<String>()
        val catalog = JSONArray(assetFile("preview.json").readText())
        for (pageIndex in 0 until catalog.length()) {
            val sections = catalog.getJSONObject(pageIndex).getJSONArray("sections")
            for (sectionIndex in 0 until sections.length()) {
                val items = sections.getJSONObject(sectionIndex).getJSONArray("items")
                for (rowIndex in 0 until items.length()) {
                    val row = items.getJSONObject(rowIndex)
                    val id = row.getString("id")
                    val binding = ModuleSettingBindings.get(id) ?: continue
                    if (portable[binding.prefKey] !is Int) continue
                    val range = SettingsTransfer.range(binding.prefKey)
                    val values = when (binding) {
                        is PrefBinding.SliderInt -> listOf(binding.toPref(0f), binding.toPref(100f))
                        is PrefBinding.ChoiceInt -> (0 until (row.optJSONArray("tabs")?.length() ?: 0))
                            .map(binding.mapOut)
                        else -> emptyList()
                    }
                    for (value in values) {
                        if (SettingsTransfer.legacyNumber(binding.prefKey, value.toLong()) !in range) {
                            problems += "$id stores ${binding.prefKey}=$value outside $range"
                        }
                    }
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun transitionSpeedControlsHaveSeparateSettingsAndKeepTheirFullRange() {
        val tilt = ModuleSettingBindings.get("motion-ui_ios_tilt_speed") as PrefBinding.SliderInt
        val deformation = ModuleSettingBindings.get("motion-ui_ios_deformation_speed") as PrefBinding.SliderInt
        assertEquals("ba31k_tilt_speed", tilt.prefKey)
        assertEquals("ba31k_deformation_speed", deformation.prefKey)
        for (binding in listOf(tilt, deformation)) {
            assertEquals(50, binding.toPref(0f))
            assertEquals(100, binding.toPref(binding.fromPref(100)))
            assertEquals(200, binding.toPref(100f))
            assertEquals(100, SettingsDefaults.integer(binding.prefKey))
        }
        assertNull(ModuleSettingBindings.get("motion-2-2"))
    }

    @Test
    fun criticalKeyAndDropdownMappingsAreAccurate() {
        assertEquals(FeatureSections.key("LOCKSCREEN"), ModuleSettingBindings.get("lock-3-0")?.prefKey)
        assertEquals(FeatureSections.key("VOLUME"), ModuleSettingBindings.get("volume-3-0")?.prefKey)
        assertEquals("volume_glass_enabled", ModuleSettingBindings.get("volume-ui_volume_glass")?.prefKey)
        assertNull(ModuleSettingBindings.get("volume-style-ui_glass_rim"))
        assertNull(ModuleSettingBindings.get("volume-3-1"))
        assertNull(ModuleSettingBindings.get("shade-shade_glass_outline_width"))
        assertNull(ModuleSettingBindings.get("notifications-shade_glass_outline_width"))
        val logo = ModuleSettingBindings.get("icons-logo-size") as PrefBinding.SliderInt
        assertEquals("icon_logo_size", logo.prefKey)
        assertEquals(50, logo.toPref(0f))
        assertEquals(100, logo.toPref(50f))
        assertEquals(150, logo.toPref(100f))
        assertEquals(FlexibleGridSettings.PLAYER_SEEK, ModuleSettingBindings.get("flex-grid-flexible_grid_player_seek")?.prefKey)
        assertEquals(true, SettingsDefaults.portable()[FlexibleGridSettings.PLAYER_SEEK])
        assertEquals(SettingsProvider.KEY_DRAWER_BLUR_ENABLED, ModuleSettingBindings.get("icons-ui_drawer_blur")?.prefKey)
        assertEquals("folder_centered_presentation", ModuleSettingBindings.get("folders-ui_folder_centered")?.prefKey)
        val blur = ModuleSettingBindings.get("folders-workspace-blur") as PrefBinding.SliderInt
        assertEquals("folder_workspace_blur", blur.prefKey)
        assertEquals(100, SettingsDefaults.integer(blur.prefKey))
        assertEquals(0, blur.toPref(0f))
        assertEquals(50, blur.toPref(50f))
        assertEquals(100, blur.toPref(100f))
        assertEquals("open_folder_material", ModuleSettingBindings.get("folders-ui_open_folder_material")?.prefKey)
        assertEquals("open_folder_glass_style", ModuleSettingBindings.get("folders-open-style")?.prefKey)
        assertEquals("large_folder_glass_own", ModuleSettingBindings.get("folders-ui_large_folder_glass")?.prefKey)
        assertEquals(SettingsProvider.KEY_GLYPH_STROKE, ModuleSettingBindings.get("light-ui_logo_outline")?.prefKey)
        assertEquals("banner_glass_enabled", ModuleSettingBindings.get("banners-3-0")?.prefKey)
        assertEquals("island_glass_enabled", ModuleSettingBindings.get("live-3-0")?.prefKey)
        assertEquals(SettingsProvider.KEY_FOLDER_BLUR_ENABLED, ModuleSettingBindings.get("folders-ui_section_enabled")?.prefKey)
        assertTrue(ModuleSettingBindings.get("app-menu-ui_app_menu_background_blur") is PrefBinding.BoolAsChoice)

        val appearance = ModuleSettingBindings.get("icons-Режим оформления") as PrefBinding.ChoiceInt
        assertEquals(DesktopAppearance.Mode.MANUAL.ordinal, appearance.mapOut(0))
        assertEquals(DesktopAppearance.Mode.DARK.ordinal, appearance.mapOut(1))
        assertEquals(DesktopAppearance.Mode.CLEAR.ordinal, appearance.mapOut(2))
        assertEquals(DesktopAppearance.Mode.TINTED.ordinal, appearance.mapOut(3))

        val shadeMaterial = ModuleSettingBindings.get("shade-3-1") as PrefBinding.ChoiceInt
        assertEquals(SoftGlassSettings.Material.FROSTED.id, shadeMaterial.mapOut(0))
        assertEquals(SoftGlassSettings.Material.LIQUID.id, shadeMaterial.mapOut(1))
        assertEquals(SoftGlassSettings.Material.NEW_ENGINE.id, shadeMaterial.mapOut(2))
        assertEquals(SoftGlassSettings.Material.SOFT_LIGHT.id, shadeMaterial.mapOut(3))
        assertEquals(2, shadeMaterial.mapIn(SoftGlassSettings.Material.NEW_ENGINE.id))
        assertEquals(3, shadeMaterial.mapIn(SoftGlassSettings.Material.SOFT_LIGHT.id))

        val globalStyle = ModuleSettingBindings.get("glass-3-1") as PrefBinding.ChoiceInt
        assertEquals(0, globalStyle.mapOut(0))
        assertEquals(1, globalStyle.mapOut(1))
        assertEquals(3, globalStyle.mapOut(2))
        assertEquals(2, globalStyle.mapOut(3))
        assertEquals(2, globalStyle.mapIn(3))
        assertEquals(3, globalStyle.mapIn(2))

        assertEquals(
            com.cosmod.launcherglass.camera.CameraZoomSettings.PHOTO_ANIM,
            ModuleSettingBindings.get("camera-photo-anim")?.prefKey,
        )
        assertEquals(
            com.cosmod.launcherglass.camera.CameraZoomSettings.LENS_CROP,
            ModuleSettingBindings.get("camera-lens-crop")?.prefKey,
        )
        assertEquals(
            com.cosmod.launcherglass.camera.CameraZoomSettings.VIDEO_LENS_SMOOTHING,
            ModuleSettingBindings.get("camera-video-lens-smoothing")?.prefKey,
        )
        assertEquals(
            com.cosmod.launcherglass.camera.CameraZoomSettings.DEFAULT_GALLERY,
            ModuleSettingBindings.get("camera-default-gallery")?.prefKey,
        )

        val dockMaterial = ModuleSettingBindings.get("dock-style-3-0") as PrefBinding.MaterialChoice
        assertNotNull(dockMaterial)
        assertTrue(dockMaterial.hasNewEngine)
        assertEquals(1, dockMaterial.frostedValue)
        assertEquals(2, dockMaterial.liquidValue)

        for (name in listOf("preview.json", "preview_en.json")) {
            val catalog = assetFile(name).readText()
            org.junit.Assert.assertFalse(catalog.contains("native_coloros_blur"))
            org.junit.Assert.assertFalse(catalog.contains("\"to\": \"updates\""))
            assertTrue(catalog.contains("about-3-2"))
        }
    }

    private fun collectInteractiveIds(pages: JSONArray): Map<String, String> = buildMap {
        for (i in 0 until pages.length()) {
            val page = pages.getJSONObject(i)
            val pageId = page.getString("id")
            if (pageId in customHandledPages) continue
            val sections = page.getJSONArray("sections")
            for (s in 0 until sections.length()) {
                val items = sections.getJSONObject(s).getJSONArray("items")
                for (r in 0 until items.length()) {
                    val item = items.getJSONObject(r)
                    val kind = item.getString("kind")
                    if (kind in setOf("switchRow", "sliderRow", "dropdownRow")) {
                        val id = item.getString("id")
                        assertNull("Duplicate setting ID $id", put(id, "$pageId:$kind"))
                    }
                }
            }
        }
    }
}
