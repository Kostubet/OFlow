package com.cosmod.launcherglass.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTransferTest {
    @Test fun localFilesKeepCompatibleValuesAndClampOldRanges() {
        val saved = """
            {
                "format": "cherrypick-icons-settings",
                "version": 1,
                "settings": {
                    "volume_glass_height": 170,
                    "volume_glass_enabled": true,
                    "feature_section_volume": false
                }
            }
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) { SettingsTransfer.parseDocument(saved) }
        val restored = SettingsTransfer.readLocalDocument(saved.byteInputStream()).values
        assertEquals(160, restored["volume_glass_height"])
        assertEquals(true, restored["volume_glass_enabled"])
        assertEquals(false, restored[FeatureSections.key("VOLUME")])
    }

    @Test fun localImportStillRejectsInvalidTypesAndOversizeFiles() {
        val wrongType = """
            {"format":"cherrypick-icons-settings","version":1,"settings":{"volume_glass_enabled":"true"}}
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransfer.readLocalDocument(wrongType.byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransfer.readLocalDocument(ByteArray(64 * 1024 + 1).inputStream())
        }
    }

    @Test fun softLightProfilesHaveIndependentPortableControls() {
        val defaults = SettingsDefaults.portable()
        val surfaces = SoftGlassSettings.Surface.entries
        assertEquals(surfaces.size, surfaces.map { it.enabled }.toSet().size)
        for (surface in surfaces) {
            assertEquals(false, defaults[surface.enabled])
            val exposure = surface.key(SoftGlassSettings.Parameter.EXPOSURE)
            assertEquals(0, defaults[exposure])
            assertEquals(-100L..100L, SettingsTransfer.range(exposure))
            if (surface.supportsMaterials) {
                assertEquals(0, defaults[surface.material])
                assertEquals(0L..3L, SettingsTransfer.range(surface.material))
                assertTrue(surface.material in surface.keys())
            } else {
                assertTrue(surface.material !in defaults)
                assertEquals(SoftGlassSettings.Material.SOFT_LIGHT, surface.material(3))
            }
        }
    }

    @Test fun cameraTuningIsPortableButActivationAndLoggingRequireLocalOptIn() {
        val zoom = com.cosmod.launcherglass.camera.CameraZoomSettings
        val defaults = SettingsDefaults.portable()
        assertTrue(zoom.DIAGNOSTICS !in defaults)
        assertTrue(defaults.keys.filter { it.startsWith("camera_zoom_") }.all {
            it in zoom.booleans || it in zoom.ranges
        })
        assertEquals(50L..175L, SettingsTransfer.range(zoom.photoSpeedIn.key))
        assertTrue(zoom.photoSpeedIn.key in defaults)
    }

    @Test fun oldCameraSettingsAreIgnoredAndShadowChannelsSurviveImport() {
        val saved = """
            {"format":"cherrypick-icons-settings","version":1,"settings":{
                "camera_zoom_enabled":true,"camera_zoom_mode":4,"camera_zoom_in":250,
                "camera_zoom_photo_speed_in":135,"glyph_shadow_enabled":true,
                "glyph_shadow_hue":320,"glyph_shadow_saturation":80,"glyph_shadow_brightness":60,
                "glyph_shadow_opacity":70,"glyph_shadow_x":-10,"glyph_shadow_y":12,"glyph_shadow_blur":9
            }}
        """.trimIndent()
        val restored = SettingsTransfer.parse(saved)
        assertEquals(listOf("camera_zoom_photo_speed_in"), restored.keys.filter { it.startsWith("camera_zoom_") })
        assertEquals(135, restored["camera_zoom_photo_speed_in"])
        assertEquals(8, restored.keys.count { it.startsWith("glyph_shadow_") })
        assertEquals(-10, restored["glyph_shadow_x"])
        assertEquals(320, restored["glyph_shadow_hue"])
        assertEquals(false, SettingsDefaults.portable()["glyph_shadow_enabled"])
    }

    @Test fun everyPortableIntegerDefaultPassesImportValidation() {
        SettingsDefaults.portable().forEach { (key, value) ->
            if (value is Int) {
                val portable = SettingsTransfer.legacyNumber(key, value.toLong())
                assertTrue("$key=$portable is outside the import range", portable in SettingsTransfer.range(key))
            }
        }
    }

    @Test fun dockBlurMigratesOldIconRadiusWithoutAcceptingArbitraryValues() {
        val dock = SettingsProvider.KEY_DOCK_BLUR
        assertEquals(40L, SettingsTransfer.legacyNumber(dock, 49))
        assertEquals(39L, SettingsTransfer.legacyNumber(dock, 39))
        assertTrue(SettingsTransfer.legacyNumber(dock, 51) !in SettingsTransfer.range(dock))
        assertEquals(49L, SettingsTransfer.legacyNumber(SettingsProvider.KEY_BLUR_RADIUS, 49))
    }

    @Test fun kyantMaterialFromOldConfigsConvertsToTheSeparateEngineSwitch() {
        val glass = GlassEngineSettings
        val style = SettingsProvider.KEY_BLUR_STYLE
        val width = glass.key(glass.ICONS, GlassEngineSettings.Parameter.EDGE_WIDTH)
        val power = glass.key(glass.ICONS, GlassEngineSettings.Parameter.POWER)
        val light = glass.key(glass.ICONS, GlassEngineSettings.Parameter.EDGE_LIGHT)
        val old = mapOf<String, Any>(style to 3, "kyant_width" to 68,
            "kyant_distortion" to 79, "kyant_highlight" to 30L, light to 44)
        val values = old + glass.legacyIconMaterial(old)
        assertEquals(SettingsProvider.BLUR_STYLE_LIQUID, values[style])
        assertEquals(true, values[glass.ICONS])
        assertEquals(68, values[width])
        assertEquals(79, values[power])
        assertEquals(44, values[light])
        assertTrue(glass.legacyIconMaterial(values).isEmpty())
        assertTrue(glass.legacyIconMaterial(mapOf(style to "3")).isEmpty())
    }
}
