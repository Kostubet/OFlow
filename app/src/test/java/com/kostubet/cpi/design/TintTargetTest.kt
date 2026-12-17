package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.SurfaceTintSettings
import com.cosmod.launcherglass.ui.WidgetSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TintTargetTest {
    @Test
    fun shadowColorIsIndependentOfLogoTint() {
        val shadow = target("icons-colors-shadow-color")
        assertEquals("glyph_shadow_hue", shadow.hue.prefKey)
        assertEquals("glyph_shadow_saturation", shadow.saturation.prefKey)
        assertEquals("glyph_shadow_brightness", shadow.brightness.prefKey)
        assertNull(shadow.wallpaper)
    }

    @Test
    fun widgetBackgroundAndContentUseIndependentColorChannels() {
        val plate = target("widgets-colors-plate_hue")
        val content = target("widgets-colors-ui_hue")
        assertEquals(SurfaceTintSettings.key(2, "hue"), plate.hue.prefKey)
        assertEquals(SurfaceTintSettings.key(2, "saturation"), plate.saturation.prefKey)
        assertEquals(SurfaceTintSettings.key(2, "opacity"), plate.opacity?.prefKey)
        assertEquals(WidgetSettings.HUE, content.hue.prefKey)
        assertEquals(WidgetSettings.TINT_SATURATION, content.saturation.prefKey)
        assertEquals(WidgetSettings.TINT_TRANSPARENCY, content.opacity?.prefKey)
        assertTrue(content.opacity?.inverse == true)
    }

    @Test
    fun commonColorPickerPreservesSurfaceTargets() {
        val tint = target("glass-colors-ui_hue")
        val saturation = tint.saturation as PrefBinding.SliderInt
        assertEquals((2..5).map { SurfaceTintSettings.key(it, "saturation") }, saturation.extraKeys)
        assertEquals((2..5).map { SurfaceTintSettings.key(it, "wallpaper") }, tint.wallpaper?.extraKeys)
    }

    @Test
    fun edgeLightDirectionDoesNotGetAColorPicker() {
        assertNull(TintTarget.from(Setting("light-2-0", "sliderRow", "")))
    }

    private fun target(id: String) = requireNotNull(TintTarget.from(Setting(id, "sliderRow", "")))
}
