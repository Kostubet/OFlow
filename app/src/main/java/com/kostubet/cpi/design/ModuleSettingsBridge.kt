package com.kostubet.cpi.design

import com.cosmod.launcherglass.util.GlyphShadow
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cosmod.launcherglass.camera.CameraZoomSettings
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.ui.EdgeSettings
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.FlexibleGridSettings
import com.cosmod.launcherglass.ui.FolderSettingsKeys
import com.cosmod.launcherglass.ui.GlassDispersionSettings
import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.GlobalGlassSettings
import com.cosmod.launcherglass.ui.LockscreenSettings
import com.cosmod.launcherglass.ui.OpenFolderSettings
import com.cosmod.launcherglass.ui.OpticalSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings
import com.cosmod.launcherglass.ui.SurfaceTintSettings
import com.cosmod.launcherglass.ui.UiLanguage
import com.cosmod.launcherglass.ui.WidgetSettings
import com.cosmod.launcherglass.ui.WinterEffects
import com.cosmod.launcherglass.util.Ba31kAnimationSettings
import com.cosmod.launcherglass.util.IconPalette
import com.cosmod.launcherglass.util.LauncherGridIconScale
import kotlin.math.roundToInt

internal sealed interface PrefBinding {
    val prefKey: String
    val notifyHooks: Boolean get() = true

    data class Bool(
        override val prefKey: String,
        val extraKeys: List<String> = emptyList(),
        val alsoEnableOnTrue: List<String> = emptyList(),
        override val notifyHooks: Boolean = true,
    ) : PrefBinding

    data class IntAsBool(
        override val prefKey: String,
        val trueValue: Int = 1,
        val falseValue: Int = 0,
        val alsoEnableOnTrue: List<String> = emptyList(),
        override val notifyHooks: Boolean = true,
    ) : PrefBinding

    data class BoolAsChoice(
        override val prefKey: String,
        val falseIndices: Set<Int> = setOf(2),
        val trueDefaultIndex: Int = 1,
        val falseDefaultIndex: Int = 2,
        override val notifyHooks: Boolean = true,
    ) : PrefBinding

    data class ChoiceInt(
        override val prefKey: String,
        val mapOut: (Int) -> Int = { it },
        val mapIn: (Int) -> Int = { it },
        override val notifyHooks: Boolean = true,
    ) : PrefBinding

    data class MaterialChoice(
        val styleKey: String?,
        val engineKey: String,
        val frostedValue: Int = 0,
        val liquidValue: Int = 1,
        val hasNewEngine: Boolean = true,
        val extraTargets: List<Pair<String?, String>> = emptyList(),
        override val notifyHooks: Boolean = true,
    ) : PrefBinding {
        override val prefKey: String get() = styleKey ?: engineKey
    }

    data class SliderInt(
        override val prefKey: String,
        val min: Int = 0,
        val max: Int = 100,
        val suffix: String = "%",
        val inverse: Boolean = false,
        val extraKeys: List<String> = emptyList(),
        val negativeLabelRu: String? = null,
        val negativeLabelEn: String? = null,
        override val notifyHooks: Boolean = true,
    ) : PrefBinding {
        fun fromPref(raw: Int): Float {
            val clamped = raw.coerceIn(min, max)
            val span = (max - min).coerceAtLeast(1)
            val ratio = (clamped - min).toFloat() / span.toFloat()
            val uiRatio = if (inverse) 1f - ratio else ratio
            return (uiRatio * 100f).coerceIn(0f, 100f)
        }

        fun toPref(uiValue: Float): Int {
            val ratio = (uiValue / 100f).coerceIn(0f, 1f)
            val mapped = if (inverse) 1f - ratio else ratio
            return (min + mapped * (max - min)).roundToInt().coerceIn(min, max)
        }

        fun format(uiValue: Float, isEn: Boolean = false): String {
            val real = toPref(uiValue)
            if (prefKey in EdgeSettings.darkWidthKeys) return "${real / 4f} dp"
            if (real < 0 && negativeLabelRu != null) {
                return if (isEn) (negativeLabelEn ?: "System") else negativeLabelRu
            }
            return if (suffix.isEmpty()) real.toString() else "$real$suffix"
        }
    }

    data class ThemeColorSlider(
        val lightKey: String,
        val darkKey: String,
        val clearKey: String? = null,
        val min: Int = 0,
        val max: Int = 100,
        val suffix: String = "%",
        val inverse: Boolean = false,
        override val notifyHooks: Boolean = true,
    ) : PrefBinding {
        override val prefKey: String get() = darkKey

        fun fromPref(raw: Int): Float {
            val clamped = raw.coerceIn(min, max)
            val span = (max - min).coerceAtLeast(1)
            val ratio = (clamped - min).toFloat() / span.toFloat()
            val uiRatio = if (inverse) 1f - ratio else ratio
            return (uiRatio * 100f).coerceIn(0f, 100f)
        }

        fun toPref(uiValue: Float): Int {
            val ratio = (uiValue / 100f).coerceIn(0f, 1f)
            val mapped = if (inverse) 1f - ratio else ratio
            return (min + mapped * (max - min)).roundToInt().coerceIn(min, max)
        }

        fun format(uiValue: Float): String {
            val real = toPref(uiValue)
            return if (suffix.isEmpty()) real.toString() else "$real$suffix"
        }
    }

    data class ShadeComponentMode(
        val panel: ShadeGlassSettings.Panel,
    ) : PrefBinding {
        override val prefKey: String get() = panel.components.first().mode
    }
}

internal object ModuleSettingBindings {
    private val bindings: Map<String, PrefBinding> by lazy { buildMap() }

    fun get(rowId: String): PrefBinding? = bindings[rowId]

    internal fun allRowIds(): Set<String> = bindings.keys

    internal val controlComponents = listOf(
        ShadeGlassSettings.Component.LARGE,
        ShadeGlassSettings.Component.ROUND,
        ShadeGlassSettings.Component.OTHER_TILE,
        ShadeGlassSettings.Component.MEDIA,
        ShadeGlassSettings.Component.BRIGHTNESS,
        ShadeGlassSettings.Component.VOLUME,
    )

    internal val notificationComponents = listOf(
        ShadeGlassSettings.Component.COMPACT,
        ShadeGlassSettings.Component.EXPANDED,
        ShadeGlassSettings.Component.GROUP,
        ShadeGlassSettings.Component.ACTION,
        ShadeGlassSettings.Component.CLEAR,
    )

    private fun buildMap(): Map<String, PrefBinding> {
        val m = HashMap<String, PrefBinding>(512)
        fun bool(
            rowId: String,
            key: String,
            extra: List<String> = emptyList(),
            alsoEnableOnTrue: List<String> = emptyList(),
            notify: Boolean = true,
        ) {
            m[rowId] = PrefBinding.Bool(key, extra, alsoEnableOnTrue, notify)
        }
        fun intBool(
            rowId: String,
            key: String,
            trueValue: Int = 1,
            falseValue: Int = 0,
            alsoEnableOnTrue: List<String> = emptyList(),
            notify: Boolean = true,
        ) {
            m[rowId] = PrefBinding.IntAsBool(key, trueValue, falseValue, alsoEnableOnTrue, notify)
        }
        fun choice(
            rowId: String,
            key: String,
            mapOut: (Int) -> Int = { it },
            mapIn: (Int) -> Int = { it },
            notify: Boolean = true,
        ) {
            m[rowId] = PrefBinding.ChoiceInt(key, mapOut, mapIn, notify)
        }
        fun material(
            rowId: String,
            styleKey: String?,
            engineKey: String,
            frostedValue: Int = 0,
            liquidValue: Int = 1,
            hasNewEngine: Boolean = true,
            extraTargets: List<Pair<String?, String>> = emptyList(),
        ) {
            m[rowId] = PrefBinding.MaterialChoice(styleKey, engineKey, frostedValue, liquidValue, hasNewEngine, extraTargets)
        }
        fun slider(
            rowId: String,
            key: String,
            min: Int = 0,
            max: Int = 100,
            suffix: String = "%",
            inverse: Boolean = false,
            extra: List<String> = emptyList(),
            negativeLabelRu: String? = null,
            negativeLabelEn: String? = null,
            notify: Boolean = true,
        ) {
            m[rowId] = PrefBinding.SliderInt(key, min, max, suffix, inverse, extra, negativeLabelRu, negativeLabelEn, notify)
        }

        // DesktopAppearance choice mappings:
        // UI choices: [По умолчанию(0) | Тёмный(1) | Прозрачный(2) | Монотонный(3)]
        // Real Mode:  MANUAL(0), STOCK(1), DARK(2), CLEAR(3), TINTED(4)
        val appearanceModeOut: (Int) -> Int = { ui ->
            when (ui) {
                1 -> DesktopAppearance.Mode.DARK.ordinal
                2 -> DesktopAppearance.Mode.CLEAR.ordinal
                3 -> DesktopAppearance.Mode.TINTED.ordinal
                else -> DesktopAppearance.Mode.MANUAL.ordinal
            }
        }
        val appearanceModeIn: (Int) -> Int = { raw ->
            when (raw) {
                DesktopAppearance.Mode.DARK.ordinal -> 1
                DesktopAppearance.Mode.CLEAR.ordinal -> 2
                DesktopAppearance.Mode.TINTED.ordinal -> 3
                else -> 0
            }
        }
        // UI choices: [Авто(0) | Тёмное(1) | Светлое(2)]
        // Real Theme: AUTO(0), LIGHT(1), DARK(2)
        val appearanceThemeOut: (Int) -> Int = { ui ->
            when (ui) {
                1 -> DesktopAppearance.Theme.DARK.ordinal
                2 -> DesktopAppearance.Theme.LIGHT.ordinal
                else -> DesktopAppearance.Theme.AUTO.ordinal
            }
        }
        val appearanceThemeIn: (Int) -> Int = { raw ->
            when (raw) {
                DesktopAppearance.Theme.DARK.ordinal -> 1
                DesktopAppearance.Theme.LIGHT.ordinal -> 2
                else -> 0
            }
        }

        // About & Settings (global)
        bool("about-3-0", SettingsProvider.KEY_ENABLED)
        bool("settings-3-1", "coloros_ui_effects", notify = false)
        bool("settings-3-2", WinterEffects.SNOW, notify = false)
        bool("settings-3-3", WinterEffects.MELODY, notify = false)
        choice("appearance-theme", "ui_theme", notify = false)
        bool("settings-5-0", SettingsProvider.KEY_BOOT_RESTART)
        bool("settings-5-1", SettingsProvider.KEY_DEVELOPER_MODE)
        bool("settings-ui_boot_restart_toast", SettingsProvider.KEY_BOOT_RESTART_TOAST)
        bool("settings-ui_gpu_effects", SettingsProvider.KEY_GPU_EFFECTS)
        bool("settings-ui_color_depth", SettingsProvider.KEY_COLOR_DEPTH_ENABLED)
        slider("settings-ui_color_depth_bits", SettingsProvider.KEY_COLOR_DEPTH_BITS, 8, 24, " bit")
        bool("settings-ui_disable_edge_optimization", SettingsProvider.KEY_DISABLE_EDGE_OPTIMIZATION)
        bool("settings-ui_optimize_mini_icons", SettingsProvider.KEY_OPTIMIZE_MINI_ICONS)

        // Section master switches (coupled with feature enable flags whose defaults are false)
        bool("icons-ui_section_enabled", FeatureSections.key("ICONS"))
        bool("folders-ui_section_enabled", SettingsProvider.KEY_FOLDER_BLUR_ENABLED, extra = listOf(FeatureSections.key("FOLDERS")))
        bool("widgets-ui_section_enabled", FeatureSections.key("PHOTO"))
        bool("dock-ui_section_enabled", FeatureSections.key("DOCK"))
        bool("banners-3-0", "banner_glass_enabled", extra = listOf(FeatureSections.key("BANNERS")))
        bool("live-3-0", "island_glass_enabled", extra = listOf(FeatureSections.key("LIVE")))
        bool("volume-3-0", FeatureSections.key("VOLUME"))
        bool("lock-3-0", FeatureSections.key("LOCKSCREEN"))
        bool("glass-ui_section_enabled", GlobalGlassSettings.ENABLED)
        bool("app-menu-ui_section_enabled", FeatureSections.key("APP_MENU"))
        bool("drawer-folders-ui_section_enabled", FeatureSections.key("DRAWER_FOLDERS"))

        // Flexible Grid (flex-grid)
        bool("flex-grid-flexible_grid_animate", FlexibleGridSettings.ANIMATE)
        bool("flex-grid-flexible_grid_split_sliders", FlexibleGridSettings.SPLIT_SLIDERS)
        bool("flex-grid-flexible_grid_blur", FlexibleGridSettings.BLUR)
        bool("flex-grid-flexible_grid_resize", FlexibleGridSettings.RESIZE)
        bool("flex-grid-flexible_grid_haptics", FlexibleGridSettings.HAPTICS)
        slider("flex-grid-flexible_grid_blur_strength", FlexibleGridSettings.BLUR_STRENGTH, 0, 100, "%")
        choice("flex-grid-flexible_grid_player_layout", FlexibleGridSettings.PLAYER_LAYOUT)
        bool("flex-grid-flexible_grid_player_seek", FlexibleGridSettings.PLAYER_SEEK)

        // Icons
        bool("icons-colors-shadow", GlyphShadow.ENABLED)
        slider("icons-colors-shadow-color", GlyphShadow.HUE, 0, 360, "°")
        slider("icons-colors-shadow-opacity", GlyphShadow.OPACITY)
        slider("icons-colors-shadow-blur", GlyphShadow.BLUR, 0, 15)
        slider("icons-colors-shadow-x", GlyphShadow.X, -15, 15)
        slider("icons-colors-shadow-y", GlyphShadow.Y, -15, 15)
        bool("icons-style-volume", SettingsProvider.KEY_VOLUME_ENABLED)
        bool("icons-3-0", SettingsProvider.KEY_BLUR_ENABLED, alsoEnableOnTrue = listOf(FeatureSections.key("ICONS")))
        bool("icons-3-2", SettingsProvider.KEY_DESIGN_ENABLED)
        slider("icons-logo-size", "icon_logo_size", 50, 150, "%")
        slider("icons-3-1", "launcher_icon_size",
            LauncherGridIconScale.MIN_PERCENT, LauncherGridIconScale.MAX_PERCENT, "%")
        bool("icons-ui_drawer_blur", SettingsProvider.KEY_DRAWER_BLUR_ENABLED)
        slider("icons-ui_icon_rounding", SettingsProvider.KEY_ICON_ROUNDING, -1, 50, "%", negativeLabelRu = "Системное", negativeLabelEn = "System")
        choice("icons-Режим оформления", DesktopAppearance.MODE, appearanceModeOut, appearanceModeIn)
        choice("icons-Стекло", DesktopAppearance.THEME, appearanceThemeOut, appearanceThemeIn)
        slider("icons-colors-4-0", SettingsProvider.KEY_BLUR_SATURATION, 0, 200, "%")
        slider("icons-colors-4-1", SettingsProvider.KEY_BLUR_LIGHTENING, 0, 100, "%")
        intBool("icons-colors-ui_background_color", SettingsProvider.KEY_COLOR_MODE, trueValue = 1, falseValue = 0)
        bool("icons-colors-ui_coloring_wallpaper", IconPalette.FOLLOW_WALLPAPER)
        slider("icons-colors-ui_plate_opacity", SettingsProvider.KEY_BG_OPACITY, 0, 100, "%")
        m["icons-colors-ui_tint_transparency"] = PrefBinding.ThemeColorSlider(
            lightKey = SettingsProvider.KEY_LIGHT_SATURATION,
            darkKey = SettingsProvider.KEY_DARK_SATURATION,
            min = 0,
            max = 100,
            suffix = "%",
        )
        m["icons-colors-ui_tint_lightness"] = PrefBinding.ThemeColorSlider(
            lightKey = SettingsProvider.KEY_LIGHT_BRIGHTNESS,
            darkKey = SettingsProvider.KEY_DARK_BRIGHTNESS,
            clearKey = SettingsProvider.KEY_CLEAR_BRIGHTNESS,
            min = 0,
            max = 100,
            suffix = "%",
        )
        m["icons-colors-ui_hue"] = PrefBinding.ThemeColorSlider(
            lightKey = SettingsProvider.KEY_LIGHT_HUE,
            darkKey = SettingsProvider.KEY_DARK_HUE,
            min = 0,
            max = 360,
            suffix = "°",
        )
        bool("icons-colors-ui_logo_colors", "icon_logo_tint")
        slider("icons-colors-Насыщенность значка", "icon_logo_saturation", 0, 100, "%")
        slider("icons-colors-Оттенок значка", "icon_logo_hue", 0, 360, "°")
        slider("icons-colors-Яркость значка", "icon_logo_brightness", 0, 100, "%")
        material("icons-style-3-0", SettingsProvider.KEY_BLUR_STYLE, GlassEngineSettings.ICONS)
        slider("icons-style-3-1", SettingsProvider.KEY_BLUR_RADIUS, 0, 50, " dp")
        slider("icons-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.ICONS), 0, 100, "%", inverse = true)
        slider("icons-style-ui_glass_dispersion", GlassDispersionSettings.ICONS, 0, 100, "%")
        slider("icons-style-ui_glass_glow", SettingsProvider.KEY_GRADIENT_OPACITY, 0, 100, "%")
        slider("icons-style-ui_liquid_distortion", SettingsProvider.KEY_LIQUID_DISTORTION, 0, 300, "%")
        slider("icons-style-ui_liquid_width", SettingsProvider.KEY_LIQUID_WIDTH, 0, 100, "%")

        // Folders
        bool("folders-3-0", FolderSettingsKeys.OWN, alsoEnableOnTrue = listOf(FeatureSections.key("FOLDERS"), SettingsProvider.KEY_FOLDER_BLUR_ENABLED))
        bool("folders-3-1", SettingsProvider.KEY_FOLDER_ICONS_BLUR_ENABLED, alsoEnableOnTrue = listOf(SettingsProvider.KEY_BLUR_LOCATIONS_ENABLED))
        bool("folders-ui_large_folder_glass", "large_folder_glass_own")
        bool("folders-ui_folder_centered", OpenFolderSettings.CENTERED)
        slider("folders-workspace-blur", OpenFolderSettings.WORKSPACE_BLUR)
        choice("folders-ui_open_folder_material", OpenFolderSettings.MATERIAL)
        material("folders-open-style", OpenFolderSettings.STYLE, GlassEngineSettings.OPEN_FOLDER)
        slider("folders-open-blur", OpenFolderSettings.BLUR, 0, OpticalSettings.maximum(OpenFolderSettings.BLUR), " dp")
        slider("folders-open-blur-opacity", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.OPEN_FOLDER))
        slider("folders-open-opacity", OpenFolderSettings.OPACITY)
        slider("folders-open-width", OpenFolderSettings.WIDTH)
        slider("folders-open-distortion", OpenFolderSettings.DISTORTION, 0, OpticalSettings.maximum(OpenFolderSettings.DISTORTION))
        slider("folders-open-dispersion", OpenFolderSettings.DISPERSION)
        slider("folders-ui_folder_rounding", SettingsProvider.KEY_FOLDER_ROUNDING, -1, 50, "%", negativeLabelRu = "Системное", negativeLabelEn = "System")
        slider("folders-colors-4-0", FolderSettingsKeys.key(SettingsProvider.KEY_BLUR_SATURATION), 0, 200, "%")
        slider("folders-colors-4-1", FolderSettingsKeys.key(SettingsProvider.KEY_BLUR_LIGHTENING), 0, 100, "%")
        bool("folders-colors-ui_background_color", SurfaceTintSettings.key(1, "enabled"))
        bool("folders-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(1, "wallpaper"))
        slider("folders-colors-ui_plate_opacity", FolderSettingsKeys.key(SettingsProvider.KEY_BG_OPACITY), 0, 100, "%")
        slider("folders-colors-ui_tint_transparency", SurfaceTintSettings.key(1, "opacity"), 0, 100, "%")
        slider("folders-colors-ui_tint_lightness", SurfaceTintSettings.key(1, "lightness"), -100, 100, "%")
        slider("folders-colors-ui_hue", SurfaceTintSettings.key(1, "hue"), 0, 360, "°")
        material("folders-style-3-0", FolderSettingsKeys.key(SettingsProvider.KEY_BLUR_STYLE), GlassEngineSettings.FOLDERS)
        slider("folders-style-3-1", FolderSettingsKeys.key(SettingsProvider.KEY_BLUR_RADIUS), 0, 50, " dp")
        slider("folders-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.FOLDERS), 0, 100, "%", inverse = true)
        slider("folders-style-ui_glass_dispersion", GlassDispersionSettings.FOLDERS, 0, 100, "%")
        slider("folders-style-ui_glass_glow", GlassEngineSettings.key(GlassEngineSettings.FOLDERS, GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%")
        slider("folders-style-ui_liquid_distortion", FolderSettingsKeys.key(SettingsProvider.KEY_LIQUID_DISTORTION), 0, 300, "%")
        slider("folders-style-ui_liquid_width", FolderSettingsKeys.key(SettingsProvider.KEY_LIQUID_WIDTH), 0, 100, "%")

        // Widgets
        choice("widgets-3-0", WidgetSettings.SCOPE)
        bool("widgets-ui_widget_glass", SettingsProvider.KEY_PHOTO_WIDGET_BLUR, alsoEnableOnTrue = listOf(FeatureSections.key("PHOTO")))
        choice("widgets-Режим оформления", DesktopAppearance.MODE, appearanceModeOut, appearanceModeIn)
        choice("widgets-Стекло", DesktopAppearance.THEME, appearanceThemeOut, appearanceThemeIn)
        slider("widgets-colors-4-0", WidgetSettings.TINT_SATURATION, 0, 100, "%")
        slider("widgets-colors-4-1", GlassEngineSettings.key(GlassEngineSettings.WIDGETS, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%")
        bool("widgets-colors-ui_background_color", SurfaceTintSettings.key(2, "enabled"))
        bool("widgets-colors-plate_wallpaper", SurfaceTintSettings.key(2, "wallpaper"))
        slider("widgets-colors-plate_hue", SurfaceTintSettings.key(2, "hue"), 0, 360, "°")
        slider("widgets-colors-plate_opacity", SurfaceTintSettings.key(2, "opacity"), 0, 100, "%")
        bool("widgets-colors-content_tint", SettingsProvider.KEY_PHOTO_WIDGET_TINT)
        bool("widgets-colors-ui_coloring_wallpaper", WidgetSettings.WALLPAPER_TINT)
        slider("widgets-colors-ui_plate_opacity", "photo_widget_tint_brightness", 0, 100, "%")
        slider("widgets-colors-ui_tint_transparency", WidgetSettings.TINT_TRANSPARENCY, 0, 100, "%")
        slider("widgets-colors-ui_tint_lightness", WidgetSettings.LIGHTNESS, -100, 100, "%")
        slider("widgets-colors-ui_hue", WidgetSettings.HUE, 0, 360, "°")
        bool("widgets-colors-ui_logo_colors", "widget_logo_tint")
        bool("widgets-colors-elements_follow_tint", "widget_elements_follow_background")
        slider("widgets-colors-Насыщенность значка", "widget_logo_saturation", 0, 100, "%")
        slider("widgets-colors-Оттенок значка", "widget_logo_hue", 0, 360, "°")
        slider("widgets-colors-Яркость значка", "widget_logo_brightness", 0, 100, "%")
        material("widgets-style-3-0", SettingsProvider.KEY_PHOTO_WIDGET_MATERIAL, GlassEngineSettings.WIDGETS)
        slider("widgets-style-3-1", WidgetSettings.RADIUS, 0, 50, " dp")
        slider("widgets-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.WIDGETS), 0, 100, "%", inverse = true)
        slider("widgets-style-ui_glass_dispersion", GlassDispersionSettings.PHOTOS, 0, 100, "%")
        slider("widgets-style-ui_glass_opacity", SettingsProvider.KEY_PHOTO_WIDGET_OPACITY, 0, 100, "%")
        slider("widgets-style-ui_glass_glow", SettingsProvider.KEY_PHOTO_WIDGET_GLOW, 0, 100, "%")
        slider("widgets-style-ui_liquid_distortion", SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_DISTORTION, 0, 300, "%")
        slider("widgets-style-ui_glass_corner", SettingsProvider.KEY_PHOTO_WIDGET_CORNER, 0, 50, "%")
        slider("widgets-style-ui_liquid_width", SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_WIDTH, 0, 100, "%")

        // Dock
        intBool("dock-3-0", SettingsProvider.KEY_DOCK_STYLE, trueValue = 2, falseValue = 0, alsoEnableOnTrue = listOf(FeatureSections.key("DOCK")))
        slider("dock-3-1", "dock_width_percent", 55, 160, "%")
        slider("dock-3-2", SettingsProvider.KEY_DOCK_CORNER, 0, 50, "%")
        bool("dock-Не скрывать индикатор", "indicator_keep_visible")
        slider("dock-ui_dock_height", "dock_height_percent", 55, 160, "%")
        slider("dock-ui_dock_backdrop_darkness", "dock_backdrop_darkness", 0, 100, "%")
        slider("dock-ui_dock_inset", SettingsProvider.KEY_DOCK_INSET, 0, 32, " dp")
        material("dock-Стиль индикатора", "indicator_glass_style", GlassEngineSettings.INDICATOR, frostedValue = 1, liquidValue = 2)
        slider("dock-colors-4-1", GlassEngineSettings.key(GlassEngineSettings.DOCK, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%")
        bool("dock-colors-ui_background_color", SurfaceTintSettings.key(3, "enabled"))
        bool("dock-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(3, "wallpaper"))
        slider("dock-colors-ui_plate_opacity", SurfaceTintSettings.key(3, "opacity"), 0, 100, "%")
        slider("dock-colors-ui_tint_transparency", SurfaceTintSettings.key(3, "saturation"), 0, 100, "%")
        slider("dock-colors-ui_tint_lightness", SurfaceTintSettings.key(3, "lightness"), -100, 100, "%")
        slider("dock-colors-ui_hue", SurfaceTintSettings.key(3, "hue"), 0, 360, "°")
        slider("dock-colors-ui_dock_backdrop_saturation", "dock_backdrop_saturation", 0, 200, "%")
        material("dock-style-3-0", SettingsProvider.KEY_DOCK_STYLE, GlassEngineSettings.DOCK, frostedValue = 1, liquidValue = 2)
        slider("dock-style-3-1", SettingsProvider.KEY_DOCK_BLUR, 0, 40, " dp")
        slider("dock-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.DOCK), 0, 100, "%", inverse = true)
        slider("dock-style-ui_glass_dispersion", GlassDispersionSettings.DOCK, 0, 100, "%")
        slider("dock-style-ui_glass_opacity", SettingsProvider.KEY_DOCK_OPACITY, 0, 100, "%")
        slider("dock-style-ui_glass_glow", GlassEngineSettings.key(GlassEngineSettings.DOCK, GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%")
        slider("dock-style-ui_liquid_distortion", SettingsProvider.KEY_DOCK_LIQUID_DISTORTION, 0, 300, "%")
        slider("dock-style-ui_liquid_width", SettingsProvider.KEY_DOCK_LIQUID_WIDTH, 0, 100, "%")

        // Banners
        slider("banners-colors-4-0", "banner_plate_saturation", 0, 100, "%")
        slider("banners-colors-4-1", "banner_plate_brightness", 0, 100, "%")
        bool("banners-colors-ui_background_color", "banner_plate_enabled")
        bool("banners-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(4, "wallpaper"))
        slider("banners-colors-ui_plate_opacity", "banner_plate_opacity", 0, 100, "%")
        slider("banners-colors-ui_tint_transparency", "banner_top_darkness", 0, 100, "%")
        slider("banners-colors-ui_tint_lightness", "banner_plate_lightness", -100, 100, "%")
        slider("banners-colors-ui_hue", "banner_plate_hue", 0, 360, "°")
        material("banners-style-3-0", "banner_glass_style", GlassEngineSettings.BANNERS)
        slider("banners-style-3-1", "banner_glass_blur", 0, 50, " dp")
        slider("banners-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.BANNERS), 0, 100, "%", inverse = true)
        slider("banners-style-ui_glass_dispersion", GlassDispersionSettings.BANNERS, 0, 100, "%")
        slider("banners-style-ui_glass_opacity", "banner_glass_opacity", 0, 100, "%")
        slider("banners-style-ui_glass_glow", "banner_plate_bottom_fade", 0, 100, "%")
        slider("banners-style-ui_liquid_distortion", "banner_glass_distortion", 0, 300, "%")
        slider("banners-style-ui_glass_corner", "banner_glass_corner", 0, 50, "%")
        slider("banners-style-ui_liquid_width", "banner_glass_width", 0, 100, "%")

        // Live Alerts
        slider("live-colors-4-0", SurfaceTintSettings.key(5, "saturation"), 0, 100, "%")
        slider("live-colors-4-1", GlassEngineSettings.key(GlassEngineSettings.LIVE, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%")
        bool("live-colors-ui_background_color", SurfaceTintSettings.key(5, "enabled"))
        bool("live-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(5, "wallpaper"))
        slider("live-colors-ui_plate_opacity", SurfaceTintSettings.key(5, "opacity"), 0, 100, "%")
        slider("live-colors-ui_tint_transparency", SurfaceTintSettings.key(5, "brightness"), 0, 100, "%")
        slider("live-colors-ui_tint_lightness", SurfaceTintSettings.key(5, "lightness"), -100, 100, "%")
        slider("live-colors-ui_hue", SurfaceTintSettings.key(5, "hue"), 0, 360, "°")
        material("live-style-3-0", "island_glass_style", GlassEngineSettings.LIVE)
        slider("live-style-3-1", "island_glass_blur", 0, 50, " dp")
        slider("live-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.LIVE), 0, 100, "%", inverse = true)
        slider("live-style-ui_glass_dispersion", GlassDispersionSettings.ALERTS, 0, 100, "%")
        slider("live-style-ui_glass_opacity", "island_glass_opacity", 0, 100, "%")
        slider("live-style-ui_glass_glow", "island_glass_mix", 0, 100, "%")
        slider("live-style-ui_liquid_distortion", "island_glass_distortion", 0, 300, "%")
        slider("live-style-ui_glass_corner", "island_glass_corner", 0, 50, "%")
        slider("live-style-ui_liquid_width", "island_glass_width", 0, 100, "%")

        // Volume
        bool("volume-ui_volume_glass", "volume_glass_enabled", alsoEnableOnTrue = listOf(FeatureSections.key("VOLUME")))
        slider("volume-colors-4-0", SurfaceTintSettings.key(13, "saturation"), 0, 100, "%")
        slider("volume-colors-4-1", "volume_glass_brightness", -100, 100, "%")
        bool("volume-colors-ui_background_color", SurfaceTintSettings.key(13, "enabled"))
        bool("volume-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(13, "wallpaper"))
        slider("volume-colors-ui_plate_opacity", SurfaceTintSettings.key(13, "opacity"), 0, 100, "%")
        slider("volume-colors-ui_tint_transparency", SurfaceTintSettings.key(13, "brightness"), 0, 100, "%")
        slider("volume-colors-ui_tint_lightness", SurfaceTintSettings.key(13, "lightness"), -100, 100, "%")
        slider("volume-colors-ui_hue", SurfaceTintSettings.key(13, "hue"), 0, 360, "°")
        material("volume-style-3-0", "volume_glass_style", GlassEngineSettings.VOLUME)
        slider("volume-style-3-1", "volume_glass_blur", 0, 32, " dp")
        slider("volume-style-3-2", GlassEngineSettings.blurOpacityKey(GlassEngineSettings.VOLUME), 0, 100, "%", inverse = true)
        slider("volume-style-ui_glass_dispersion", "volume_glass_dispersion", 0, 100, "%")
        slider("volume-style-ui_glass_opacity", "volume_glass_opacity", 0, 100, "%")
        slider("volume-style-ui_glass_glow", "volume_glass_height", 60, 160, "%")
        slider("volume-style-ui_liquid_distortion", "volume_glass_distortion", 0, 300, "%")
        slider("volume-style-ui_glass_corner", GlassEngineSettings.key(GlassEngineSettings.VOLUME, GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%")
        slider("volume-style-ui_liquid_width", "volume_glass_width", 0, 100, "%")

        // Global glass
        // Global glass: UI [Frosted(0), Liquid(1), NewEngine(2), SoftLight(3)] <-> Pref [0, 1, 3, 2]
        val globalMatOut: (Int) -> Int = { ui ->
            when (ui) {
                0 -> 0
                1 -> 1
                2 -> 3
                else -> 2
            }
        }
        val globalMatIn: (Int) -> Int = { raw ->
            when (raw) {
                0 -> 0
                1 -> 1
                3 -> 2
                else -> 3
            }
        }
        choice("glass-3-1", GlobalGlassSettings.STYLE, globalMatOut, globalMatIn)
        slider("glass-soft_glass_width", GlobalGlassSettings.SOFT_WIDTH, 0, OpticalSettings.maximum(GlobalGlassSettings.SOFT_WIDTH), "%")
        slider("glass-colors-4-0", SettingsProvider.KEY_BLUR_SATURATION, 0, 200, "%")
        slider("glass-colors-4-1", SettingsProvider.KEY_BLUR_LIGHTENING, 0, 100, "%")
        bool("glass-colors-ui_background_color", SurfaceTintSettings.key(1, "enabled"), extra = (2..5).map { SurfaceTintSettings.key(it, "enabled") })
        bool("glass-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(1, "wallpaper"), extra = (2..5).map { SurfaceTintSettings.key(it, "wallpaper") })
        slider("glass-colors-ui_plate_opacity", GlobalGlassSettings.OPACITY, 0, 100, "%")
        slider("glass-colors-ui_tint_transparency", SurfaceTintSettings.key(1, "opacity"), 0, 100, "%", extra = (2..5).map { SurfaceTintSettings.key(it, "opacity") })
        slider("glass-colors-ui_tint_lightness", SurfaceTintSettings.key(1, "lightness"), -100, 100, "%", extra = (2..5).map { SurfaceTintSettings.key(it, "lightness") })
        slider("glass-colors-ui_hue", SurfaceTintSettings.key(1, "hue"), 0, 360, "°", extra = (2..5).map { SurfaceTintSettings.key(it, "hue") })
        slider("glass-style-3-1", GlobalGlassSettings.BLUR, 0, OpticalSettings.maximum(GlobalGlassSettings.BLUR), " dp")
        slider("glass-style-3-2", GlobalGlassSettings.BLUR_OPACITY, 0, 100, "%", inverse = true)
        slider("glass-style-ui_glass_dispersion", GlobalGlassSettings.DISPERSION, 0, 100, "%")
        slider("glass-style-ui_glass_glow", GlobalGlassSettings.LENS_HEIGHT, 0, OpticalSettings.maximum(GlobalGlassSettings.LENS_HEIGHT), "%")
        slider("glass-style-ui_liquid_distortion", GlobalGlassSettings.DISTORTION, 0, OpticalSettings.maximum(GlobalGlassSettings.DISTORTION), "%")
        slider("glass-style-ui_liquid_width", GlobalGlassSettings.WIDTH, 0, OpticalSettings.maximum(GlobalGlassSettings.WIDTH), "%")

        // Shade (Control Center) & Notifications shade
        // UI choices for shade-3-1 / notifications-3-1: [Frosted(0) | Liquid Glass(1) | NewEngine(2) | Мягкий свет(3)]
        // SoftGlassSettings.Material ids: SOFT_LIGHT=0, FROSTED=1, LIQUID=2, NEW_ENGINE=3
        val shadeMatOut: (Int) -> Int = { ui ->
            when (ui) {
                0 -> SoftGlassSettings.Material.FROSTED.id
                1 -> SoftGlassSettings.Material.LIQUID.id
                2 -> SoftGlassSettings.Material.NEW_ENGINE.id
                else -> SoftGlassSettings.Material.SOFT_LIGHT.id
            }
        }
        val shadeMatIn: (Int) -> Int = { raw ->
            when (raw) {
                SoftGlassSettings.Material.FROSTED.id -> 0
                SoftGlassSettings.Material.LIQUID.id -> 1
                SoftGlassSettings.Material.NEW_ENGINE.id -> 2
                else -> 3
            }
        }

        fun bindShadePanel(prefix: String, surface: SoftGlassSettings.Surface, panel: ShadeGlassSettings.Panel) {
            bool("$prefix-3-0", surface.enabled, extra = listOf(panel.enabled), alsoEnableOnTrue = listOf(FeatureSections.key("SHADE")))
            choice("$prefix-3-1", surface.material, shadeMatOut, shadeMatIn)
            slider("$prefix-5-1", surface.key(SoftGlassSettings.Parameter.BLUR), 0, SoftGlassSettings.Parameter.BLUR.range.last, "%")
            slider("$prefix-5-0", surface.key(SoftGlassSettings.Parameter.STRENGTH), 0, SoftGlassSettings.Parameter.STRENGTH.range.last, "%")
            slider("$prefix-soft_glass_width", surface.key(SoftGlassSettings.Parameter.WIDTH), 0, SoftGlassSettings.Parameter.WIDTH.range.last, "%")
            m["$prefix-shade_glass_mode"] = PrefBinding.ShadeComponentMode(panel)
            bool("$prefix-shade_glass_120fps", panel.highRefresh)
            intBool("$prefix-shade_glass_auto_theme", panel.key(ShadeGlassSettings.Parameter.AUTO_THEME), 1, 0)
            slider("$prefix-shade_glass_outer_shadow", panel.key(ShadeGlassSettings.Parameter.OUTER_SHADOW), 0, 100, "%")
            slider("$prefix-shade_glass_reflection", panel.key(ShadeGlassSettings.Parameter.REFLECTION), 0, 100, "%")
            slider("$prefix-shade_glass_inner_shadow", panel.key(ShadeGlassSettings.Parameter.INNER_SHADOW), 0, 100, "%")
            slider("$prefix-shade_glass_depth", panel.key(ShadeGlassSettings.Parameter.DEPTH), 0, 100, "%")
            slider("$prefix-shade_glass_dispersion_strength", panel.key(ShadeGlassSettings.Parameter.DISPERSION_STRENGTH), 0, 100, "%")
            slider("$prefix-shade_glass_edge", panel.key(ShadeGlassSettings.Parameter.EDGE), 0, 100, "%")
            slider("$prefix-shade_glass_contrast", surface.key(SoftGlassSettings.Parameter.CONTRAST), SoftGlassSettings.Parameter.CONTRAST.range.first, SoftGlassSettings.Parameter.CONTRAST.range.last, "%")
            slider("$prefix-shade_glass_saturation", surface.key(SoftGlassSettings.Parameter.SATURATION), 0, SoftGlassSettings.Parameter.SATURATION.range.last, "%")
            slider("$prefix-shade_glass_opacity", panel.key(ShadeGlassSettings.Parameter.OPACITY), 0, 100, "%")
            slider("$prefix-shade_glass_blur_opacity", GlassEngineSettings.blurOpacityKey(panel.newEngine), 0, 100, "%", inverse = true)
            slider("$prefix-shade_glass_radius", panel.key(ShadeGlassSettings.Parameter.RADIUS), 0, ShadeGlassSettings.Parameter.RADIUS.range.last, " dp")
            slider("$prefix-shade_glass_corner", panel.key(ShadeGlassSettings.Parameter.CORNER), 0, ShadeGlassSettings.Parameter.CORNER.range.last, " dp")
            slider("$prefix-shade_glass_strength", panel.key(ShadeGlassSettings.Parameter.STRENGTH), 0, 100, "%")
            slider("$prefix-shade_glass_brightness", surface.brightness, SoftGlassSettings.brightnessRange.first, SoftGlassSettings.brightnessRange.last, "%")
        }

        bindShadePanel("shade", SoftGlassSettings.Surface.CONTROL, ShadeGlassSettings.Panel.CONTROL)
        bool("shade-7-0", ShadeGlassSettings.CONTROL_BACKGROUND, alsoEnableOnTrue = listOf(FeatureSections.key("SHADE")))
        slider("shade-7-1", ShadeGlassSettings.CONTROL_BACKGROUND_DARKNESS, 0, 100, "%")
        intBool("shade-shade_glass_native_tile_blur", ShadeGlassSettings.CONTROL_NATIVE_TILE_BLUR, trueValue = 100, falseValue = 0)
        bindShadePanel("notifications", SoftGlassSettings.Surface.SHADE, ShadeGlassSettings.Panel.NOTIFICATIONS)

        // Smart Sidebar
        val sidebar = SoftGlassSettings.Surface.SIDEBAR
        bool("sidebar-2-0", sidebar.enabled, alsoEnableOnTrue = listOf(FeatureSections.key("SIDEBAR")))
        slider("sidebar-2-2", sidebar.key(SoftGlassSettings.Parameter.BLUR), 0, SoftGlassSettings.Parameter.BLUR.range.last, "%")
        slider("sidebar-2-1", sidebar.key(SoftGlassSettings.Parameter.STRENGTH), 0, SoftGlassSettings.Parameter.STRENGTH.range.last, "%")
        slider("sidebar-soft_glass_width", sidebar.key(SoftGlassSettings.Parameter.WIDTH), 0, SoftGlassSettings.Parameter.WIDTH.range.last, "%")

        // Lockscreen
        val lockSoft = SoftGlassSettings.Surface.LOCK
        bool("lock-3-1", lockSoft.enabled, alsoEnableOnTrue = listOf(FeatureSections.key("LOCKSCREEN")))
        bool("lock-lock_unlock_animation", LockscreenSettings.UNLOCK_ENABLED)
        bool("lock-lock_aod_blur", LockscreenSettings.AOD_BLUR_ENABLED)
        bool("lock-lock_glass_clear_bouncer", LockscreenSettings.CLEAR_BOUNCER_BLUR)
        slider("lock-soft_glass_blur", lockSoft.key(SoftGlassSettings.Parameter.BLUR), 0, SoftGlassSettings.Parameter.BLUR.range.last, "%")
        slider("lock-soft_glass_strength", lockSoft.key(SoftGlassSettings.Parameter.STRENGTH), 0, SoftGlassSettings.Parameter.STRENGTH.range.last, "%")
        slider("lock-soft_glass_width", lockSoft.key(SoftGlassSettings.Parameter.WIDTH), 0, SoftGlassSettings.Parameter.WIDTH.range.last, "%")

        val lockNamed = listOf(
            "Цифры часов" to LockscreenSettings.Surface.CLOCK,
            "Уведомления на экране блокировки" to LockscreenSettings.Surface.NOTIFICATIONS,
            "Капсула счётчика уведомлений" to LockscreenSettings.Surface.CAPSULE,
            "Кнопки ввода PIN" to LockscreenSettings.Surface.PIN,
            "Нижние ярлыки" to LockscreenSettings.Surface.SHORTCUTS,
            "Виджеты экрана блокировки" to LockscreenSettings.Surface.WIDGETS,
        )
        lockNamed.forEach { (ruName, surface) ->
            bool("lock-Стекло · $ruName", surface.key("enabled"), alsoEnableOnTrue = listOf(FeatureSections.key("LOCKSCREEN")))
            slider("lock-Непрозрачность · $ruName", surface.key("opacity"), 0, 100, "%")
            val satKey = if (surface.adjustableSaturation) surface.key("saturation") else SurfaceTintSettings.key(surface.edgeSurface, "saturation")
            val satMax = if (surface.adjustableSaturation) OpticalSettings.maximum(satKey) else 100
            slider("lock-colors-Насыщенность · $ruName", satKey, 0, satMax, "%")
            slider("lock-colors-Цвет · $ruName", SurfaceTintSettings.key(surface.edgeSurface, "hue"), 0, 360, "°")
            material("lock-style-Материал · $ruName", surface.key("style"), surface.key("new_engine"))
            slider("lock-style-Размытие · $ruName", surface.key("blur"), 0, 50, " dp")
        }
        val allLockSurfaces = LockscreenSettings.Surface.entries
        val primaryLock = LockscreenSettings.Surface.NOTIFICATIONS
        val otherLock = allLockSurfaces.filterNot { it == primaryLock }
        slider("lock-colors-4-0", primaryLock.key("saturation"), 0, 150, "%", extra = listOf(LockscreenSettings.Surface.CAPSULE.key("saturation")))
        slider("lock-colors-4-1", GlassEngineSettings.key(primaryLock.key("new_engine"), GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%",
            extra = otherLock.map { GlassEngineSettings.key(it.key("new_engine"), GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS) })
        bool("lock-colors-ui_background_color", SurfaceTintSettings.key(primaryLock.edgeSurface, "enabled"),
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "enabled") })
        bool("lock-colors-ui_coloring_wallpaper", SurfaceTintSettings.key(primaryLock.edgeSurface, "wallpaper"),
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "wallpaper") })
        slider("lock-colors-ui_plate_opacity", SurfaceTintSettings.key(primaryLock.edgeSurface, "opacity"), 0, 100, "%",
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "opacity") })
        slider("lock-colors-ui_tint_transparency", SurfaceTintSettings.key(primaryLock.edgeSurface, "brightness"), 0, 100, "%",
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "brightness") })
        slider("lock-colors-ui_tint_lightness", SurfaceTintSettings.key(primaryLock.edgeSurface, "lightness"), -100, 100, "%",
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "lightness") })
        slider("lock-colors-ui_hue", SurfaceTintSettings.key(primaryLock.edgeSurface, "hue"), 0, 360, "°",
            extra = otherLock.map { SurfaceTintSettings.key(it.edgeSurface, "hue") })
        material("lock-style-3-0", primaryLock.key("style"), primaryLock.key("new_engine"),
            extraTargets = otherLock.map { it.key("style") to it.key("new_engine") })
        slider("lock-style-3-1", primaryLock.key("blur"), 0, 50, " dp", extra = otherLock.map { it.key("blur") })
        slider("lock-style-3-2", GlassEngineSettings.blurOpacityKey(primaryLock.key("new_engine")), 0, 100, "%", inverse = true,
            extra = otherLock.map { GlassEngineSettings.blurOpacityKey(it.key("new_engine")) })
        slider("lock-style-ui_glass_dispersion", primaryLock.key("dispersion"), 0, 100, "%", extra = otherLock.map { it.key("dispersion") })
        slider("lock-style-ui_glass_opacity", primaryLock.key("opacity"), 0, 100, "%", extra = otherLock.map { it.key("opacity") })
        slider("lock-style-ui_glass_glow", GlassEngineSettings.key(primaryLock.key("new_engine"), GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%",
            extra = otherLock.map { GlassEngineSettings.key(it.key("new_engine"), GlassEngineSettings.Parameter.LENS_HEIGHT) })
        slider("lock-style-ui_liquid_distortion", primaryLock.key("distortion"), 0, 300, "%", extra = otherLock.map { it.key("distortion") })
        slider("lock-style-ui_glass_corner", primaryLock.key("corner"), -1, 50, "%",
            negativeLabelRu = "Системное", negativeLabelEn = "System")
        slider("lock-style-ui_liquid_width", primaryLock.key("width"), 0, 100, "%", extra = otherLock.map { it.key("width") })

        // Each surface owns its lighting and outline.
        slider("light-2-0", EdgeSettings.key(0, "direction"), 0, 360, "°")
        slider("light-2-1", EdgeSettings.key(0, "softness"), 0, 100, "%")
        slider("light-2-2", EdgeSettings.key(0, "spread"), 0, EdgeSettings.MAX_SPREAD, "%")
        bool("light-ui_dark_contour_strength", EdgeSettings.key(0, "dark_enabled"))
        bool("light-ui_logo_outline", SettingsProvider.KEY_GLYPH_STROKE)
        bool("light-edge_strength", EdgeSettings.key(0, "enabled"))
        slider("light-ui_logo_outline_opacity", SettingsProvider.KEY_GLYPH_STROKE_OPACITY, 0, 100, "%")
        slider("light-ui_logo_outline_width", SettingsProvider.KEY_GLYPH_STROKE_WIDTH, 0, 100, "%")
        slider("light-ui_logo_outline_brightness", SettingsProvider.KEY_GLYPH_STROKE_BRIGHTNESS, 0, 100, "%")


        bool("banners-banner_glass_motion", "banner_glass_motion")
        choice("banners-banner_motion_style", "banner_motion_style")
        bool("banners-banner_motion_soft", "banner_motion_soft")
        slider("banners-banner_open_speed", "banner_open_speed", 50, 180, "%")
        slider("banners-banner_close_speed", "banner_close_speed", 50, 180, "%")
        slider("banners-banner_motion_blur", "banner_motion_blur", 0, 24, " dp")
        slider("banners-style-banner_shadow_strength", "banner_shadow_strength")
        slider("banners-style-banner_shadow_size", "banner_shadow_size", 0, 24, " dp")
        slider("lock-lock_unlock_speed", "lock_unlock_speed", 70, 130, "%")
        slider("lock-lock_unlock_smoothness", "lock_unlock_smoothness")
        slider("lock-lock_unlock_travel", "lock_unlock_travel", 0, 150, "%")
        slider("lock-lock_unlock_impulse", "lock_unlock_impulse")
        slider("lock-lock_unlock_blur", "lock_unlock_blur", 0, 20, " dp")
        slider("lock-lock_aod_blur_radius", "lock_aod_blur_radius", 0, 36, " dp")
        bool("lock-colors-lock_widgets_wallpaper_tint", "lock_widgets_wallpaper_tint")
        slider("lock-colors-lock_widgets_tint_saturation", "lock_widgets_tint_saturation")
        slider("lock-colors-lock_widgets_tint_transparency", "lock_widgets_tint_transparency")
        choice("widgets-style-photo_widget_style", "photo_widget_style")
        slider("widgets-style-photo_widget_shade", "photo_widget_shade")
        slider("widgets-style-photo_widget_fade_height", "photo_widget_fade_height")
        slider("widgets-style-photo_widget_fade_smoothness", "photo_widget_fade_smoothness")
        material("folders-large_folder_glass_style", "large_folder_glass_style", GlassEngineSettings.LARGE_FOLDERS)
        slider("folders-large_folder_glass_opacity", "large_folder_glass_opacity")
        slider("folders-large_folder_glass_width", "large_folder_glass_width")
        slider("folders-large_folder_glass_strength", "large_folder_glass_strength", 0, 300, "%")
        slider("folders-glass_engine_large_folders_blur_radius", "glass_engine_large_folders_blur_radius", 0, 60, " dp")
        slider("folders-glass_engine_large_folders_blur_opacity", "glass_engine_large_folders_blur_opacity")
        slider("dock-indicator_glass_blur", "indicator_glass_blur", 0, 50, " dp")
        slider("dock-glass_engine_indicator_blur_opacity", "glass_engine_indicator_blur_opacity")
        slider("dock-indicator_glass_opacity", "indicator_glass_opacity")
        slider("dock-indicator_glass_corner", "indicator_glass_corner", 0, 50, "%")
        slider("dock-indicator_glass_width", "indicator_glass_width")
        slider("dock-indicator_glass_distortion", "indicator_glass_distortion", 0, 300, "%")
        slider("dock-indicator_glass_dispersion", "indicator_glass_dispersion")
        bool("dock-colors-surface_12_tint_enabled", "surface_12_tint_enabled")
        bool("dock-colors-surface_12_tint_wallpaper", "surface_12_tint_wallpaper")
        slider("dock-colors-surface_12_tint_opacity", "surface_12_tint_opacity")
        slider("dock-colors-surface_12_tint_lightness", "surface_12_tint_lightness", -100, 100, "%")
        slider("dock-colors-surface_12_tint_hue", "surface_12_tint_hue", 0, 360, "°")
        bool("icons-colors-blur_tone_enabled", "blur_tone_enabled")
        slider("icons-colors-blur_vibrancy", "blur_vibrancy", 0, 200, "%")
        bool("folders-colors-folder_blur_tone_enabled", "folder_blur_tone_enabled")
        slider("folders-colors-folder_blur_vibrancy", "folder_blur_vibrancy", 0, 200, "%")
        bool("light-feature_section_light", FeatureSections.key("LIGHT"))
        bool("performance-feature_section_performance", FeatureSections.key("PERFORMANCE"))
        slider("light-edge_strength_value", EdgeSettings.key(0, "strength"))
        slider("light-edge_width", EdgeSettings.key(0, "width"))
        bool("light-edge_motion", EdgeSettings.key(0, "motion"))
        slider("light-edge_light_sensitivity", "edge_light_sensitivity")
        slider("light-edge_light_smoothing", "edge_light_smoothing")
        slider("light-edge_dark_opacity", EdgeSettings.key(0, "dark_opacity"))
        slider("light-edge_dark_width_qdp", EdgeSettings.key(0, "dark_width_qdp"), 1, 32, " dp")
        slider("light-edge_dark_softness", EdgeSettings.key(0, "dark_softness"))
        bool("light-edge_dark_overlap", EdgeSettings.key(0, "dark_overlap"))

        fun optics(page: String, scope: String, lens: Boolean = false, brightness: Boolean = false) {
            fun control(key: String) {
                val extra = if (scope == primaryLock.key("new_engine")) {
                    otherLock.map { key.replaceFirst(scope, it.key("new_engine")) }
                } else emptyList()
                slider("$page-$key", key, 0, OpticalSettings.maximum(key), extra = extra)
            }
            control(GlassEngineSettings.key(scope, GlassEngineSettings.Parameter.POWER))
            control(GlassEngineSettings.softWidthKey(scope))
            if (lens) control(GlassEngineSettings.key(scope, GlassEngineSettings.Parameter.LENS_HEIGHT))
            if (brightness) control(GlassEngineSettings.key(scope, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS))
        }
        optics("icons-style", GlassEngineSettings.ICONS, lens = true, brightness = true)
        optics("folders", GlassEngineSettings.OPEN_FOLDER, lens = true, brightness = true)
        optics("folders-style", GlassEngineSettings.FOLDERS, brightness = true)
        optics("folders-style", GlassEngineSettings.LARGE_FOLDERS, lens = true, brightness = true)
        optics("widgets-style", GlassEngineSettings.WIDGETS, lens = true)
        optics("dock-style", GlassEngineSettings.DOCK)
        optics("dock-style", GlassEngineSettings.INDICATOR, lens = true, brightness = true)
        optics("banners-style", GlassEngineSettings.BANNERS, lens = true, brightness = true)
        optics("live-style", GlassEngineSettings.LIVE, lens = true)
        optics("volume-style", GlassEngineSettings.VOLUME)
        optics("lock-style", primaryLock.key("new_engine"))

        // Performance
        choice("performance-2-0", "performance_profile")
        bool("performance-2-2", "performance_light_drawer")
        bool("performance-ui_transition_live_glass", "performance_live_transition_glass")
        bool("performance-ui_ltpo_idle", "performance_ltpo_idle")
        bool("performance-ui_165hz_pacing", "performance_high_refresh_pacing")

        // Motion (Ba31k iOS animations)
        bool("motion-2-0", Ba31kAnimationSettings.ENABLED, alsoEnableOnTrue = listOf(FeatureSections.key("MOTION")))
        bool("motion-2-1", Ba31kAnimationSettings.GENIE)
        bool("motion-app_tilt_close", Ba31kAnimationSettings.CLOSE)
        bool("motion-app_tilt_open", Ba31kAnimationSettings.OPEN)
        bool("motion-ui_genie_droplet", Ba31kAnimationSettings.DROPLET)
        bool("motion-ui_genie_trajectory", Ba31kAnimationSettings.TRAJECTORY)
        slider("motion-4-0", Ba31kAnimationSettings.STIFFNESS, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.STIFFNESS), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.STIFFNESS), "%")
        slider("motion-4-1", Ba31kAnimationSettings.DAMPING, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.DAMPING), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.DAMPING), "%")
        slider("motion-ui_ba31k_duration", Ba31kAnimationSettings.DURATION, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.DURATION), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.DURATION), "%")
        slider("motion-ui_ba31k_velocity", Ba31kAnimationSettings.INITIAL_VELOCITY, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.INITIAL_VELOCITY), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.INITIAL_VELOCITY), "%")
        slider("motion-ui_ba31k_speed", Ba31kAnimationSettings.SPEED, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.SPEED), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.SPEED), "%")
        slider("motion-ui_ba31k_bounce", Ba31kAnimationSettings.BOUNCE, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.BOUNCE), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.BOUNCE), "%")
        slider("motion-ui_ios_deformation_strength", Ba31kAnimationSettings.GENIE_STRENGTH, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.GENIE_STRENGTH), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.GENIE_STRENGTH), "%")
        for ((row, key) in listOf(
            "motion-ui_ios_deformation_speed" to Ba31kAnimationSettings.DEFORMATION_SPEED,
            "motion-ui_ios_tilt_speed" to Ba31kAnimationSettings.TILT_SPEED,
        )) {
            slider(row, key, Ba31kAnimationSettings.minimum(key), Ba31kAnimationSettings.maximum(key), "%")
        }
        slider("motion-ui_ios_tilt_strength", Ba31kAnimationSettings.TILT, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.TILT), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.TILT), "%")
        slider("motion-ui_ba31k_droplet_strength", Ba31kAnimationSettings.DROPLET_STRENGTH, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.DROPLET_STRENGTH), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.DROPLET_STRENGTH), "%")
        slider("motion-ui_genie_close_speed", Ba31kAnimationSettings.CLOSE_SPEED, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.CLOSE_SPEED), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.CLOSE_SPEED), "%")
        slider("motion-ui_genie_open_speed", Ba31kAnimationSettings.OPEN_SPEED, Ba31kAnimationSettings.minimum(Ba31kAnimationSettings.OPEN_SPEED), Ba31kAnimationSettings.maximum(Ba31kAnimationSettings.OPEN_SPEED), "%")

        // Camera Zoom
        bool("camera-photo-anim", CameraZoomSettings.PHOTO_ANIM)
        bool("camera-lens-crop", CameraZoomSettings.LENS_CROP)
        bool("camera-video-lens-smoothing", CameraZoomSettings.VIDEO_LENS_SMOOTHING)
        bool("camera-default-gallery", CameraZoomSettings.DEFAULT_GALLERY)
        for (knob in CameraZoomSettings.photoControls) {
            slider(knob.key.replace('_', '-'), knob.key, knob.range.first, knob.range.last, "%")
        }
        bool("camera-camera_zoom_collect", CameraZoomSettings.DIAGNOSTICS)

        // App Menu & Drawer Folders (4-choice material: Frosted, Liquid Glass, NewEngine, SoftLight)
        material("app-menu-ui_app_menu_material", "app_menu_glass_style", GlassEngineSettings.APP_MENU, hasNewEngine = true)
        m["app-menu-ui_app_menu_background_blur"] = PrefBinding.BoolAsChoice("app_menu_background_blur")
        slider("app-menu-ui_blur_radius", "app_menu_glass_blur", 0, OpticalSettings.maximum("app_menu_glass_blur"), " dp")
        slider("app-menu-ui_glass_opacity", "app_menu_glass_opacity", 0, 100, "%")
        slider("app-menu-ui_glass_dispersion", "app_menu_glass_dispersion", 0, 100, "%")
        slider("app-menu-ui_liquid_distortion", "app_menu_glass_distortion", 0, OpticalSettings.maximum("app_menu_glass_distortion"), "%")
        slider("app-menu-ui_liquid_width", "app_menu_glass_width", 0, 100, "%")
        slider("app-menu-optics-glass_corner", GlassEngineSettings.key(GlassEngineSettings.APP_MENU, GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%")
        slider("app-menu-ui_glass_corner", "app_menu_glass_corner", -1, 50, "%", negativeLabelRu = "Системное", negativeLabelEn = "System")
        slider("app-menu-ui_brightness", GlassEngineSettings.key(GlassEngineSettings.APP_MENU, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%")
        bool("app-menu-ui_coloring_wallpaper", "app_menu_glass_wallpaper")
        slider("app-menu-optics-saturation", GlassEngineSettings.key(GlassEngineSettings.APP_MENU, GlassEngineSettings.Parameter.POWER), 0, 250, "%")
        slider("app-menu-ui_saturation", "app_menu_glass_saturation", 0, 100, "%")
        slider("app-menu-ui_hue", "app_menu_glass_hue", 0, 360, "°")

        material("drawer-folders-ui_drawer_folders_material", "drawer_folders_glass_style", GlassEngineSettings.DRAWER_FOLDERS, hasNewEngine = true)
        slider("drawer-folders-ui_blur_radius", "drawer_folders_glass_blur", 0, OpticalSettings.maximum("drawer_folders_glass_blur"), " dp")
        slider("drawer-folders-ui_glass_opacity", "drawer_folders_glass_opacity", 0, 100, "%")
        slider("drawer-folders-ui_glass_dispersion", "drawer_folders_glass_dispersion", 0, 100, "%")
        slider("drawer-folders-ui_liquid_distortion", "drawer_folders_glass_distortion", 0, OpticalSettings.maximum("drawer_folders_glass_distortion"), "%")
        slider("drawer-folders-ui_liquid_width", "drawer_folders_glass_width", 0, 100, "%")
        slider("drawer-folders-optics-glass_corner", GlassEngineSettings.key(GlassEngineSettings.DRAWER_FOLDERS, GlassEngineSettings.Parameter.LENS_HEIGHT), 0, 200, "%")
        slider("drawer-folders-ui_glass_corner", "drawer_folders_glass_corner", -1, 50, "%", negativeLabelRu = "Системное", negativeLabelEn = "System")
        slider("drawer-folders-ui_brightness", GlassEngineSettings.key(GlassEngineSettings.DRAWER_FOLDERS, GlassEngineSettings.Parameter.BACKDROP_BRIGHTNESS), 0, 200, "%")
        bool("drawer-folders-ui_coloring_wallpaper", "drawer_folders_glass_wallpaper")
        slider("drawer-folders-optics-saturation", GlassEngineSettings.key(GlassEngineSettings.DRAWER_FOLDERS, GlassEngineSettings.Parameter.POWER), 0, 250, "%")
        slider("drawer-folders-ui_saturation", "drawer_folders_glass_saturation", 0, 100, "%")
        slider("drawer-folders-ui_hue", "drawer_folders_glass_hue", 0, 360, "°")

        SurfaceControls.bind(m)
        return m
    }
}

internal class Settings(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onLanguageChanged: (String) -> Unit = {},
) {
    private val uiPrefs = context.getSharedPreferences("oflow_ui_prefs", Context.MODE_PRIVATE)
    private val values = mutableStateMapOf<String, Any>()

    val iconPreview = IconPreviewState()
    var shadeComponentIndex by mutableIntStateOf(0)
        private set
    var notificationComponentIndex by mutableIntStateOf(0)
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cachedBundle = Bundle()
    private val keyRevisions = mutableStateMapOf<String, Int>()
    private val pendingIntWrites = LinkedHashMap<String, Int>()
    private var pendingNotifyHooks = false
    private val flushRunnable = Runnable { flushPendingCommits() }

    init {
        syncCachedBundleFromPrefs()
        val theme = runCatching { prefs.getInt("ui_theme", 0) }.getOrDefault(0).coerceIn(0, 2)
        val material = runCatching { prefs.getBoolean("coloros_ui_effects", true) }.getOrDefault(true)
        val snow = runCatching { prefs.getBoolean(WinterEffects.SNOW, true) }.getOrDefault(true)
        val melody = runCatching { prefs.getBoolean(WinterEffects.MELODY, true) }.getOrDefault(true)
        val layout = PreviewLayout.Refreshed.ordinal
        val featureStyle = if (uiPrefs.contains("features_style_v2")) {
            uiPrefs.getInt("features_style_v2", FeatureStyle.Favorites.ordinal)
                .coerceIn(FeatureStyle.entries.indices)
        } else {
            val legacy = uiPrefs.getInt("features_style", -1)
            if (legacy == 3) FeatureStyle.List.ordinal else FeatureStyle.Favorites.ordinal
        }
        val favorites = uiPrefs.getString("feature_favorites", null)
        val langIdx = if (UiLanguage.tag(context) == "en") 1 else 0

        values["appearance-theme"] = theme
        values["settings-3-1"] = material
        values["settings-3-2"] = snow
        values["settings-3-3"] = melody
        values["settings-3-5"] = langIdx
        values["appearance-layout"] = layout
        values["appearance-features-style"] = featureStyle
        values["feature-favorites"] = (favorites ?: "icons,glass,community")
            .split(',').filter(String::isNotBlank).distinct()
    }

    val theme get() = values["appearance-theme"] as Int
    val material get() = values["settings-3-1"] as Boolean
    val snow get() = values["settings-3-2"] as Boolean
    val melody get() = values["settings-3-3"] as Boolean
    val layout get() = PreviewLayout.Refreshed
    val featuresGlow get() = false
    val featureStyle get() = FeatureStyle.entries[(values["appearance-features-style"] as Int).coerceIn(FeatureStyle.entries.indices)]
    val isEn get() = (values["settings-3-5"] as? Int) == 1
    val sharedPrefs: SharedPreferences get() = prefs

    fun savedTintSwatches(): List<Int> = uiPrefs.getString("tint_swatches", "").orEmpty()
        .split(',').mapNotNull(String::toIntOrNull).take(8)

    fun saveTintSwatch(color: Int): List<Int> {
        val swatches = (listOf(color) + savedTintSwatches()).distinct().take(8)
        uiPrefs.edit().putString("tint_swatches", swatches.joinToString(",")).apply()
        return swatches
    }
    var revision by mutableIntStateOf(0)
        private set
    var profilesRevision by mutableIntStateOf(0)
        private set

    fun snapshotBundle(): Bundle = Bundle(cachedBundle)

    private fun syncCachedBundleFromPrefs() {
        cachedBundle.clear()
        prefs.all.forEach { (k, v) ->
            if (v != null) putInBundle(k, v)
        }
        pendingIntWrites.forEach { (k, v) -> cachedBundle.putInt(k, v) }
    }

    private fun putInBundle(key: String, value: Any) {
        when (value) {
            is Boolean -> cachedBundle.putBoolean(key, value)
            is Int -> cachedBundle.putInt(key, value)
            is Float -> cachedBundle.putFloat(key, value)
            is Long -> cachedBundle.putLong(key, value)
            is String -> cachedBundle.putString(key, value)
        }
    }

    private fun observeKey(key: String) {
        keyRevisions[key]
    }

    private fun touchKeyRevision(key: String) {
        keyRevisions[key] = (keyRevisions[key] ?: 0) + 1
    }

    private fun touchAllObservedKeys() {
        val keys = keyRevisions.keys.toList()
        for (k in keys) {
            keyRevisions[k] = (keyRevisions[k] ?: 0) + 1
        }
    }

    fun flushPendingCommits() {
        mainHandler.removeCallbacks(flushRunnable)
        if (pendingIntWrites.isEmpty()) {
            if (pendingNotifyHooks) {
                pendingNotifyHooks = false
                runCatching { context.contentResolver.notifyChange(SettingsProvider.CONTENT_URI, null) }
            }
            return
        }
        val editor = prefs.edit()
        pendingIntWrites.forEach { (k, v) ->
            editor.putInt(k, v)
            cachedBundle.putInt(k, v)
        }
        pendingIntWrites.clear()
        val shouldNotify = pendingNotifyHooks
        pendingNotifyHooks = false
        editor.apply()
        if (shouldNotify) {
            runCatching { context.contentResolver.notifyChange(SettingsProvider.CONTENT_URI, null) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    val favoriteIds get() = values["feature-favorites"] as List<String>

    var addedFavorite by mutableStateOf<String?>(null)
        private set

    fun toggleFavorite(id: String) {
        val added = id !in favoriteIds
        values["feature-favorites"] = if (added) favoriteIds + id else favoriteIds - id
        if (added) addedFavorite = id
        else if (addedFavorite == id) addedFavorite = null
        saveFavoriteOrder()
    }

    fun finishFavoriteEntrance(id: String) {
        if (addedFavorite == id) addedFavorite = null
    }

    fun moveFavorite(id: String, targetId: String): Boolean {
        val from = favoriteIds.indexOf(id)
        val to = favoriteIds.indexOf(targetId)
        if (from < 0 || to < 0 || from == to) return false
        values["feature-favorites"] = favoriteIds.toMutableList().apply {
            add(to, removeAt(from))
        }
        return true
    }

    fun saveFavoriteOrder() {
        uiPrefs.edit().putString("feature_favorites", favoriteIds.joinToString(",")).apply()
    }

    fun reloadFromPrefs() {
        flushPendingCommits()
        val preserved = setOf(
            "appearance-layout",
            "appearance-features-style",
            "feature-favorites",
            "settings-3-5",
        )
        val snapshot = preserved.associateWith { values[it] }
        values.clear()
        snapshot.forEach { (k, v) -> if (v != null) values[k] = v }
        values["appearance-theme"] = prefs.getInt("ui_theme", 0).coerceIn(0, 2)
        values["settings-3-1"] = prefs.getBoolean("coloros_ui_effects", true)
        values["settings-3-2"] = prefs.getBoolean(WinterEffects.SNOW, true)
        values["settings-3-3"] = prefs.getBoolean(WinterEffects.MELODY, true)
        syncCachedBundleFromPrefs()
        touchAllObservedKeys()
        profilesRevision++
        revision++
    }

    private fun bindingFor(row: Setting): PrefBinding? {
        val panel = when {
            row.id.startsWith("shade-component-") -> ShadeGlassSettings.Panel.CONTROL
            row.id.startsWith("notifications-component-") -> ShadeGlassSettings.Panel.NOTIFICATIONS
            else -> return ModuleSettingBindings.get(row.id)
        }
        return SurfaceControls.component(selectedShadeComponent(panel), row.id.substringAfter("-component-"))
    }

    fun formatSlider(row: Setting, uiValue: Float): String {
        return when (val binding = bindingFor(row)) {
            is PrefBinding.SliderInt -> binding.format(uiValue, isEn)
            is PrefBinding.ThemeColorSlider -> binding.format(uiValue)
            else -> row.valueLabel?.takeIf { uiValue == row.value } ?: "${uiValue.toInt()}%"
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> read(row: Setting, default: T, overrideBinding: PrefBinding? = null): T {
        when (row.id) {
            "shade-shade_glass_component" -> return (shadeComponentIndex as? T) ?: default
            "notifications-shade_glass_component" -> return (notificationComponentIndex as? T) ?: default
        }
        val binding = overrideBinding ?: bindingFor(row)
        if (binding == null) {
            return (values[row.id] as? T) ?: default
        }
        val loaded: Any = when (binding) {
            is PrefBinding.Bool -> {
                observeKey(binding.prefKey)
                readBool(binding.prefKey, (default as? Boolean) ?: false)
            }
            is PrefBinding.IntAsBool -> {
                observeKey(binding.prefKey)
                readInt(binding.prefKey, binding.falseValue) != binding.falseValue
            }
            is PrefBinding.BoolAsChoice -> {
                observeKey(binding.prefKey)
                val cached = values[row.id] as? Int
                val current = readBool(binding.prefKey, true)
                if (cached != null && ((cached in binding.falseIndices) == !current)) cached
                else if (current) binding.trueDefaultIndex else binding.falseDefaultIndex
            }
            is PrefBinding.ChoiceInt -> {
                observeKey(binding.prefKey)
                val panel = when (row.id) {
                    "shade-3-1" -> SoftGlassSettings.Surface.CONTROL
                    "notifications-3-1" -> SoftGlassSettings.Surface.SHADE
                    else -> null
                }
                if (panel != null) observeKey(panel.releaseGlass)
                if (panel != null && readBool(panel.releaseGlass, false)) 3
                else binding.mapIn(readInt(binding.prefKey, (default as? Int) ?: 0))
            }
            is PrefBinding.MaterialChoice -> {
                observeKey(GlassEngineSettings.softKey(binding.engineKey))
                observeKey(binding.engineKey)
                binding.styleKey?.let(::observeKey)
                readMaterialChoice(binding)
            }
            is PrefBinding.SliderInt -> {
                observeKey(binding.prefKey)
                binding.fromPref(readInt(binding.prefKey, binding.toPref((default as? Float) ?: 50f)))
            }
            is PrefBinding.ThemeColorSlider -> {
                val key = activeThemeKey(binding)
                observeKey(key)
                binding.fromPref(readInt(key, binding.toPref((default as? Float) ?: 50f)))
            }
            is PrefBinding.ShadeComponentMode -> {
                val comp = selectedShadeComponent(binding.panel)
                observeKey(comp.mode)
                when (readInt(comp.mode, 0)) {
                    2 -> 1 // Системный вид
                    1 -> 2 // Свои параметры
                    else -> 0 // Как у панели
                }
            }
        }
        return (loaded as? T) ?: default
    }

    fun write(row: Setting, value: Any, overrideBinding: PrefBinding? = null) {
        when (row.id) {
            "appearance-layout" -> {
                values[row.id] = value
                uiPrefs.edit().putInt("layout", (value as Int)).apply()
                return
            }
            "appearance-features-style" -> {
                values[row.id] = value
                uiPrefs.edit().putInt("features_style_v2", (value as Int)).apply()
                return
            }
            "settings-3-5" -> {
                values[row.id] = value
                val tag = if ((value as? Int) == 1) "en" else "ru"
                UiLanguage.choose(context, tag)
                onLanguageChanged(tag)
                return
            }
            "shade-shade_glass_component" -> {
                values[row.id] = value
                shadeComponentIndex = (value as? Int ?: 0).coerceIn(ModuleSettingBindings.controlComponents.indices)
                revision++
                return
            }
            "notifications-shade_glass_component" -> {
                values[row.id] = value
                notificationComponentIndex = (value as? Int ?: 0).coerceIn(ModuleSettingBindings.notificationComponents.indices)
                revision++
                return
            }
        }
        val binding = overrideBinding ?: bindingFor(row)
        if (binding == null) {
            values[row.id] = value
            return
        }

        val needsFolderAutoOwn = (row.id.startsWith("folders-colors-") || row.id.startsWith("folders-style-")) &&
            !binding.prefKey.startsWith(GlassEngineSettings.LARGE_FOLDERS) &&
            !readBool(FolderSettingsKeys.OWN, false)
        val needsManualCopy = binding.prefKey.let { k ->
            (DesktopAppearance.affectsManualSettings(k) || binding.let {
                when (it) {
                    is PrefBinding.Bool -> it.extraKeys.any(DesktopAppearance::affectsManualSettings) ||
                        it.alsoEnableOnTrue.any(DesktopAppearance::affectsManualSettings)
                    is PrefBinding.SliderInt -> it.extraKeys.any(DesktopAppearance::affectsManualSettings)
                    is PrefBinding.ThemeColorSlider -> DesktopAppearance.affectsManualSettings(activeThemeKey(it))
                    else -> false
                }
            }) && readInt(DesktopAppearance.MODE, 0) != DesktopAppearance.Mode.MANUAL.ordinal
        }

        if ((binding is PrefBinding.SliderInt || binding is PrefBinding.ThemeColorSlider) &&
            !needsFolderAutoOwn && !needsManualCopy
        ) {
            val f = value as? Float ?: return
            when (binding) {
                is PrefBinding.SliderInt -> {
                    val real = binding.toPref(f)
                    val sentinel = real xor 1
                    if (real == readInt(binding.prefKey, sentinel) &&
                        binding.extraKeys.all { readInt(it, sentinel) == real }
                    ) {
                        return
                    }
                    values[row.id] = value
                    pendingIntWrites[binding.prefKey] = real
                    cachedBundle.putInt(binding.prefKey, real)
                    touchKeyRevision(binding.prefKey)
                    binding.extraKeys.forEach {
                        pendingIntWrites[it] = real
                        cachedBundle.putInt(it, real)
                        touchKeyRevision(it)
                    }
                }
                is PrefBinding.ThemeColorSlider -> {
                    val real = binding.toPref(f)
                    val activeKey = activeThemeKey(binding)
                    val clearCheck = binding.clearKey?.takeIf { readInt(SettingsProvider.KEY_ICON_APPEARANCE, 1) == 0 }
                    val sentinel = real xor 1
                    if (real == readInt(activeKey, sentinel) &&
                        (clearCheck == null || real == readInt(clearCheck, sentinel))
                    ) {
                        return
                    }
                    values[row.id] = value
                    pendingIntWrites[activeKey] = real
                    cachedBundle.putInt(activeKey, real)
                    touchKeyRevision(activeKey)
                    if (clearCheck != null) {
                        pendingIntWrites[clearCheck] = real
                        cachedBundle.putInt(clearCheck, real)
                        touchKeyRevision(clearCheck)
                    }
                }
            }
            if (binding.notifyHooks) pendingNotifyHooks = true
            revision++
            mainHandler.removeCallbacks(flushRunnable)
            mainHandler.postDelayed(flushRunnable, 80L)
            return
        }

        flushPendingCommits()
        values[row.id] = value
        val editor = prefs.edit()
        val touchedKeys = mutableListOf(binding.prefKey)

        if (needsFolderAutoOwn) {
            copyFolderDefaultsIfMissing(editor, touchedKeys)
            editor.putBoolean(FolderSettingsKeys.OWN, true)
            cachedBundle.putBoolean(FolderSettingsKeys.OWN, true)
            editor.putBoolean(FeatureSections.key("FOLDERS"), true)
            cachedBundle.putBoolean(FeatureSections.key("FOLDERS"), true)
            editor.putBoolean(SettingsProvider.KEY_FOLDER_BLUR_ENABLED, true)
            cachedBundle.putBoolean(SettingsProvider.KEY_FOLDER_BLUR_ENABLED, true)
            touchedKeys.add(FolderSettingsKeys.OWN)
            touchedKeys.add(FeatureSections.key("FOLDERS"))
            touchedKeys.add(SettingsProvider.KEY_FOLDER_BLUR_ENABLED)
        }

        when (binding) {
            is PrefBinding.Bool -> {
                val b = value as? Boolean ?: return
                if (binding.prefKey == FolderSettingsKeys.OWN && b) {
                    copyFolderDefaultsIfMissing(editor, touchedKeys)
                }
                editor.putBoolean(binding.prefKey, b)
                cachedBundle.putBoolean(binding.prefKey, b)
                binding.extraKeys.forEach {
                    editor.putBoolean(it, b)
                    cachedBundle.putBoolean(it, b)
                    touchedKeys.add(it)
                }
                if (b) {
                    binding.alsoEnableOnTrue.forEach {
                        editor.putBoolean(it, true)
                        cachedBundle.putBoolean(it, true)
                        touchedKeys.add(it)
                    }
                }
            }
            is PrefBinding.IntAsBool -> {
                val b = value as? Boolean ?: return
                val v = if (b) binding.trueValue else binding.falseValue
                editor.putInt(binding.prefKey, v)
                cachedBundle.putInt(binding.prefKey, v)
                if (b) {
                    binding.alsoEnableOnTrue.forEach {
                        editor.putBoolean(it, true)
                        cachedBundle.putBoolean(it, true)
                        touchedKeys.add(it)
                    }
                }
            }
            is PrefBinding.BoolAsChoice -> {
                val idx = value as? Int ?: return
                val b = idx !in binding.falseIndices
                editor.putBoolean(binding.prefKey, b)
                cachedBundle.putBoolean(binding.prefKey, b)
            }
            is PrefBinding.ChoiceInt -> {
                val idx = value as? Int ?: return
                val v = binding.mapOut(idx)
                val panel = when (row.id) {
                    "shade-3-1" -> SoftGlassSettings.Surface.CONTROL
                    "notifications-3-1" -> SoftGlassSettings.Surface.SHADE
                    else -> null
                }
                if (panel != null && idx != 3) {
                    editor.putBoolean(panel.releaseGlass, false)
                    cachedBundle.putBoolean(panel.releaseGlass, false)
                    touchedKeys.add(panel.releaseGlass)
                }
                editor.putInt(binding.prefKey, v)
                cachedBundle.putInt(binding.prefKey, v)
            }
            is PrefBinding.MaterialChoice -> {
                val idx = value as? Int ?: return
                writeMaterialChoice(editor, binding, idx, touchedKeys)
            }
            is PrefBinding.SliderInt -> {
                val f = value as? Float ?: return
                val real = binding.toPref(f)
                editor.putInt(binding.prefKey, real)
                cachedBundle.putInt(binding.prefKey, real)
                binding.extraKeys.forEach {
                    editor.putInt(it, real)
                    cachedBundle.putInt(it, real)
                    touchedKeys.add(it)
                }
            }
            is PrefBinding.ThemeColorSlider -> {
                val f = value as? Float ?: return
                val real = binding.toPref(f)
                val activeKey = activeThemeKey(binding)
                editor.putInt(activeKey, real)
                cachedBundle.putInt(activeKey, real)
                touchedKeys.add(activeKey)
                if (binding.clearKey != null && readInt(SettingsProvider.KEY_ICON_APPEARANCE, 1) == 0) {
                    editor.putInt(binding.clearKey, real)
                    cachedBundle.putInt(binding.clearKey, real)
                    touchedKeys.add(binding.clearKey)
                }
            }
            is PrefBinding.ShadeComponentMode -> {
                val idx = value as? Int ?: return
                val comp = selectedShadeComponent(binding.panel)
                val modeVal = when (idx) {
                    1 -> 2 // Системный вид (disabled)
                    2 -> 1 // Свои параметры (custom)
                    else -> 0 // Как у панели (inherit)
                }
                editor.putInt(comp.mode, modeVal)
                cachedBundle.putInt(comp.mode, modeVal)
                touchedKeys.add(comp.mode)
            }
        }

        if (touchedKeys.any(DesktopAppearance::affectsManualSettings) &&
            readInt(DesktopAppearance.MODE, 0) != DesktopAppearance.Mode.MANUAL.ordinal
        ) {
            copyManualAppearanceBeforeEdit(editor, touchedKeys)
            editor.putInt(DesktopAppearance.MODE, DesktopAppearance.Mode.MANUAL.ordinal)
            cachedBundle.putInt(DesktopAppearance.MODE, DesktopAppearance.Mode.MANUAL.ordinal)
            touchedKeys.add(DesktopAppearance.MODE)
        }
        editor.apply()

        if (value == false && (binding.prefKey == CameraZoomSettings.DIAGNOSTICS || binding.prefKey == SettingsProvider.KEY_ENABLED)) {
            CameraZoomSettings.clearRatios(context)
        }
        if (binding.prefKey == DesktopAppearance.MODE ||
            binding.prefKey == SettingsProvider.KEY_ICON_APPEARANCE ||
            touchedKeys.size > 6
        ) {
            touchAllObservedKeys()
        } else {
            touchedKeys.forEach(::touchKeyRevision)
        }
        revision++
        if (binding.notifyHooks) {
            runCatching { context.contentResolver.notifyChange(SettingsProvider.CONTENT_URI, null) }
        }
    }

    private fun selectedShadeComponent(panel: ShadeGlassSettings.Panel): ShadeGlassSettings.Component {
        return if (panel == ShadeGlassSettings.Panel.CONTROL) {
            ModuleSettingBindings.controlComponents[shadeComponentIndex.coerceIn(ModuleSettingBindings.controlComponents.indices)]
        } else {
            ModuleSettingBindings.notificationComponents[notificationComponentIndex.coerceIn(ModuleSettingBindings.notificationComponents.indices)]
        }
    }

    private fun activeThemeKey(binding: PrefBinding.ThemeColorSlider): String {
        val systemDark = IconPalette.isSystemDark(context.applicationContext)
        return if (systemDark) binding.darkKey else binding.lightKey
    }

    private fun readMaterialChoice(binding: PrefBinding.MaterialChoice): Int {
        val soft = readBool(GlassEngineSettings.softKey(binding.engineKey), false)
        val kyant = readBool(binding.engineKey, false)
        val style = binding.styleKey?.let { readInt(it, binding.liquidValue) } ?: binding.liquidValue
        val indicator = binding.engineKey == GlassEngineSettings.INDICATOR
        if (indicator && style == 0) return 0
        return (if (indicator) 1 else 0) + if (binding.hasNewEngine) {
            when {
                binding.styleKey != null && style == binding.frostedValue -> 0
                soft -> 3
                kyant -> 2
                else -> 1
            }
        } else {
            when {
                binding.styleKey != null && style == binding.frostedValue -> 0
                soft -> 2
                else -> 1
            }
        }
    }

    private fun writeMaterialChoice(
        editor: SharedPreferences.Editor,
        binding: PrefBinding.MaterialChoice,
        idx: Int,
        touchedKeys: MutableList<String>,
    ) {
        val targets = listOf(binding.styleKey to binding.engineKey) + binding.extraTargets
        val indicator = binding.engineKey == GlassEngineSettings.INDICATOR
        val index = if (indicator) idx - 1 else idx
        val isFrosted = index == 0
        val isNewEngine = binding.hasNewEngine && index == 2
        val isSoft = if (binding.hasNewEngine) index == 3 else index == 2
        targets.forEach { (styleKey, engineKey) ->
            if (styleKey != null) {
                val styleVal = when {
                    indicator && index < 0 -> 0
                    isFrosted -> binding.frostedValue
                    else -> binding.liquidValue
                }
                editor.putInt(styleKey, styleVal)
                cachedBundle.putInt(styleKey, styleVal)
                touchedKeys.add(styleKey)
            }
            editor.putBoolean(engineKey, isNewEngine)
            cachedBundle.putBoolean(engineKey, isNewEngine)
            touchedKeys.add(engineKey)
            val softKey = GlassEngineSettings.softKey(engineKey)
            editor.putBoolean(softKey, isSoft)
            cachedBundle.putBoolean(softKey, isSoft)
            touchedKeys.add(softKey)
        }
    }

    private fun copyManualAppearanceBeforeEdit(
        editor: SharedPreferences.Editor,
        touchedKeys: MutableList<String>,
    ) {
        val stored = snapshotBundle()
        val systemDark = IconPalette.isSystemDark(context.applicationContext)
        val profile = DesktopAppearance.read(stored, systemDark)
        val manual = DesktopAppearance.copyForManualEdit(stored, profile, systemDark, systemDark)
        for (name in manual.keySet()) {
            if (!DesktopAppearance.affectsManualSettings(name) && name != SettingsProvider.KEY_BLUR_VIBRANCY) continue
            @Suppress("DEPRECATION")
            val setting = manual.get(name)
            @Suppress("DEPRECATION")
            val prev = stored.get(name)
            when (setting) {
                is Int -> if (setting != prev) {
                    editor.putInt(name, setting)
                    cachedBundle.putInt(name, setting)
                    touchedKeys.add(name)
                }
                is Boolean -> if (setting != prev) {
                    editor.putBoolean(name, setting)
                    cachedBundle.putBoolean(name, setting)
                    touchedKeys.add(name)
                }
            }
        }
    }

    private fun readBool(key: String, fallback: Boolean): Boolean {
        val defaultVal = runCatching { SettingsDefaults.boolean(key) }.getOrDefault(fallback)
        return if (key.startsWith("folder_") && key.removePrefix("folder_") in FolderSettingsKeys.booleans) {
            runCatching { prefs.getBoolean(key, runCatching { prefs.getBoolean(key.removePrefix("folder_"), defaultVal) }.getOrDefault(defaultVal)) }.getOrDefault(defaultVal)
        } else {
            runCatching { prefs.getBoolean(key, defaultVal) }.getOrDefault(defaultVal)
        }
    }

    private fun readInt(key: String, fallback: Int): Int {
        pendingIntWrites[key]?.let { return it }
        val defaultVal = runCatching { OpticalSettings.integers[key] ?: SettingsDefaults.integer(key) }.getOrDefault(fallback)
        return when {
            key == ShadeGlassSettings.CONTROL_OUTLINE_WIDTH_STEPS ->
                ShadeGlassSettings.outlineWidthSteps { pendingIntWrites[it] ?: prefs.getInt(it, SettingsDefaults.integer(it)) }
            key.startsWith("folder_") && key.removePrefix("folder_") in FolderSettingsKeys.integers ->
                runCatching { prefs.getInt(key, runCatching { prefs.getInt(key.removePrefix("folder_"), defaultVal) }.getOrDefault(defaultVal)) }.getOrDefault(defaultVal)
            else -> runCatching { prefs.getInt(key, defaultVal) }.getOrDefault(defaultVal)
        }
    }

    private fun copyFolderDefaultsIfMissing(
        editor: SharedPreferences.Editor,
        touchedKeys: MutableList<String>,
    ) {
        FolderSettingsKeys.integers.forEach { base ->
            val own = FolderSettingsKeys.key(base)
            if (!prefs.contains(own)) {
                val v = readInt(base, 0)
                editor.putInt(own, v)
                cachedBundle.putInt(own, v)
                touchedKeys.add(own)
            }
        }
        FolderSettingsKeys.booleans.forEach { base ->
            val own = FolderSettingsKeys.key(base)
            if (!prefs.contains(own)) {
                val b = readBool(base, false)
                editor.putBoolean(own, b)
                cachedBundle.putBoolean(own, b)
                touchedKeys.add(own)
            }
        }
        if (!prefs.contains(GlassDispersionSettings.FOLDERS)) {
            val v = readInt(GlassDispersionSettings.ICONS, 0)
            editor.putInt(GlassDispersionSettings.FOLDERS, v)
            cachedBundle.putInt(GlassDispersionSettings.FOLDERS, v)
            touchedKeys.add(GlassDispersionSettings.FOLDERS)
        }
    }
}
