package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.EdgeSettings
import com.cosmod.launcherglass.ui.LockscreenSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsTransfer
import com.cosmod.launcherglass.ui.ShadeGlassSettings

internal object SurfaceControls {
    private val edge = listOf("enabled", "motion", "direction", "strength", "width", "softness", "spread")
    private val outline = listOf("dark_enabled", "dark_opacity", "dark_width_qdp", "dark_softness", "dark_overlap")
    private val optics = listOf("power", "lens_height", "backdrop_brightness")
    private val soft = listOf("refraction", "dimming", "warmth")

    fun bind(rows: MutableMap<String, PrefBinding>) {
        val defaults = SettingsDefaults.portable()
        fun add(key: String) {
            rows["restore-$key"] = when {
                key in setOf("icon_appearance", "blur_color_depth_stage", "sidebar_soft_material", "coloros_feature_background") ->
                    PrefBinding.ChoiceInt(key)
                defaults[key] is Boolean -> PrefBinding.Bool(key)
                else -> slider(key)
            }
        }
        fun fields(prefix: String, names: List<String>) = names.forEach { add(prefix + it) }

        listOf("icon_appearance", "edge_light_enabled",
            "coloros_feature_background", "blur_color_depth_stage", "sidebar_soft_material",
            "lock_widgets_corner", "shade_glass_disable_backdrop_zoom").forEach(::add)
        for (index in 1 until EdgeSettings.count) {
            if (LockscreenSettings.Surface.entries.any { it.edgeSurface == index }) continue
            for (field in edge + outline) add(EdgeSettings.key(index, field))
        }
        for (surface in LockscreenSettings.Surface.entries) {
            fields(surface.key(""), listOf("width", "distortion", "dispersion"))
            fields(surface.key("new_engine_"), optics + listOf("blur_opacity", "soft_width"))
            fields("surface_${surface.edgeSurface}_tint_", listOf("enabled", "wallpaper", "opacity", "lightness"))
        }
        for (prefix in listOf("lock_notifications_soft_", "sidebar_soft_")) {
            fields(prefix, soft + listOf("saturation", "exposure", "contrast"))
        }
        for (panel in listOf("control", "notifications")) {
            fields("shade_glass_${panel}_soft_", soft + "release_035")
            fields("shade_glass_${panel}_kyant_engine_", optics + "blur_radius")
            val page = if (panel == "control") "shade" else "notifications"
            val first = if (panel == "control") ShadeGlassSettings.Component.LARGE else ShadeGlassSettings.Component.COMPACT
            for (field in listOf("radius", "opacity", "blur_opacity")) {
                rows["$page-component-$field"] = component(first, field)
            }
        }
        fields("shade_glass_control_", listOf("soft_keep_white", "background_radius", "background_blur_opacity",
            "background_brightness", "tile_blur_radius", "tile_hue", "tile_saturation", "tile_brightness",
            "tile_tint_opacity"))
        for (scope in listOf("app_menu", "drawer_folders")) {
            fields("glass_engine_${scope}_", listOf("blur_opacity", "soft_width"))
        }
    }

    fun component(component: ShadeGlassSettings.Component, field: String) = slider(when (field) {
        "radius" -> component.radius
        "opacity" -> component.opacity
        "blur_opacity" -> component.blurOpacity
        else -> error("Unknown component field $field")
    })

    private fun slider(key: String): PrefBinding.SliderInt {
        val range = SettingsTransfer.range(key)
        val suffix = when {
            key.endsWith("_angle") || key.endsWith("_direction") || key.endsWith("_hue") -> "°"
            key.endsWith("_radius") -> " dp"
            else -> "%"
        }
        return PrefBinding.SliderInt(key, range.first.toInt(), range.last.toInt(), suffix,
            negativeLabelRu = if (range.first == -1L) "Наследовать" else null,
            negativeLabelEn = if (range.first == -1L) "Inherit" else null)
    }
}
