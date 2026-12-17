package com.cosmod.launcherglass.ui

import android.os.Bundle
import com.cosmod.launcherglass.R

internal object SoftGlassSettings {
    const val SIDEBAR_PACKAGE = "com.coloros.smartsidebar"
    const val CONTROL_MIN_SDK = 36
    const val DEFAULT_BRIGHTNESS = 100
    val brightnessRange = 0..200

    enum class Material(val id: Int, val title: Int) {
        SOFT_LIGHT(0, R.string.soft_glass_material),
        FROSTED(1, R.string.community_glass_frosted),
        LIQUID(2, R.string.community_glass_liquid),
        NEW_ENGINE(3, R.string.glass_engine_new);

        val hasLens get() = this != FROSTED

        companion object {
            fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: SOFT_LIGHT
        }
    }

    enum class Surface(val prefix: String, val section: String, val shaderRole: Float) {
        CONTROL("shade_glass_control_soft_", "SHADE", 1f),
        SHADE("shade_glass_notifications_soft_", "SHADE", 0f),
        LOCK("lock_notifications_soft_", "LOCKSCREEN", 3f),
        SIDEBAR("sidebar_soft_", "SIDEBAR", 5f);

        val enabled = prefix + "enabled"
        val white = prefix + "keep_white"
        val tilt = prefix + "tilt"
        val material = prefix + "material"
        val brightness = prefix + "brightness"
        val releaseGlass = prefix + "release_035"
        val supportsMaterials get() = this != LOCK
        val panel get() = when (this) {
            CONTROL -> ShadeGlassSettings.Panel.CONTROL
            SHADE -> ShadeGlassSettings.Panel.NOTIFICATIONS
            else -> null
        }
        fun key(parameter: Parameter) = prefix + parameter.id
        fun material(id: Int) = if (supportsMaterials) Material.fromId(id) else Material.SOFT_LIGHT
        fun keys() = listOf(enabled, white, tilt) + Parameter.entries.map(::key) +
            listOf(material).filter { supportsMaterials } + panel?.let {
                val prefix = "${it.newEngine}_"
                GlassEngineSettings.integers.keys.filter { key -> key.startsWith(prefix) } +
                    listOf(brightness, releaseGlass, it.key(ShadeGlassSettings.Parameter.RADIUS),
                        it.key(ShadeGlassSettings.Parameter.DISPERSION_STRENGTH))
            }.orEmpty() + if (this == CONTROL) listOf(ShadeGlassSettings.CONTROL_TILE_BLUR_RADIUS) else emptyList()
    }

    enum class Parameter(val id: String, val title: Int, val range: IntRange = 0..300, val default: Int = 100) {
        STRENGTH("strength", R.string.soft_glass_strength, 0..100),
        BLUR("blur", R.string.soft_glass_blur),
        WIDTH("width", R.string.soft_glass_width),
        SHINE("shine", R.string.soft_glass_shine),
        REFRACTION("refraction", R.string.shade_glass_refraction),
        SATURATION("saturation", R.string.ui_saturation),
        EXPOSURE("exposure", R.string.soft_glass_exposure, -100..100, 0),
        DIMMING("dimming", R.string.soft_glass_dimming, -200..200, 0),
        WARMTH("warmth", R.string.soft_glass_warmth, -200..200, 0),
        CONTRAST("contrast", R.string.shade_glass_contrast, -150..150, 0),
        ANGLE("angle", R.string.soft_glass_direction, -180..180, 0),
        RESPONSE("response", R.string.soft_glass_response, 0..400);

        val lensOnly get() = when (this) {
            WIDTH, SHINE, REFRACTION, ANGLE, RESPONSE -> true
            else -> false
        }
    }

    private val keys = Surface.entries.flatMap { surface -> Parameter.entries.map { surface.key(it) to it } }.toMap()
    private val materials = Surface.entries.filter { it.supportsMaterials }.map { it.material }.toSet()
    private val shadeSurfaces = Surface.entries.filter { it.panel != null }
    private val brightnessKeys = shadeSurfaces.map { it.brightness }.toSet()
    val booleans = (Surface.entries.flatMap { listOf(it.enabled, it.white, it.tilt) } +
        shadeSurfaces.map { it.releaseGlass }).associateWith { false }
    val integers = keys.mapValues { it.value.default } + materials.associateWith { Material.SOFT_LIGHT.id } +
        brightnessKeys.associateWith { DEFAULT_BRIGHTNESS }
    fun range(key: String) = keys[key]?.range ?: when (key) {
        in materials -> 0..Material.entries.last().id
        in brightnessKeys -> brightnessRange
        else -> null
    }

    data class Profile(val values: List<Int>, val white: Boolean, val tilt: Boolean,
        val material: Material = Material.SOFT_LIGHT, val optics: GlassEngineSettings.Optics? = null,
        val dispersion: Int = 0, val tileBlurRadius: Int = ShadeGlassSettings.INHERIT_TILE_BLUR,
        val brightness: Int = DEFAULT_BRIGHTNESS, val releaseGlass: Boolean = false,
        val components: Map<ShadeGlassSettings.Component, Profile?> = emptyMap(),
        val componentOpacity: Int? = null,
    ) {
        fun forComponent(component: ShadeGlassSettings.Component?): Profile? =
            if (component != null && components.containsKey(component)) components[component] else this

        fun value(parameter: Parameter) = values[parameter.ordinal]
        operator fun get(parameter: Parameter) = value(parameter) / 100f

        fun usesReleaseGlass(role: Float) = releaseGlass && (role == 0f || role == 1f || role == 9f)

        fun forControlTile(): Profile = if (optics != null && tileBlurRadius >= 0 && tileBlurRadius != optics.radius) {
            copy(optics = optics.copy(radius = tileBlurRadius))
        } else this
    }

    fun read(bundle: Bundle, surface: Surface): Profile? {
        if (!bundle.getBoolean(SettingsProvider.KEY_ENABLED) || !bundle.getBoolean(surface.enabled) ||
            !bundle.getBoolean(FeatureSections.key(surface.section), true)) return null
        return profile(surface, bundle::getInt) { bundle.getBoolean(it) }
            .takeIf { it.value(Parameter.STRENGTH) > 0 }
    }

    fun profile(surface: Surface, read: (String, Int) -> Int, flag: (String) -> Boolean): Profile {
        val values = Parameter.entries.map { read(surface.key(it), it.default).coerceIn(it.range) }
        val material = surface.material(read(surface.material, Material.SOFT_LIGHT.id))
        val panel = surface.panel
        val optics = panel?.let {
            val optics = GlassEngineSettings.read(it.newEngine, read)
            if (material == Material.NEW_ENGINE) optics else {
                val radius = ShadeGlassSettings.Parameter.RADIUS
                optics.copy(radius = read(it.key(radius), radius.default).coerceIn(radius.range),
                    power = values[Parameter.REFRACTION.ordinal], edgeLight = values[Parameter.SHINE.ordinal])
            }
        }
        val dispersion = panel?.let {
            val parameter = ShadeGlassSettings.Parameter.DISPERSION_STRENGTH
            read(it.key(parameter), parameter.default).coerceIn(parameter.range)
        } ?: 0
        val tileBlur = if (surface == Surface.CONTROL) {
            val key = ShadeGlassSettings.CONTROL_TILE_BLUR_RADIUS
            read(key, ShadeGlassSettings.INHERIT_TILE_BLUR).coerceIn(ShadeGlassSettings.tileBlurRange)
        } else ShadeGlassSettings.INHERIT_TILE_BLUR
        val brightness = if (panel != null) {
            read(surface.brightness, DEFAULT_BRIGHTNESS).coerceIn(brightnessRange)
        } else DEFAULT_BRIGHTNESS
        val base = Profile(values, flag(surface.white), flag(surface.tilt), material, optics, dispersion, tileBlur,
            brightness, releaseGlass = panel != null && flag(surface.releaseGlass))
        if (panel == null || optics == null) return base
        // Build once per preference update. A null entry explicitly requests stock rendering.
        val overrides = mutableMapOf<ShadeGlassSettings.Component, Profile?>()
        for (component in panel.components) {
            when (read(component.mode, 0)) {
                2 -> overrides[component] = null
                1 -> {
                    val tile = component == ShadeGlassSettings.Component.ROUND ||
                        component == ShadeGlassSettings.Component.LARGE || component == ShadeGlassSettings.Component.OTHER_TILE
                    val radius = read(component.radius, -1).takeIf { it in 0..60 }
                        ?: if (tile && tileBlur >= 0) tileBlur else optics.radius
                    val blurOpacity = read(component.blurOpacity, -1).takeIf { it in 0..100 } ?: optics.blur.opacity
                    overrides[component] = base.copy(
                        optics = optics.copy(radius = radius, blur = optics.blur.copy(opacity = blurOpacity)),
                        componentOpacity = read(component.opacity, -1).takeIf { it in 0..100 },
                    )
                }
            }
        }
        return if (overrides.isEmpty()) base else base.copy(components = overrides)
    }
}
