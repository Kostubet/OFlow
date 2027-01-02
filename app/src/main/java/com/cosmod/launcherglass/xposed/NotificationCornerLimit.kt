package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.content.res.Resources
import android.view.View
import kotlin.math.sqrt

/** Largest corner radius that keeps a point inset by [x] and [y] inside the rounded corner. */
internal fun contentSafeCornerRadius(x: Float, y: Float): Float = x + y + sqrt(2f * x * y)

/** Keeps notification icons inside the glass, however tall the card becomes. */
internal object NotificationCornerLimit {
    private var resources: Resources? = null
    private var configuration: Configuration? = null

    /** The last resolved limit. Unlimited until a notification has been drawn. */
    var current = Float.POSITIVE_INFINITY
        private set

    // Cached by Resources and configuration so drawing does not repeatedly resolve resource names.
    @SuppressLint("DiscouragedApi")
    fun of(view: View): Float {
        val res = view.resources
        if (resources === res && configuration == res.configuration) return current
        fun dimension(name: String, pkg: String): Float? = runCatching {
            val id = res.getIdentifier(name, "dimen", pkg)
            if (id == 0) null else res.getDimension(id).takeIf { it.isFinite() && it > 0f }
        }.getOrNull()
        val x = dimension("oplus_notification_2025_margin", "com.android.systemui")
            ?: dimension("notification_icon_circle_start", "android")
        val y = dimension("oplus_notification_headerless_margin_twoline", "com.android.systemui")
            ?: dimension("notification_headerless_margin_twoline", "android")
        current = if (x != null && y != null) contentSafeCornerRadius(x, y)
            else dimension("notification_corner_radius", "com.android.systemui")
                ?: 16f * res.displayMetrics.density
        resources = res
        configuration = Configuration(res.configuration)
        return current
    }
}
