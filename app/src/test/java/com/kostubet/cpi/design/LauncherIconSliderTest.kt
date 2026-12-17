package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.OpticalSettings
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LauncherIconSliderTest {
    @Test
    fun savedSizesRoundTripWithoutChangingLogoScale() {
        val slider = ModuleSettingBindings.get("icons-3-1") as PrefBinding.SliderInt
        assertEquals("launcher_icon_size", slider.prefKey)
        assertEquals(70, slider.min)
        assertEquals(150, slider.max)
        assertEquals(slider.min, OpticalSettings.minimum(slider.prefKey))
        assertEquals(slider.max, OpticalSettings.maximum(slider.prefKey))
        assertEquals(100, OpticalSettings.integers[slider.prefKey])
        assertEquals(emptyList<String>(), slider.extraKeys)
        for (percent in 70..150) {
            assertEquals(percent, slider.toPref(slider.fromPref(percent)))
        }
    }

    @Test
    fun bothCatalogsStartAtTheColorOsSize() {
        val slider = ModuleSettingBindings.get("icons-3-1") as PrefBinding.SliderInt
        for (suffix in listOf("", "_en")) {
            val path = "src/main/assets/preview$suffix.json"
            val pages = JSONArray(listOf(File(path), File("app/$path")).first { it.exists() }.readText())
            val rows = (0 until pages.length()).flatMap { page ->
                val sections = pages.getJSONObject(page).getJSONArray("sections")
                (0 until sections.length()).flatMap { section ->
                    val items = sections.getJSONObject(section).getJSONArray("items")
                    (0 until items.length()).map(items::getJSONObject)
                }
            }
            val row = rows.single { it.getString("id") == "icons-3-1" }
            assertEquals(100, slider.toPref(row.getDouble("value").toFloat()))
            assertEquals("100%", row.getString("end"))
        }
    }
}
