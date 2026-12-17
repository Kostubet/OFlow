package com.cosmod.launcherglass.camera

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings.Global
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider

internal object CameraZoomSettings {
    const val PACKAGE = "com.oplus.camera"
    const val READ = "camera_zoom_read"
    const val REPORT = "camera_zoom_report"
    const val PHOTO_ANIM = "camera_zoom_photo_anim"
    const val LENS_CROP = "camera_zoom_lens_crop"
    const val VIDEO_LENS_SMOOTHING = "camera_video_lens_smoothing"
    const val DEFAULT_GALLERY = "camera_zoom_default_gallery"
    const val DIAGNOSTICS = "camera_zoom_diagnostics"
    const val STATE_READY = "ready"
    const val STATE_OBSERVING = "observing"
    const val STATE_UNSUPPORTED = "unsupported"
    const val STATE_ACTIVE = "active"
    const val STATE_ERROR = "error"

    val booleans = listOf(PHOTO_ANIM, LENS_CROP, VIDEO_LENS_SMOOTHING, DEFAULT_GALLERY, DIAGNOSTICS).associateWith { false }
    data class Knob(val key: String, val default: Int, val range: IntRange)
    val photoSpeedIn = Knob("camera_zoom_photo_speed_in", 100, 50..175)
    val photoSpeedOut = Knob("camera_zoom_photo_speed_out", 100, 50..175)
    val photoAcceleration = Knob("camera_zoom_photo_acceleration", 18, 3..70)
    val photoBraking = Knob("camera_zoom_photo_braking", 94, 25..99)
    val photoControls = listOf(photoSpeedIn, photoSpeedOut, photoAcceleration, photoBraking)
    val integers = photoControls.associate { it.key to it.default }
    val ranges = photoControls.associate { it.key to it.range }

    fun photoTuning(read: (Knob) -> Int): PhotoZoomTuning {
        fun fraction(knob: Knob) = read(knob).coerceIn(knob.range) / 100.0
        return PhotoZoomTuning(
            speedIn = fraction(photoSpeedIn),
            speedOut = fraction(photoSpeedOut),
            acceleration = fraction(photoAcceleration),
            braking = fraction(photoBraking),
        )
    }

    fun resetPhotoTuning(prefs: SharedPreferences) {
        prefs.edit().apply {
            photoControls.forEach { remove(it.key) }
        }.apply()
    }

    fun read(prefs: SharedPreferences): Bundle = Bundle().apply {
        val master = prefs.getBoolean(SettingsProvider.KEY_ENABLED, SettingsDefaults.boolean(SettingsProvider.KEY_ENABLED))
        booleans.forEach { (key, default) -> putBoolean(key, master && prefs.getBoolean(key, default)) }
        integers.forEach { (key, default) -> putInt(key, prefs.getInt(key, default)) }
    }

    private fun reportPrefs(context: Context) = context.getSharedPreferences("camera_zoom_runtime", Context.MODE_PRIVATE)
    private fun boot(context: Context) = runCatching {
        Global.getInt(context.contentResolver, "boot_count", -1)
    }.getOrDefault(-1)

    @Synchronized fun storeStatus(context: Context, prefs: SharedPreferences, extras: Bundle?) {
        if (extras == null || extras.getInt("build") != BuildConfig.VERSION_CODE) return
        val state = extras.getString("state") ?: return
        if (state !in setOf(STATE_READY, STATE_OBSERVING, STATE_UNSUPPORTED, STATE_ACTIVE, STATE_ERROR)) return
        reportPrefs(context).edit().apply {
            putString("state", state)
            putLong("time", SystemClock.elapsedRealtime())
            putInt("boot", boot(context))
            putLong("bootEpoch", System.currentTimeMillis() - SystemClock.elapsedRealtime())
            putInt("build", BuildConfig.VERSION_CODE)
            putString("mechanism", extras.getString("mechanism")?.take(80).orEmpty())
            val collectRatios = prefs.getBoolean(DIAGNOSTICS, false) &&
                prefs.getBoolean(SettingsProvider.KEY_ENABLED, SettingsDefaults.boolean(SettingsProvider.KEY_ENABLED))
            for (key in listOf("target", "applied")) {
                val ratio = if (collectRatios) extras.getFloat(key, Float.NaN) else Float.NaN
                if (ratio.isFinite() && ratio > 0f && ratio <= 200f) putFloat(key, ratio) else remove(key)
            }
        }.apply()
    }

    @Synchronized fun clearRatios(context: Context) {
        reportPrefs(context).edit().remove("target").remove("applied").apply()
    }

    fun status(context: Context): SharedPreferences? = reportPrefs(context).takeIf {
        val uptime = SystemClock.elapsedRealtime()
        val elapsed = uptime - it.getLong("time", -1)
        val currentBoot = boot(context)
        val knownBoot = it.getInt("boot", -1)
        val sameBoot = if (currentBoot >= 0 && knownBoot >= 0) knownBoot == currentBoot else {
            val epoch = it.getLong("bootEpoch", 0L)
            kotlin.math.abs(epoch - (System.currentTimeMillis() - uptime)) <= 1000L
        }
        it.getInt("build", 0) == BuildConfig.VERSION_CODE && sameBoot && elapsed in 0..90_000
    }
}
