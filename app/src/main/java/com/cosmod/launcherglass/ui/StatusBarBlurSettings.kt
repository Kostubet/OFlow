package com.cosmod.launcherglass.ui

import android.content.SharedPreferences
import android.os.Bundle
import com.cosmod.launcherglass.R

internal object StatusBarBlurSettings {
    const val ENABLED = "status_bar_blur_enabled"

    enum class Control(val key: String, val title: Int, val range: IntRange, val default: Int) {
        INTENSITY("status_bar_blur_intensity", R.string.status_bar_blur_intensity, 1..100, 40),
        HEIGHT("status_bar_blur_height", R.string.status_bar_blur_height, 50..200, 125),
        SMOOTHNESS("status_bar_blur_smoothness", R.string.status_bar_blur_smoothness, 0..100, 75),
        DIMMING("status_bar_blur_dimming", R.string.status_bar_blur_dimming, 0..35, 0),
    }

    val integers = Control.entries.associate { it.key to it.default }

    fun copy(prefs: SharedPreferences, bundle: Bundle) {
        bundle.putBoolean(ENABLED, prefs.getBoolean(ENABLED, false))
        for (control in Control.entries) {
            bundle.putInt(control.key, prefs.getInt(control.key, control.default).coerceIn(control.range))
        }
    }

    fun read(bundle: Bundle, control: Control): Int =
        bundle.getInt(control.key, control.default).coerceIn(control.range)
}
