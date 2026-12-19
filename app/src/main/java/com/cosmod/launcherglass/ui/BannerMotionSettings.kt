package com.cosmod.launcherglass.ui

import com.cosmod.launcherglass.R

internal object BannerMotionSettings {
    const val STYLE = "banner_motion_style"

    enum class Style(val title: Int) {
        CLASSIC(R.string.banner_motion_classic),
        STATUS_ICONS(R.string.banner_motion_status_icons),
        CAMERA(R.string.banner_motion_camera),
    }

    fun style(value: Int): Style = Style.entries.getOrElse(value) { Style.CLASSIC }
}
