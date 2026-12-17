package com.kostubet.cpi.design

import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.ShadeGlassSettings

internal data class ProfileScope(val name: String, val keys: Set<String>) {
    val storageKey get() = "named_settings_$name"
    val legacyKey get() = "saved_preset_$name"

    companion object {
        val sections = mapOf(
            "icons" to "ICONS", "folders" to "FOLDERS", "widgets" to "PHOTO",
            "dock" to "DOCK", "banners" to "BANNERS", "live" to "LIVE",
            "volume" to "VOLUME", "lock" to "LOCKSCREEN", "glass" to "GLASS",
            "motion" to "MOTION", "camera" to "CAMERA_ZOOM", "shade" to "SHADE",
            "light" to "LIGHT", "performance" to "PERFORMANCE",
            "app-menu" to "APP_MENU", "drawer-folders" to "DRAWER_FOLDERS", "sidebar" to "SIDEBAR",
        )

        fun from(page: String, pages: Collection<Page>): ProfileScope {
            val portable = SettingsDefaults.portable().keys
            if (page == "presets") return ProfileScope("ALL", portable)
            val root = page.substringAfter('/')
            val name = sections.getValue(root)
            val keys = linkedSetOf<String>()
            fun material(style: String?, engine: String) {
                style?.let(keys::add)
                keys.add(engine)
                keys.add(GlassEngineSettings.softKey(engine))
            }
            val included = mutableSetOf(root, "$root-style", "$root-colors")
            if (root == "shade") {
                included.add("notifications")
                for (component in ShadeGlassSettings.Component.entries) {
                    keys.addAll(listOf(component.mode, component.radius, component.opacity, component.blurOpacity))
                }
            }
            for (p in pages) {
                if (p.id !in included) continue
                for (group in p.groups) for (row in group.rows) {
                    val binding = ModuleSettingBindings.get(row.id) ?: continue
                    keys.add(binding.prefKey)
                    when (binding) {
                        is PrefBinding.Bool -> keys.addAll(binding.extraKeys)
                        is PrefBinding.SliderInt -> {
                            keys.addAll(binding.extraKeys)
                            if (binding.prefKey.endsWith("_hue")) {
                                val prefix = binding.prefKey.removeSuffix("hue")
                                keys.addAll(listOf("saturation", "brightness", "transparency").map { prefix + it })
                            }
                        }
                        is PrefBinding.ThemeColorSlider -> {
                            keys.add(binding.lightKey)
                            binding.clearKey?.let(keys::add)
                        }
                        is PrefBinding.MaterialChoice -> {
                            material(binding.styleKey, binding.engineKey)
                            binding.extraTargets.forEach { (style, engine) -> material(style, engine) }
                        }
                        else -> Unit
                    }
                }
            }
            val local = keys.intersect(portable)
            check(local.isNotEmpty())
            return ProfileScope(name, local)
        }
    }
}
