package com.cosmod.launcherglass.xposed

import android.os.Bundle
import com.cosmod.launcherglass.util.IconPalette

internal object MenuAppearance {
    fun tint(settings: Bundle, prefix: String, tone: IconPalette.WallpaperTone?): Int? {
        val wallpaper = tone.takeIf { settings.getBoolean(prefix + "wallpaper") }
        val saturation = settings.getInt(prefix + "saturation").coerceIn(0, 100)
        if (saturation == 0 && wallpaper == null) return null
        return SurfaceTints.color(settings.getInt(prefix + "hue").coerceIn(0, 360),
            if (saturation == 0) 100 else saturation, 95, 0, wallpaper)
    }
}
