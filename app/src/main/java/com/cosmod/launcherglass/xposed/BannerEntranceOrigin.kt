package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import com.cosmod.launcherglass.ui.BannerMotionSettings.Style

/** Coordinates belong to the display, since the status bar and banner have different windows. */
internal data class BannerEntranceOrigin(val x: Float, val y: Float, val diameter: Float) {
    companion object {
        fun find(row: View, style: Style): BannerEntranceOrigin? = when (style) {
            Style.CLASSIC -> null
            Style.STATUS_ICONS -> statusIcons(row).let { it.copy(y = minOf(it.y - it.diameter, -it.diameter * .5f)) }
            Style.CAMERA -> {
                val displayCutout = row.display?.cutout
                val camera = displayCutout?.boundingRectTop?.takeUnless { it.isEmpty }
                    ?: displayCutout?.boundingRects?.singleOrNull()
                camera?.let {
                    val diameter = minOf(it.width(), it.height()).toFloat()
                    BannerEntranceOrigin(it.exactCenterX(), it.bottom + diameter * .5f, diameter)
                }
            }
        }

        private fun statusIcons(row: View): BannerEntranceOrigin {
            val root = runCatching { AlertBackdrop.statusBarRoot() }.getOrNull()
            val density = row.resources.displayMetrics.density
            val diameter = 18f * density
            val strip = root?.namedView("notificationIcons") ?: root?.namedView("notification_icon_area_inner")
            if (strip != null && strip.isShown && strip.width > 0) {
                val icon = (strip as? ViewGroup)?.let { group ->
                    (0 until group.childCount).asSequence().map(group::getChildAt)
                        .firstOrNull { it.isShown && it.alpha > 0f && it.width > 0 }
                } ?: strip
                val point = IntArray(2)
                icon.getLocationOnScreen(point)
                return BannerEntranceOrigin(
                    point[0] + minOf(icon.width * .5f, diameter * .5f),
                    point[1] + icon.height * .5f,
                    diameter,
                )
            }
            val clock = root?.namedView("clock")
            if (clock != null && clock.width > 0 && clock.isShown) {
                val point = IntArray(2)
                clock.getLocationOnScreen(point)
                return BannerEntranceOrigin(point[0] + clock.width + diameter, point[1] + clock.height * .5f, diameter)
            }
            return BannerEntranceOrigin(70f * density, 13f * density, diameter)
        }

        @SuppressLint("DiscouragedApi")
        private fun View.namedView(name: String): View? {
            val id = resources.getIdentifier(name, "id", context.packageName)
            return if (id == 0) null else findViewById(id)
        }
    }
}
