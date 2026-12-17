package com.kostubet.cpi.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.WidgetSettings
import com.cosmod.launcherglass.util.IconPalette
import io.github.suqi8.coui.kmp.basic.HsvHueSlider
import androidx.compose.foundation.layout.Box
import io.github.suqi8.coui.kmp.basic.BasicComponent

internal data class TintSelection(
    val hue: Float,
    val saturation: Float,
    val brightness: Float,
    val opacity: Float = 1f,
) {
    val color: Color
        get() = Color.hsv(hue.coerceIn(0f, 360f), saturation.coerceIn(0f, 1f),
            brightness.coerceIn(0f, 1f), opacity.coerceIn(0f, 1f))

    fun select(color: Color): TintSelection {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        return copy(hue = if (hsv[1] == 0f) hue else hsv[0], saturation = hsv[1], brightness = hsv[2])
    }
}

/** Resolves only actual color fields. Other degree-based controls represent directions. */
internal data class TintTarget(
    val row: Setting,
    val hue: PrefBinding,
    val saturation: PrefBinding,
    val brightness: PrefBinding,
    val opacity: PrefBinding.SliderInt? = null,
    val wallpaper: PrefBinding.Bool? = null,
) {
    fun read(settings: Settings): TintSelection = TintSelection(
        settings.read(row, 0f, hue) * 3.6f,
        settings.read(row, 100f, saturation) / 100f,
        settings.read(row, 100f, brightness) / 100f,
        opacity?.let {
            val position = settings.read(row, 100f, it) / 100f
            if (it.inverse) 1f - position else position
        } ?: 1f,
    )

    fun apply(settings: Settings, selection: TintSelection) {
        wallpaper?.let { settings.write(row, false, it) }
        settings.write(row, selection.hue / 3.6f, hue)
        settings.write(row, selection.saturation * 100f, saturation)
        settings.write(row, selection.brightness * 100f, brightness)
        opacity?.let { settings.write(row, (if (it.inverse) 1 - selection.opacity else selection.opacity) * 100f, it) }
        settings.flushPendingCommits()
    }

    companion object {
        fun from(row: Setting): TintTarget? {
            val binding = ModuleSettingBindings.get(row.id)
            if (binding is PrefBinding.ThemeColorSlider && row.id == "icons-colors-ui_hue") {
                return TintTarget(row, binding,
                    PrefBinding.ThemeColorSlider(SettingsProvider.KEY_LIGHT_SATURATION, SettingsProvider.KEY_DARK_SATURATION),
                    PrefBinding.ThemeColorSlider(SettingsProvider.KEY_LIGHT_BRIGHTNESS, SettingsProvider.KEY_DARK_BRIGHTNESS,
                        clearKey = SettingsProvider.KEY_CLEAR_BRIGHTNESS),
                    PrefBinding.SliderInt(SettingsProvider.KEY_BG_OPACITY), PrefBinding.Bool(IconPalette.FOLLOW_WALLPAPER))
            }
            if (binding !is PrefBinding.SliderInt || binding.max != 360 || !binding.prefKey.endsWith("_hue")) return null
            val key = binding.prefKey
            val prefix = key.removeSuffix("hue")
            fun channel(field: String) = PrefBinding.SliderInt(
                prefix + field, extraKeys = binding.extraKeys.map { it.removeSuffix("hue") + field },
            )
            return when {
                key == WidgetSettings.HUE -> TintTarget(row, binding,
                    PrefBinding.SliderInt(WidgetSettings.TINT_SATURATION), channel("brightness"),
                    PrefBinding.SliderInt(WidgetSettings.TINT_TRANSPARENCY, inverse = true),
                    PrefBinding.Bool(WidgetSettings.WALLPAPER_TINT))
                key == "widget_logo_hue" -> TintTarget(row, binding, channel("saturation"),
                    channel("brightness"), PrefBinding.SliderInt("widget_logo_transparency", inverse = true))
                key == "glyph_shadow_hue" || key == "icon_logo_hue" -> TintTarget(row, binding, channel("saturation"), channel("brightness"))
                key == "banner_plate_hue" -> TintTarget(row, binding, channel("saturation"), channel("brightness"),
                    channel("opacity"), PrefBinding.Bool("surface_4_tint_wallpaper"))
                key.startsWith("surface_") -> TintTarget(row, binding, channel("saturation"), channel("brightness"),
                    channel("opacity"), PrefBinding.Bool(prefix + "wallpaper",
                        extraKeys = binding.extraKeys.map { it.removeSuffix("hue") + "wallpaper" }))
                else -> null
            }
        }
    }
}

@Composable
internal fun TintPreference(
    target: TintTarget,
    settings: Settings,
    openPicker: (TintTarget) -> Unit,
) {
    val selection = target.read(settings)
    val wallpaper = target.wallpaper?.let { settings.read(target.row, false, it) } == true
    Column(Modifier.fillMaxWidth()) {
        BasicComponent(
            title = target.row.title,
            summary = if (wallpaper) stringResource(R.string.ui_tint_from_wallpaper) else target.row.summary,
            onClick = { openPicker(target) },
            endActions = {
                Box(Modifier.size(25.dp).background(selection.color.copy(alpha = 1f), CircleShape))
            },
        )
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            if (!wallpaper) {
                HsvHueSlider(selection.hue, { settings.write(target.row, it * 100f) })
            }
        }
    }
}

internal fun TintSelection.hexLabel(): String = String.format(java.util.Locale.ROOT, "#%06X", color.toArgb() and 0xffffff)
