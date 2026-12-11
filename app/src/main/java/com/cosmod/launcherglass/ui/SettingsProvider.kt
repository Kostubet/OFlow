package com.cosmod.launcherglass.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

class SettingsProvider : ContentProvider() {

    private lateinit var prefs: SharedPreferences

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        SettingsDefaults.initialize(ctx, prefs)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val bundle = Bundle()
        when (method) {
            com.cosmod.launcherglass.camera.CameraZoomSettings.READ,
            com.cosmod.launcherglass.camera.CameraZoomSettings.REPORT -> {
                val camera = com.cosmod.launcherglass.camera.CameraZoomSettings
                if (callingPackage != camera.PACKAGE) throw SecurityException("Camera diagnostics require the stock camera")
                if (method == camera.READ) return camera.read(prefs)
                camera.storeStatus(requireNotNull(context), prefs, extras)
            }
            com.cosmod.launcherglass.haptic.HapticRingStore.READ,
            com.cosmod.launcherglass.haptic.HapticRingStore.REPORT -> {
                if (Binder.getCallingUid() != Process.SYSTEM_UID) throw SecurityException("Telecom requires the system UID")
                val ctx = requireNotNull(context)
                val store = com.cosmod.launcherglass.haptic.HapticRingStore
                if (method == store.READ) return store.read(ctx, prefs.getBoolean(KEY_ENABLED, SettingsDefaults.boolean(KEY_ENABLED)))
                arg?.let { store.report(ctx, it) }
            }
            METHOD_REPORT_RUNTIME -> {
                val source=callingPackage
                val valid=when(arg){
                    "systemui"->source=="com.android.systemui"
                    "launcher"->source in setOf("com.android.launcher","com.oppo.launcher","com.oplus.launcher","com.coloros.launcher","com.android.launcher3")
                    else->false
                }
                if(!valid)throw SecurityException("Only the corresponding host may report its runtime version")
                val version=extras?.getString("version")?.takeIf {it.length<=64} ?: return bundle
                val key="runtime_${arg}_version"
                val code=extras.getInt("build",0).coerceAtLeast(0)
                val buildKey="runtime_${arg}_build"
                if(prefs.getString(key,null)!=version || prefs.getInt(buildKey,0)!=code){
                    prefs.edit().putString(key,version).putInt(buildKey,code).apply()
                    context?.contentResolver?.notifyChange(CONTENT_URI,null)
                }
            }
            METHOD_REPORT_ICON_APPEARANCE -> {
                enforceCaller(allowLauncher = true)
                val support = extras?.getInt(KEY_NATIVE_FLUX_SUPPORT, 0) ?: 0
                val supportChanged = support in 1..2 && prefs.getInt(KEY_NATIVE_FLUX_SUPPORT, 0) != support
                val dark = extras?.takeIf { it.containsKey(KEY_NATIVE_ICON_DARK) }?.getBoolean(KEY_NATIVE_ICON_DARK, false)
                val themeChanged = dark != null &&
                    (!prefs.contains(KEY_NATIVE_ICON_DARK) || prefs.getBoolean(KEY_NATIVE_ICON_DARK, false) != dark)
                if (supportChanged || themeChanged) {
                    prefs.edit().apply {
                        if (supportChanged) putInt(KEY_NATIVE_FLUX_SUPPORT, support)
                        if (themeChanged) putBoolean(KEY_NATIVE_ICON_DARK, dark == true)
                    }.apply()
                    context?.contentResolver?.notifyChange(CONTENT_URI, null)
                }
            }
            METHOD_SET_DESKTOP_APPEARANCE -> {
                if (callingPackage != "com.android.launcher" && Binder.getCallingUid() != Process.myUid()) {
                    throw SecurityException("Only the stock launcher or CPI may change desktop appearance")
                }
                if (extras == null || !prefs.getBoolean(KEY_ENABLED, SettingsDefaults.boolean(KEY_ENABLED))) return bundle
                val changes = DesktopAppearance.ranges.mapNotNull { (key, range) ->
                    if (!extras.containsKey(key)) return@mapNotNull null
                    val value = extras.getInt(key).coerceIn(range)
                    if (value != prefs.getInt(key, DesktopAppearance.defaults.getValue(key))) key to value else null
                }
                if (changes.isNotEmpty()) {
                    prefs.edit().apply { changes.forEach { (key, value) -> putInt(key, value) } }.apply()
                    context?.contentResolver?.notifyChange(CONTENT_URI, null)
                }
                bundle.putBoolean("applied", true)
            }
            METHOD_GET_ALL -> {
                StatusBarBlurSettings.copy(prefs, bundle)
                FlexibleGridSettings.copy(prefs, bundle)
                bundle.putInt(KEY_NATIVE_FLUX_SUPPORT,prefs.getInt(KEY_NATIVE_FLUX_SUPPORT,0))
                OpticalSettings.booleans.forEach {(k,v)->bundle.putBoolean(k,prefs.getBoolean(k,v))}
                OpticalSettings.integers.forEach {(k,v)->bundle.putInt(k,prefs.getInt(k,v).coerceIn(OpticalSettings.minimum(k),OpticalSettings.maximum(k)))}
                bundle.putBoolean(WallpaperGlowSettings.ENABLED,prefs.getBoolean(WallpaperGlowSettings.ENABLED,true))
                WallpaperGlowSettings.defaults.forEach {(key,default)->
                    bundle.putInt(key,prefs.getInt(key,default).coerceIn(0,WallpaperGlowSettings.maximum(key)))
                }
                bundle.putInt(KEY_PHOTO_WIDGET_MATERIAL,prefs.getInt(KEY_PHOTO_WIDGET_MATERIAL,1).coerceIn(0,1))
                bundle.putInt(KEY_DOCK_BLUR,prefs.getInt(KEY_DOCK_BLUR,14).coerceIn(0,40))

                bundle.putInt(KEY_PHOTO_WIDGET_STYLE,prefs.getInt(KEY_PHOTO_WIDGET_STYLE,0).coerceIn(0,1))
                bundle.putInt(KEY_PHOTO_WIDGET_CORNER,prefs.getInt(KEY_PHOTO_WIDGET_CORNER,28).coerceIn(0,50))
                bundle.putInt(KEY_PHOTO_WIDGET_SHADE,prefs.getInt(KEY_PHOTO_WIDGET_SHADE,35).coerceIn(0,100))
                bundle.putInt(KEY_PHOTO_WIDGET_GLOW,prefs.getInt(KEY_PHOTO_WIDGET_GLOW,40).coerceIn(0,100))
                bundle.putInt(KEY_PHOTO_WIDGET_RIM,prefs.getInt(KEY_PHOTO_WIDGET_RIM,35).coerceIn(0,100))
                bundle.putInt(KEY_DOCK_STYLE,prefs.getInt(KEY_DOCK_STYLE,0).coerceIn(0,2))
                bundle.putInt(KEY_DOCK_OPACITY,prefs.getInt(KEY_DOCK_OPACITY,40).coerceIn(0,100))
                bundle.putInt(KEY_DOCK_CORNER,prefs.getInt(KEY_DOCK_CORNER,35).coerceIn(0,50))
                bundle.putInt(KEY_ICON_ROUNDING, prefs.getInt(KEY_ICON_ROUNDING, -1).coerceIn(-1, 50))
                bundle.putInt(KEY_FOLDER_ROUNDING, prefs.getInt(KEY_FOLDER_ROUNDING, -1).coerceIn(-1, 50))
                bundle.putInt(KEY_DOCK_INSET,prefs.getInt(KEY_DOCK_INSET,8).coerceIn(0,32))
                bundle.putInt(KEY_DOCK_LIQUID_WIDTH,prefs.getInt(KEY_DOCK_LIQUID_WIDTH,40).coerceIn(0,100))
                bundle.putInt(KEY_DOCK_LIQUID_DISTORTION,prefs.getInt(KEY_DOCK_LIQUID_DISTORTION,50).coerceIn(0,300))

                bundle.putBoolean(KEY_GPU_EFFECTS,prefs.getBoolean(KEY_GPU_EFFECTS,true))
                bundle.putBoolean(FolderSettingsKeys.OWN,prefs.getBoolean(FolderSettingsKeys.OWN,false))
                for(base in FolderSettingsKeys.integers){
                    val key=FolderSettingsKeys.key(base)
                    bundle.putInt(key,prefs.getInt(key,prefs.getInt(base,SettingsDefaults.integer(base))))
                }
                for(base in FolderSettingsKeys.booleans){
                    val key=FolderSettingsKeys.key(base)
                    bundle.putBoolean(key,prefs.getBoolean(key,prefs.getBoolean(base,SettingsDefaults.boolean(base))))
                }
                bundle.putBoolean(KEY_PHOTO_WIDGET_BLUR,prefs.getBoolean(KEY_PHOTO_WIDGET_BLUR,false))
                bundle.putBoolean(KEY_PHOTO_WIDGET_TINT,prefs.getBoolean(KEY_PHOTO_WIDGET_TINT,false))
                bundle.putInt(KEY_PHOTO_WIDGET_LIQUID_WIDTH,prefs.getInt(KEY_PHOTO_WIDGET_LIQUID_WIDTH,SettingsDefaults.integer(KEY_PHOTO_WIDGET_LIQUID_WIDTH)))
                bundle.putInt(KEY_PHOTO_WIDGET_LIQUID_DISTORTION,prefs.getInt(KEY_PHOTO_WIDGET_LIQUID_DISTORTION,SettingsDefaults.integer(KEY_PHOTO_WIDGET_LIQUID_DISTORTION)))
                bundle.putBoolean(KEY_FOLDER_ICONS_BLUR_ENABLED,prefs.getBoolean(KEY_FOLDER_ICONS_BLUR_ENABLED,true))
                bundle.putInt(KEY_PHOTO_WIDGET_OPACITY,prefs.getInt(KEY_PHOTO_WIDGET_OPACITY,55))
                bundle.putBoolean(KEY_DEVELOPER_MODE,prefs.getBoolean(KEY_DEVELOPER_MODE,SettingsDefaults.boolean(KEY_DEVELOPER_MODE)))
                bundle.putBoolean(KEY_COLOR_DEPTH_ENABLED,prefs.getBoolean(KEY_COLOR_DEPTH_ENABLED,false))
                bundle.putInt(KEY_COLOR_DEPTH_BITS,prefs.getInt(KEY_COLOR_DEPTH_BITS,8))
                bundle.putInt(KEY_COLOR_DEPTH_STAGE,prefs.getInt(KEY_COLOR_DEPTH_STAGE,3).coerceIn(0,3))
                bundle.putBoolean(KEY_DISABLE_EDGE_OPTIMIZATION,prefs.getBoolean(KEY_DISABLE_EDGE_OPTIMIZATION,SettingsDefaults.boolean(KEY_DISABLE_EDGE_OPTIMIZATION)))
                bundle.putBoolean(KEY_OPTIMIZE_MINI_ICONS,prefs.getBoolean(KEY_OPTIMIZE_MINI_ICONS,SettingsDefaults.boolean(KEY_OPTIMIZE_MINI_ICONS)))
                bundle.putInt(KEY_NATIVE_FLUX_SUPPORT,prefs.getInt(KEY_NATIVE_FLUX_SUPPORT,0))
                if (prefs.contains(KEY_NATIVE_ICON_DARK)) bundle.putBoolean(KEY_NATIVE_ICON_DARK, prefs.getBoolean(KEY_NATIVE_ICON_DARK, false))
                bundle.putInt(KEY_LIGHT_HUE, prefs.getInt(KEY_LIGHT_HUE, SettingsDefaults.integer(KEY_LIGHT_HUE)))
                bundle.putInt(KEY_LIGHT_SATURATION, prefs.getInt(KEY_LIGHT_SATURATION, SettingsDefaults.integer(KEY_LIGHT_SATURATION)))
                bundle.putInt(KEY_LIGHT_BRIGHTNESS, prefs.getInt(KEY_LIGHT_BRIGHTNESS, SettingsDefaults.integer(KEY_LIGHT_BRIGHTNESS)))
                bundle.putInt(KEY_DARK_HUE, prefs.getInt(KEY_DARK_HUE, SettingsDefaults.integer(KEY_DARK_HUE)))
                bundle.putInt(KEY_DARK_SATURATION, prefs.getInt(KEY_DARK_SATURATION, SettingsDefaults.integer(KEY_DARK_SATURATION)))
                bundle.putInt(KEY_DARK_BRIGHTNESS, prefs.getInt(KEY_DARK_BRIGHTNESS, SettingsDefaults.integer(KEY_DARK_BRIGHTNESS)))
                bundle.putInt(KEY_ICON_APPEARANCE, prefs.getInt(KEY_ICON_APPEARANCE, SettingsDefaults.integer(KEY_ICON_APPEARANCE)))
                bundle.putInt(KEY_CLEAR_BRIGHTNESS, prefs.getInt(KEY_CLEAR_BRIGHTNESS, SettingsDefaults.integer(KEY_CLEAR_BRIGHTNESS)))
                bundle.putInt(KEY_COLOR_MODE, prefs.getInt(KEY_COLOR_MODE, SettingsDefaults.integer(KEY_COLOR_MODE)))
                bundle.putInt(KEY_COLOR_HUE, prefs.getInt(KEY_COLOR_HUE, SettingsDefaults.integer(KEY_COLOR_HUE)))
                bundle.putInt(KEY_COLOR_SATURATION, prefs.getInt(KEY_COLOR_SATURATION, SettingsDefaults.integer(KEY_COLOR_SATURATION)))
                bundle.putInt(KEY_COLOR_BRIGHTNESS, prefs.getInt(KEY_COLOR_BRIGHTNESS, SettingsDefaults.integer(KEY_COLOR_BRIGHTNESS)))
                bundle.putBoolean(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, SettingsDefaults.boolean(KEY_ENABLED)))
                bundle.putBoolean(KEY_BLUR_TONE_ENABLED,prefs.getBoolean(KEY_BLUR_TONE_ENABLED,SettingsDefaults.boolean(KEY_BLUR_TONE_ENABLED)))
                bundle.putInt(KEY_BLUR_VIBRANCY,prefs.getInt(KEY_BLUR_VIBRANCY,SettingsDefaults.integer(KEY_BLUR_VIBRANCY)))
                bundle.putInt(KEY_BLUR_SATURATION, prefs.getInt(KEY_BLUR_SATURATION, SettingsDefaults.integer(KEY_BLUR_SATURATION)))
                bundle.putInt(KEY_BLUR_LIGHTENING, prefs.getInt(KEY_BLUR_LIGHTENING, SettingsDefaults.integer(KEY_BLUR_LIGHTENING)))
                bundle.putBoolean(KEY_BLUR_RADIUS_ENABLED, prefs.getBoolean(KEY_BLUR_RADIUS_ENABLED, SettingsDefaults.boolean(KEY_BLUR_RADIUS_ENABLED)))
                bundle.putBoolean(KEY_BLUR_LOCATIONS_ENABLED, prefs.getBoolean(KEY_BLUR_LOCATIONS_ENABLED, SettingsDefaults.boolean(KEY_BLUR_LOCATIONS_ENABLED)))
                bundle.putInt(KEY_BG_OPACITY, prefs.getInt(KEY_BG_OPACITY, SettingsDefaults.integer(KEY_BG_OPACITY)))
                bundle.putBoolean(KEY_BLUR_ENABLED, prefs.getBoolean(KEY_BLUR_ENABLED, SettingsDefaults.boolean(KEY_BLUR_ENABLED)))
                bundle.putBoolean(KEY_FOLDER_BLUR_ENABLED, prefs.getBoolean(KEY_FOLDER_BLUR_ENABLED, SettingsDefaults.boolean(KEY_FOLDER_BLUR_ENABLED)))
                bundle.putBoolean(KEY_DRAWER_BLUR_ENABLED, prefs.getBoolean(KEY_DRAWER_BLUR_ENABLED, SettingsDefaults.boolean(KEY_DRAWER_BLUR_ENABLED)))
                bundle.putInt(KEY_BLUR_RADIUS, prefs.getInt(KEY_BLUR_RADIUS, SettingsDefaults.integer(KEY_BLUR_RADIUS)))
                bundle.putInt(KEY_BLUR_MODE, prefs.getInt(KEY_BLUR_MODE, SettingsDefaults.integer(KEY_BLUR_MODE)))
                bundle.putInt(KEY_BLUR_STYLE, prefs.getInt(KEY_BLUR_STYLE, SettingsDefaults.integer(KEY_BLUR_STYLE)))
                bundle.putInt(KEY_BLUR_QUALITY,prefs.getInt(KEY_BLUR_QUALITY,SettingsDefaults.integer(KEY_BLUR_QUALITY)))
                bundle.putInt(KEY_LIQUID_WIDTH,prefs.getInt(KEY_LIQUID_WIDTH,SettingsDefaults.integer(KEY_LIQUID_WIDTH)))
                bundle.putInt(KEY_LIQUID_DISTORTION,prefs.getInt(KEY_LIQUID_DISTORTION,SettingsDefaults.integer(KEY_LIQUID_DISTORTION)))
                bundle.putInt(KEY_LIVE_FPS, prefs.getInt(KEY_LIVE_FPS, SettingsDefaults.integer(KEY_LIVE_FPS)))
                bundle.putBoolean(KEY_IDLE_PAUSE, prefs.getBoolean(KEY_IDLE_PAUSE, SettingsDefaults.boolean(KEY_IDLE_PAUSE)))
                bundle.putInt(KEY_GLYPH_STROKE_WIDTH, prefs.getInt(KEY_GLYPH_STROKE_WIDTH, SettingsDefaults.integer(KEY_GLYPH_STROKE_WIDTH)))
                bundle.putInt(KEY_GLYPH_STROKE_BRIGHTNESS, prefs.getInt(KEY_GLYPH_STROKE_BRIGHTNESS, SettingsDefaults.integer(KEY_GLYPH_STROKE_BRIGHTNESS)))
                bundle.putBoolean(KEY_GLYPH_STROKE, prefs.getBoolean(KEY_GLYPH_STROKE, SettingsDefaults.boolean(KEY_GLYPH_STROKE)))
                bundle.putInt(KEY_GLYPH_STROKE_OPACITY, prefs.getInt(KEY_GLYPH_STROKE_OPACITY, SettingsDefaults.integer(KEY_GLYPH_STROKE_OPACITY)))
                bundle.putBoolean(KEY_ICON_STROKE, prefs.getBoolean(KEY_ICON_STROKE, SettingsDefaults.boolean(KEY_ICON_STROKE)))
                bundle.putInt(KEY_STROKE_OPACITY, prefs.getInt(KEY_STROKE_OPACITY, SettingsDefaults.integer(KEY_STROKE_OPACITY)))
                bundle.putInt(KEY_GRADIENT_OPACITY, prefs.getInt(KEY_GRADIENT_OPACITY, SettingsDefaults.integer(KEY_GRADIENT_OPACITY)))
                bundle.putBoolean(KEY_DESIGN_ENABLED, prefs.getBoolean(KEY_DESIGN_ENABLED, SettingsDefaults.boolean(KEY_DESIGN_ENABLED)))
                bundle.putBoolean(KEY_VOLUME_ENABLED, prefs.getBoolean(KEY_VOLUME_ENABLED, SettingsDefaults.boolean(KEY_VOLUME_ENABLED)))
            }
            METHOD_SET -> {
                enforceCaller()
                extras?.let { b ->
                    val editor = prefs.edit()
                    OpticalSettings.booleans.forEach {(k,_)->if(b.containsKey(k))editor.putBoolean(k,b.getBoolean(k))}
                    OpticalSettings.integers.forEach {(k,_)->if(b.containsKey(k))editor.putInt(k,b.getInt(k).coerceIn(OpticalSettings.minimum(k),OpticalSettings.maximum(k)))}
                    if(b.containsKey(WallpaperGlowSettings.ENABLED))editor.putBoolean(WallpaperGlowSettings.ENABLED,b.getBoolean(WallpaperGlowSettings.ENABLED))
                    WallpaperGlowSettings.defaults.forEach {(key,_)->
                        if(b.containsKey(key))editor.putInt(key,b.getInt(key).coerceIn(0,WallpaperGlowSettings.maximum(key)))
                    }
                    if(b.containsKey(KEY_PHOTO_WIDGET_MATERIAL))editor.putInt(KEY_PHOTO_WIDGET_MATERIAL,b.getInt(KEY_PHOTO_WIDGET_MATERIAL).coerceIn(0,1))
                    if(b.containsKey(KEY_DOCK_BLUR))editor.putInt(KEY_DOCK_BLUR,b.getInt(KEY_DOCK_BLUR).coerceIn(0,40))

                    if(b.containsKey(KEY_PHOTO_WIDGET_STYLE))editor.putInt(KEY_PHOTO_WIDGET_STYLE,b.getInt(KEY_PHOTO_WIDGET_STYLE).coerceIn(0,1))
                    if(b.containsKey(KEY_PHOTO_WIDGET_CORNER))editor.putInt(KEY_PHOTO_WIDGET_CORNER,b.getInt(KEY_PHOTO_WIDGET_CORNER).coerceIn(0,50))
                    if(b.containsKey(KEY_PHOTO_WIDGET_SHADE))editor.putInt(KEY_PHOTO_WIDGET_SHADE,b.getInt(KEY_PHOTO_WIDGET_SHADE).coerceIn(0,100))
                    if(b.containsKey(KEY_PHOTO_WIDGET_GLOW))editor.putInt(KEY_PHOTO_WIDGET_GLOW,b.getInt(KEY_PHOTO_WIDGET_GLOW).coerceIn(0,100))
                    if(b.containsKey(KEY_PHOTO_WIDGET_RIM))editor.putInt(KEY_PHOTO_WIDGET_RIM,b.getInt(KEY_PHOTO_WIDGET_RIM).coerceIn(0,100))
                    if(b.containsKey(KEY_DOCK_STYLE))editor.putInt(KEY_DOCK_STYLE,b.getInt(KEY_DOCK_STYLE).coerceIn(0,2))
                    if(b.containsKey(KEY_DOCK_OPACITY))editor.putInt(KEY_DOCK_OPACITY,b.getInt(KEY_DOCK_OPACITY).coerceIn(0,100))
                    if(b.containsKey(KEY_DOCK_CORNER))editor.putInt(KEY_DOCK_CORNER,b.getInt(KEY_DOCK_CORNER).coerceIn(0,50))
                    if(b.containsKey(KEY_DOCK_INSET))editor.putInt(KEY_DOCK_INSET,b.getInt(KEY_DOCK_INSET).coerceIn(0,32))
                    if(b.containsKey(KEY_DOCK_LIQUID_WIDTH))editor.putInt(KEY_DOCK_LIQUID_WIDTH,b.getInt(KEY_DOCK_LIQUID_WIDTH).coerceIn(0,100))
                    if(b.containsKey(KEY_DOCK_LIQUID_DISTORTION))editor.putInt(KEY_DOCK_LIQUID_DISTORTION,b.getInt(KEY_DOCK_LIQUID_DISTORTION).coerceIn(0,300))

                    if(b.containsKey(KEY_GPU_EFFECTS))editor.putBoolean(KEY_GPU_EFFECTS,b.getBoolean(KEY_GPU_EFFECTS))
                    if(b.containsKey(FolderSettingsKeys.OWN))editor.putBoolean(FolderSettingsKeys.OWN,b.getBoolean(FolderSettingsKeys.OWN))
                    for(base in FolderSettingsKeys.integers){val key=FolderSettingsKeys.key(base);if(b.containsKey(key))editor.putInt(key,b.getInt(key))}
                    for(base in FolderSettingsKeys.booleans){val key=FolderSettingsKeys.key(base);if(b.containsKey(key))editor.putBoolean(key,b.getBoolean(key))}
                    if(b.containsKey(KEY_PHOTO_WIDGET_BLUR))editor.putBoolean(KEY_PHOTO_WIDGET_BLUR,b.getBoolean(KEY_PHOTO_WIDGET_BLUR))
                    if(b.containsKey(KEY_PHOTO_WIDGET_TINT))editor.putBoolean(KEY_PHOTO_WIDGET_TINT,b.getBoolean(KEY_PHOTO_WIDGET_TINT))
                    if(b.containsKey(KEY_PHOTO_WIDGET_LIQUID_WIDTH))editor.putInt(KEY_PHOTO_WIDGET_LIQUID_WIDTH,b.getInt(KEY_PHOTO_WIDGET_LIQUID_WIDTH).coerceIn(0,100))
                    if(b.containsKey(KEY_PHOTO_WIDGET_LIQUID_DISTORTION))editor.putInt(KEY_PHOTO_WIDGET_LIQUID_DISTORTION,b.getInt(KEY_PHOTO_WIDGET_LIQUID_DISTORTION).coerceIn(0,300))
                    if(b.containsKey(KEY_FOLDER_ICONS_BLUR_ENABLED))editor.putBoolean(KEY_FOLDER_ICONS_BLUR_ENABLED,b.getBoolean(KEY_FOLDER_ICONS_BLUR_ENABLED))
                    if(b.containsKey(KEY_PHOTO_WIDGET_OPACITY))editor.putInt(KEY_PHOTO_WIDGET_OPACITY,b.getInt(KEY_PHOTO_WIDGET_OPACITY).coerceIn(0,100))
                    if(b.containsKey(KEY_DEVELOPER_MODE))editor.putBoolean(KEY_DEVELOPER_MODE,b.getBoolean(KEY_DEVELOPER_MODE))
                    if(b.containsKey(KEY_COLOR_DEPTH_ENABLED))editor.putBoolean(KEY_COLOR_DEPTH_ENABLED,b.getBoolean(KEY_COLOR_DEPTH_ENABLED))
                    if(b.containsKey(KEY_COLOR_DEPTH_BITS))editor.putInt(KEY_COLOR_DEPTH_BITS,b.getInt(KEY_COLOR_DEPTH_BITS).coerceIn(8,24))
                    if(b.containsKey(KEY_COLOR_DEPTH_STAGE))editor.putInt(KEY_COLOR_DEPTH_STAGE,b.getInt(KEY_COLOR_DEPTH_STAGE).coerceIn(0,3))
                    if(b.containsKey(KEY_DISABLE_EDGE_OPTIMIZATION))editor.putBoolean(KEY_DISABLE_EDGE_OPTIMIZATION,b.getBoolean(KEY_DISABLE_EDGE_OPTIMIZATION))
                    if(b.containsKey(KEY_OPTIMIZE_MINI_ICONS))editor.putBoolean(KEY_OPTIMIZE_MINI_ICONS,b.getBoolean(KEY_OPTIMIZE_MINI_ICONS))
                    if (b.containsKey(KEY_LIGHT_HUE)) editor.putInt(KEY_LIGHT_HUE, b.getInt(KEY_LIGHT_HUE))
                    if (b.containsKey(KEY_LIGHT_SATURATION)) editor.putInt(KEY_LIGHT_SATURATION, b.getInt(KEY_LIGHT_SATURATION))
                    if (b.containsKey(KEY_LIGHT_BRIGHTNESS)) editor.putInt(KEY_LIGHT_BRIGHTNESS, b.getInt(KEY_LIGHT_BRIGHTNESS))
                    if (b.containsKey(KEY_DARK_HUE)) editor.putInt(KEY_DARK_HUE, b.getInt(KEY_DARK_HUE))
                    if (b.containsKey(KEY_DARK_SATURATION)) editor.putInt(KEY_DARK_SATURATION, b.getInt(KEY_DARK_SATURATION))
                    if (b.containsKey(KEY_DARK_BRIGHTNESS)) editor.putInt(KEY_DARK_BRIGHTNESS, b.getInt(KEY_DARK_BRIGHTNESS))
                    if (b.containsKey(KEY_ICON_APPEARANCE)) editor.putInt(KEY_ICON_APPEARANCE, b.getInt(KEY_ICON_APPEARANCE))
                    if (b.containsKey(KEY_CLEAR_BRIGHTNESS)) editor.putInt(KEY_CLEAR_BRIGHTNESS, b.getInt(KEY_CLEAR_BRIGHTNESS))
                    if (b.containsKey(KEY_COLOR_MODE)) editor.putInt(KEY_COLOR_MODE, b.getInt(KEY_COLOR_MODE))
                    if (b.containsKey(KEY_COLOR_HUE)) editor.putInt(KEY_COLOR_HUE, b.getInt(KEY_COLOR_HUE))
                    if (b.containsKey(KEY_COLOR_SATURATION)) editor.putInt(KEY_COLOR_SATURATION, b.getInt(KEY_COLOR_SATURATION))
                    if (b.containsKey(KEY_COLOR_BRIGHTNESS)) editor.putInt(KEY_COLOR_BRIGHTNESS, b.getInt(KEY_COLOR_BRIGHTNESS))
                    if (b.containsKey(KEY_ENABLED)) editor.putBoolean(KEY_ENABLED, b.getBoolean(KEY_ENABLED))
                    if(b.containsKey(KEY_BLUR_TONE_ENABLED))editor.putBoolean(KEY_BLUR_TONE_ENABLED,b.getBoolean(KEY_BLUR_TONE_ENABLED))
                    if(b.containsKey(KEY_BLUR_VIBRANCY))editor.putInt(KEY_BLUR_VIBRANCY,b.getInt(KEY_BLUR_VIBRANCY).coerceIn(0,200))
                    if(b.containsKey(KEY_LIQUID_DISTORTION))editor.putInt(KEY_LIQUID_DISTORTION,b.getInt(KEY_LIQUID_DISTORTION).coerceIn(0,300))
                    if (b.containsKey(KEY_BLUR_SATURATION)) editor.putInt(KEY_BLUR_SATURATION, b.getInt(KEY_BLUR_SATURATION))
                    if (b.containsKey(KEY_BLUR_LIGHTENING)) editor.putInt(KEY_BLUR_LIGHTENING, b.getInt(KEY_BLUR_LIGHTENING))
                    if (b.containsKey(KEY_BLUR_RADIUS_ENABLED)) editor.putBoolean(KEY_BLUR_RADIUS_ENABLED, b.getBoolean(KEY_BLUR_RADIUS_ENABLED))
                    if (b.containsKey(KEY_BLUR_LOCATIONS_ENABLED)) editor.putBoolean(KEY_BLUR_LOCATIONS_ENABLED, b.getBoolean(KEY_BLUR_LOCATIONS_ENABLED))
                    if (b.containsKey(KEY_BG_OPACITY)) editor.putInt(KEY_BG_OPACITY, b.getInt(KEY_BG_OPACITY))
                    if (b.containsKey(KEY_BLUR_ENABLED)) editor.putBoolean(KEY_BLUR_ENABLED, b.getBoolean(KEY_BLUR_ENABLED))
                    if (b.containsKey(KEY_FOLDER_BLUR_ENABLED)) editor.putBoolean(KEY_FOLDER_BLUR_ENABLED, b.getBoolean(KEY_FOLDER_BLUR_ENABLED))
                    if (b.containsKey(KEY_DRAWER_BLUR_ENABLED)) editor.putBoolean(KEY_DRAWER_BLUR_ENABLED, b.getBoolean(KEY_DRAWER_BLUR_ENABLED))
                    if (b.containsKey(KEY_BLUR_RADIUS)) editor.putInt(KEY_BLUR_RADIUS, b.getInt(KEY_BLUR_RADIUS))
                    if (b.containsKey(KEY_BLUR_MODE)) editor.putInt(KEY_BLUR_MODE, b.getInt(KEY_BLUR_MODE))
                    if (b.containsKey(KEY_BLUR_STYLE)) editor.putInt(KEY_BLUR_STYLE, b.getInt(KEY_BLUR_STYLE).coerceIn(0,1))
                    for(key in listOf(KEY_BLUR_QUALITY,KEY_LIQUID_WIDTH))if(b.containsKey(key))editor.putInt(key,b.getInt(key).coerceIn(0,100))
                    if (b.containsKey(KEY_LIVE_FPS)) editor.putInt(KEY_LIVE_FPS, b.getInt(KEY_LIVE_FPS))
                    if (b.containsKey(KEY_IDLE_PAUSE)) editor.putBoolean(KEY_IDLE_PAUSE, b.getBoolean(KEY_IDLE_PAUSE))
                    if (b.containsKey(KEY_GLYPH_STROKE_WIDTH)) editor.putInt(KEY_GLYPH_STROKE_WIDTH, b.getInt(KEY_GLYPH_STROKE_WIDTH))
                    if (b.containsKey(KEY_GLYPH_STROKE_BRIGHTNESS)) editor.putInt(KEY_GLYPH_STROKE_BRIGHTNESS, b.getInt(KEY_GLYPH_STROKE_BRIGHTNESS))
                    if (b.containsKey(KEY_GLYPH_STROKE)) editor.putBoolean(KEY_GLYPH_STROKE, b.getBoolean(KEY_GLYPH_STROKE))
                    if (b.containsKey(KEY_GLYPH_STROKE_OPACITY)) editor.putInt(KEY_GLYPH_STROKE_OPACITY, b.getInt(KEY_GLYPH_STROKE_OPACITY))
                    if (b.containsKey(KEY_ICON_STROKE)) editor.putBoolean(KEY_ICON_STROKE, b.getBoolean(KEY_ICON_STROKE))
                    if (b.containsKey(KEY_STROKE_OPACITY)) editor.putInt(KEY_STROKE_OPACITY, b.getInt(KEY_STROKE_OPACITY))
                    if (b.containsKey(KEY_GRADIENT_OPACITY)) editor.putInt(KEY_GRADIENT_OPACITY, b.getInt(KEY_GRADIENT_OPACITY))
                    if (b.containsKey(KEY_DESIGN_ENABLED)) editor.putBoolean(KEY_DESIGN_ENABLED, b.getBoolean(KEY_DESIGN_ENABLED))
                    if (b.containsKey(KEY_VOLUME_ENABLED)) editor.putBoolean(KEY_VOLUME_ENABLED, b.getBoolean(KEY_VOLUME_ENABLED))
                    editor.apply()
                    context?.contentResolver?.notifyChange(CONTENT_URI, null)
                }
            }
        }
        if(method==METHOD_GET_ALL){
            GlobalGlassSettings.apply(bundle)
            FeatureSections.apply(bundle)
        }
        return bundle
    }

    private fun enforceCaller(allowLauncher: Boolean = false) {
        if (Binder.getCallingUid() == Process.myUid()) return
        if (allowLauncher && callingPackage in setOf(
                "com.android.launcher", "com.oppo.launcher", "com.oplus.launcher",
                "com.coloros.launcher", "com.android.launcher3")) return
        throw SecurityException("Only CherryPick can change settings; launchers may report icon appearance.")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = com.cosmod.launcherglass.BuildConfig.APPLICATION_ID+".settings"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/settings")
        const val PREFS_NAME = "launcher_monet_prefs"

        const val METHOD_REPORT_ICON_APPEARANCE = "reportIconAppearance"
        const val METHOD_SET_DESKTOP_APPEARANCE = "setDesktopAppearance"
        const val METHOD_REPORT_RUNTIME = "reportRuntime"
        const val KEY_NATIVE_ICON_DARK = "native_icon_dark"
        const val KEY_NATIVE_FLUX_SUPPORT = "native_flux_support"
        const val METHOD_GET_ALL = "getAll"
        const val METHOD_SET = "set"

        const val KEY_LIGHT_HUE = "color_light_hue"
        const val KEY_LIGHT_SATURATION = "color_light_saturation"
        const val KEY_LIGHT_BRIGHTNESS = "color_light_brightness"
        const val KEY_DARK_HUE = "color_dark_hue"
        const val KEY_DARK_SATURATION = "color_dark_saturation"
        const val KEY_DARK_BRIGHTNESS = "color_dark_brightness"
        fun colorKeys(dark: Boolean): List<String> = if (dark)
            listOf(KEY_DARK_HUE, KEY_DARK_SATURATION, KEY_DARK_BRIGHTNESS)
        else listOf(KEY_LIGHT_HUE, KEY_LIGHT_SATURATION, KEY_LIGHT_BRIGHTNESS)

        const val KEY_ICON_APPEARANCE = "icon_appearance"
        const val KEY_CLEAR_BRIGHTNESS = "clear_brightness"
        const val KEY_COLOR_MODE = "color_mode"
        const val KEY_COLOR_HUE = "color_hue"
        const val KEY_COLOR_SATURATION = "color_saturation"
        const val KEY_COLOR_BRIGHTNESS = "color_brightness"

        const val KEY_BOOT_RESTART = "boot_restart"
        const val KEY_BOOT_RESTART_TOAST = "boot_restart_toast"
        const val KEY_ENABLED = "enabled"
        const val KEY_DEVELOPER_MODE = "developer_mode"
        const val KEY_GPU_EFFECTS = "gpu_effects"
        const val KEY_BLUR_TONE_ENABLED = "blur_tone_enabled"
        const val KEY_PHOTO_WIDGET_MATERIAL = "photo_widget_material"
        const val KEY_DOCK_BLUR = "dock_blur"
        const val KEY_PHOTO_WIDGET_STYLE = "photo_widget_style"
        const val KEY_PHOTO_WIDGET_CORNER = "photo_widget_corner"
        const val KEY_PHOTO_WIDGET_SHADE = "photo_widget_shade"
        const val KEY_PHOTO_WIDGET_GLOW = "photo_widget_glow"
        const val KEY_PHOTO_WIDGET_RIM = "photo_widget_rim"
        const val KEY_DOCK_STYLE = "dock_style"
        const val KEY_DOCK_OPACITY = "dock_opacity"
        const val KEY_DOCK_CORNER = "dock_corner"
        const val KEY_ICON_ROUNDING = "launcher_icon_rounding"
        const val KEY_FOLDER_ROUNDING = "launcher_folder_rounding"
        const val KEY_DOCK_INSET = "dock_inset"
        const val KEY_DOCK_LIQUID_WIDTH = "dock_liquid_width"
        const val KEY_DOCK_LIQUID_DISTORTION = "dock_liquid_distortion"
        const val KEY_PHOTO_WIDGET_BLUR = "photo_widget_blur"
        const val KEY_COLOR_DEPTH_ENABLED = "blur_color_depth_enabled"
        const val KEY_COLOR_DEPTH_BITS = "blur_color_depth_bits"
        const val KEY_COLOR_DEPTH_STAGE = "blur_color_depth_stage"
        const val KEY_DISABLE_EDGE_OPTIMIZATION = "disable_edge_optimization"
        const val KEY_OPTIMIZE_MINI_ICONS = "optimize_folder_mini_icons"
        /** Local UI preference of the settings app; never sent to the launcher or exported in presets. */
        const val KEY_MD3_UI = "ui_md3"
        const val KEY_PHOTO_WIDGET_TINT = "photo_widget_tint"
        const val KEY_PHOTO_WIDGET_LIQUID_WIDTH = "photo_widget_liquid_width"
        const val KEY_PHOTO_WIDGET_LIQUID_DISTORTION = "photo_widget_liquid_distortion"
        const val KEY_FOLDER_ICONS_BLUR_ENABLED = "folder_icons_blur_enabled"
        const val KEY_PHOTO_WIDGET_OPACITY = "photo_widget_opacity"
        const val KEY_BLUR_VIBRANCY = "blur_vibrancy"
        const val KEY_BLUR_SATURATION = "blur_saturation"
        const val KEY_BLUR_LIGHTENING = "blur_lightening"
        const val KEY_BLUR_RADIUS_ENABLED = "blur_radius_enabled"
        const val KEY_BLUR_LOCATIONS_ENABLED = "blur_locations_enabled"
        const val KEY_BG_OPACITY = "bg_opacity"
        const val KEY_BLUR_ENABLED = "blur_enabled"
        const val KEY_FOLDER_BLUR_ENABLED = "folder_blur_enabled"
        const val KEY_DRAWER_BLUR_ENABLED = "drawer_blur_enabled"
        const val KEY_BLUR_RADIUS = "blur_radius"
        const val KEY_BLUR_MODE = "blur_mode"
        const val KEY_BLUR_STYLE = "blur_style"
        const val KEY_BLUR_QUALITY = "blur_quality"
        const val KEY_LIQUID_WIDTH = "liquid_width"
        const val KEY_LIQUID_DISTORTION = "liquid_distortion"
        const val BLUR_STYLE_FROSTED = 0
        const val BLUR_STYLE_LIQUID = 1
        const val KEY_LIVE_FPS = "live_blur_fps"
        const val KEY_IDLE_PAUSE = "idle_pause"
        const val KEY_GLYPH_STROKE_WIDTH = "glyph_stroke_width"
        const val KEY_GLYPH_STROKE_BRIGHTNESS = "glyph_stroke_brightness"
        const val KEY_GLYPH_STROKE = "glyph_stroke"
        const val KEY_GLYPH_STROKE_OPACITY = "glyph_stroke_opacity"
        const val KEY_ICON_STROKE = "icon_stroke"
        const val KEY_STROKE_OPACITY = "stroke_opacity"
        const val KEY_GRADIENT_OPACITY = "gradient_opacity"
        const val KEY_DESIGN_ENABLED = "design_enabled"
        const val KEY_VOLUME_ENABLED = "volume_enabled"

        const val BLUR_MODE_WALLPAPER = 0
        const val BLUR_MODE_LIVE = 1
    }
}
