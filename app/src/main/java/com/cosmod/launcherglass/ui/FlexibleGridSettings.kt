package com.cosmod.launcherglass.ui

import android.content.SharedPreferences
import android.os.Bundle

internal object FlexibleGridSettings {
    const val RESIZE = "flexible_grid_resize"
    const val SPLIT_SLIDERS = "flexible_grid_split_sliders"
    const val ANIMATE = "flexible_grid_animate"
    const val BLUR = "flexible_grid_blur"
    const val BLUR_STRENGTH = "flexible_grid_blur_strength"
    const val HAPTICS = "flexible_grid_haptics"
    const val RESET_GENERATION = "flexible_grid_reset_generation"
    const val PLAYER_LAYOUT = "flexible_grid_player_layout"
    const val PLAYER_SEEK = "flexible_grid_player_seek"

    enum class PlayerLayout { STOCK, COVER, CENTERED }

    fun playerLayout(value: Int) = PlayerLayout.entries.getOrElse(value) { PlayerLayout.STOCK }

    val booleans = listOf(RESIZE, SPLIT_SLIDERS, ANIMATE, BLUR, HAPTICS).associateWith { false } +
        (PLAYER_SEEK to true)
    val integers = mapOf(BLUR_STRENGTH to 50, PLAYER_LAYOUT to PlayerLayout.STOCK.ordinal)

    fun copy(prefs: SharedPreferences, bundle: Bundle) {
        booleans.forEach { (key, default) -> bundle.putBoolean(key, prefs.getBoolean(key, default)) }
        bundle.putInt(BLUR_STRENGTH, prefs.getInt(BLUR_STRENGTH, integers.getValue(BLUR_STRENGTH)).coerceIn(0, 100))
        bundle.putInt(RESET_GENERATION, prefs.getInt(RESET_GENERATION, 0))
        bundle.putInt(PLAYER_LAYOUT, playerLayout(prefs.getInt(PLAYER_LAYOUT, 0)).ordinal)
    }
}
