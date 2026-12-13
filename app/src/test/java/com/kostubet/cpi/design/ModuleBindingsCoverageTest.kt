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
        assertEquals("RU and EN catalog control sets must stay identical", ruIds.keys, enIds.keys)

        val bound = ModuleSettingBindings.allRowIds() + localUiControlIds
        val missing = ruIds.filterKeys { it !in bound }
        assertTrue(
            "Unbound setting controls: ${missing.entries.joinToString { "${it.key} (${it.value})" }}",
            missing.isEmpty(),
        )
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
        val volumeRim = ModuleSettingBindings.get("volume-style-ui_glass_rim") as PrefBinding.SliderInt
        assertEquals("volume_glass_rim", volumeRim.prefKey)
        assertEquals(0, volumeRim.toPref(0f))
        assertEquals(100, volumeRim.toPref(50f))
        assertEquals(200, volumeRim.toPref(100f))
        assertNull(ModuleSettingBindings.get("volume-3-1"))
        assertEquals(
            ShadeGlassSettings.CONTROL_OUTLINE_WIDTH_STEPS,
            ModuleSettingBindings.get("shade-shade_glass_outline_width")?.prefKey,
        )
        assertNull(ModuleSettingBindings.get("notifications-shade_glass_outline_width"))
        assertEquals(FlexibleGridSettings.PLAYER_SEEK, ModuleSettingBindings.get("flex-grid-flexible_grid_player_seek")?.prefKey)
        assertEquals(true, SettingsDefaults.portable()[FlexibleGridSettings.PLAYER_SEEK])
        assertEquals(SettingsProvider.KEY_DRAWER_BLUR_ENABLED, ModuleSettingBindings.get("icons-ui_drawer_blur")?.prefKey)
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

        val cameraMode = ModuleSettingBindings.get("camera-camera_zoom_mode") as PrefBinding.ChoiceInt
        assertEquals(0, cameraMode.mapOut(0))
        assertEquals(4, cameraMode.mapOut(1))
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
                        put(item.getString("id"), "$pageId:$kind")
                    }
                }
            }
        }
    }
}
