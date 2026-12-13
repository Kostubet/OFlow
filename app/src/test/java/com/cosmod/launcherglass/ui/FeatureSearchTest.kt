package com.cosmod.launcherglass.ui
import com.cosmod.launcherglass.R
import org.junit.Assert.*
import org.junit.Test
class FeatureSearchTest {
    @Test fun cameraZoomIndexesActiveControlsAndDiagnostics() {
        val labels = FeatureSearch.labels("CAMERA_ZOOM")
        assertTrue(R.string.camera_zoom_photo_anim in labels)
        assertTrue(R.string.camera_zoom_lens_crop in labels)
        assertTrue(R.string.camera_zoom_default_gallery in labels)
        assertTrue(R.string.camera_zoom_diagnostics in labels)
        assertTrue(R.string.camera_zoom_speed_in in labels)
        assertTrue(R.string.camera_zoom_speed_out in labels)
        assertTrue(R.string.camera_zoom_photo_acceleration in labels)
        assertTrue(R.string.camera_zoom_photo_braking in labels)
        assertTrue(R.string.camera_zoom_photo_reset in labels)
    }
    @Test fun everyFeatureSectionIsIndexed(){
        for(section in FeatureSections.sections)assertTrue("Missing $section",FeatureSearch.labels(section).isNotEmpty())
    }
    @Test fun indexesNativePreviewSelectorsAndCurrentMotionOptions(){
        assertTrue(R.string.ui_preview_widget in FeatureSearch.labels("PHOTO"))
        assertTrue(R.string.ui_preview_style in FeatureSearch.labels("BANNERS"))
        val motion=FeatureSearch.labels("MOTION")
        assertTrue(R.string.ui_genie_trajectory in motion)
        assertTrue(R.string.ui_ios_tilt_strength in motion)
        assertTrue(R.string.ui_ios_deformation_strength in motion)
        assertTrue(FeatureSearch.labels("BA31K_MOTION").isEmpty())
        assertTrue(R.string.ui_folder_icons_blur in FeatureSearch.labels("FOLDERS"))
    }
    @Test fun iconsIndexComesFromTheFeatureRatherThanThePreview(){
        val icons=FeatureSearch.labels("ICONS")
        assertTrue(R.string.ui_icon_size in icons)
        assertTrue(R.string.glass_engine_power in icons)
        assertFalse(R.string.ui_preview_widget in icons)
        assertFalse(R.string.ui_preview_style in icons)
        assertFalse(R.string.ui_glass_preview in FeatureSearch.labels("PERFORMANCE"))
    }

    @Test fun findsIndividualSettingsInEitherLanguage(){
        val icons=FeatureSearch.Entry(
            listOf("Иконки","Icons"),listOf("значки рабочий стол"),
            listOf(1 to listOf("Размер иконок лаунчера","Launcher icon size"),
                2 to listOf("Стекло до 120 к/с","Glass at up to 120 FPS")))
        assertEquals(1,FeatureSearch.Query("launcher icon size").match(icons)?.label)
        assertEquals(1,FeatureSearch.Query("иконки размер").match(icons)?.label)
        assertEquals(2,FeatureSearch.Query("120fps").match(icons)?.label)
        assertNull(FeatureSearch.Query("размер 120fps").match(icons))
        assertNull(FeatureSearch.Query("иконки").match(icons)?.label)
    }
    @Test fun lockscreenUsesTheLabelsFromItsSharedProfileDefinitions(){
        assertTrue(R.string.lock_glass_clock in FeatureSearch.labels("LOCKSCREEN"))
        assertTrue(R.string.lock_glass_widgets in FeatureSearch.labels("LOCKSCREEN"))
    }

    @Test fun unrelatedSectionsDoNotMatchLockscreenSettingsThroughPreviewRefresh() {
        val lockscreenLabels = setOf(R.string.lock_glass_clock, R.string.lock_glass_widgets, R.string.lock_glass_capsule)
        for (section in (FeatureSections.sections - "LOCKSCREEN") + "CAMERA_ZOOM") {
            assertTrue(section, FeatureSearch.labels(section).none { it in lockscreenLabels })
        }
        assertFalse(R.string.ui_device_unknown in FeatureSearch.labels("CAMERA_ZOOM"))
    }
    @Test fun appMenuIndexesItsGlassControls() {
        val labels = FeatureSearch.labels("APP_MENU")
        assertTrue(R.string.ui_app_menu_material in labels)
        assertTrue(R.string.ui_blur_style in labels)
        assertTrue(R.string.glass_blur_group in labels)
        assertTrue(R.string.shade_glass_blur_opacity in labels)
        assertTrue(R.string.island_opacity in labels)
        assertTrue(R.string.glass_lens_height in labels)
        assertTrue(R.string.ui_app_menu_background_blur in labels)
    }

    @Test fun drawerFoldersIndexTheirIndependentGlassControls() {
        val labels = FeatureSearch.labels("DRAWER_FOLDERS")
        assertTrue(R.string.ui_drawer_folders_material in labels)
        assertTrue(R.string.ui_blur_style in labels)
        assertTrue(R.string.glass_lens_height in labels)
        assertTrue(R.string.soft_glass_width in labels)
        assertFalse(R.string.ui_app_menu_background_blur in labels)
        assertFalse(FeatureSections.booleans.getValue(FeatureSections.key("DRAWER_FOLDERS")))
    }

    @Test fun shadeSearchIndexesBothPanelsAndMaterialOptions(){
        val labels=FeatureSearch.labels("SHADE")
        assertTrue(R.string.shade_glass_control in labels)
        assertTrue(R.string.shade_glass_notifications in labels)
        assertTrue(R.string.glass_blur_group in labels)
        assertTrue(R.string.shade_glass_blur_opacity in labels)
        assertFalse(R.string.shade_glass_dispersion_strength in labels)
        assertTrue(R.string.soft_glass_width in labels)
        assertTrue(R.string.soft_glass_width in FeatureSearch.labels("ICONS"))
        assertTrue(R.string.shade_glass_control_background in labels)
        assertTrue(R.string.ui_blur_style in labels)
        assertTrue(R.string.ui_blur_style in FeatureSearch.labels("SIDEBAR"))
        assertTrue(R.string.soft_glass_direction in FeatureSearch.labels("SIDEBAR"))
        assertTrue(R.string.soft_glass_lock in FeatureSearch.labels("LOCKSCREEN"))
    }
}
