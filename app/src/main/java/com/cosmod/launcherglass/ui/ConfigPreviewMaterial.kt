package com.cosmod.launcherglass.ui

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import com.cosmod.launcherglass.util.IconPalette

internal enum class ConfigPreviewSurface {
    ICONS, FOLDERS, PHOTO, DOCK, BANNERS, LIVE, VOLUME, LOCKSCREEN, GLASS,
}

internal fun applyConfigPreviewMaterial(
    context: Context,
    preview: GlassPreview,
    screen: ConfigPreviewSurface,
    bundle: Bundle,
    dark: Boolean,
    nativeIconDark: Boolean,
    lockPreviewSurface: LockscreenSettings.Surface = LockscreenSettings.Surface.NOTIFICATIONS,
    preloadedTone: IconPalette.WallpaperTone? = null,
): Boolean? {
    GlobalGlassSettings.apply(bundle)
    FeatureSections.apply(bundle)
    val wallpaperTone by lazy {preloadedTone ?: IconPalette.wallpaperTone(context)}
    val systemDark = IconPalette.isSystemDark(context.applicationContext)
    val appearance = DesktopAppearance.read(bundle, systemDark)
    if (screen == ConfigPreviewSurface.ICONS || screen == ConfigPreviewSurface.PHOTO) DesktopAppearance.apply(bundle, appearance, systemDark)
    val iconDark = if (screen == ConfigPreviewSurface.ICONS && appearance.mode !in setOf(DesktopAppearance.Mode.MANUAL, DesktopAppearance.Mode.STOCK))
        appearance.iconDark(systemDark) else nativeIconDark
    fun read(key:String):Int {
        if(bundle.containsKey(key))return bundle.getInt(key)
        val base=key.removePrefix("folder_")
        if(base!=key && base in FolderSettingsKeys.integers)return bundle.getInt(base,SettingsDefaults.integer(base))
        return SettingsDefaults.integer(key)
    }
    fun flag(key:String):Boolean {
        if(bundle.containsKey(key))return bundle.getBoolean(key)
        val base=key.removePrefix("folder_")
        if(base!=key && base in FolderSettingsKeys.booleans)return bundle.getBoolean(base,SettingsDefaults.boolean(base))
        return SettingsDefaults.boolean(key)
    }
    val enabled=flag(SettingsProvider.KEY_ENABLED) && bundle.getBoolean(FeatureSections.key(screen.name),true)
    val globalOpacity=GlobalGlassSettings.opacity(bundle)
    val material=when(screen){
        ConfigPreviewSurface.GLASS->GlassPreview.Material(enabled && flag(GlobalGlassSettings.ENABLED),
            read(GlobalGlassSettings.STYLE)>0,read(GlobalGlassSettings.BLUR),read(GlobalGlassSettings.OPACITY),
            read(GlobalGlassSettings.WIDTH),read(GlobalGlassSettings.DISTORTION),read(GlobalGlassSettings.DISPERSION),30)
        ConfigPreviewSurface.LOCKSCREEN->{
            val profile=LockscreenSettings.read(bundle,lockPreviewSurface)
            val round=if(profile.corner<0)30 else profile.corner
            val wide=lockPreviewSurface in setOf(LockscreenSettings.Surface.NOTIFICATIONS,LockscreenSettings.Surface.CAPSULE)
            GlassPreview.Material(enabled && profile.enabled,profile.liquid,profile.blur,profile.opacity,
                profile.width,profile.distortion,profile.dispersion,round,banner=wide,
                tiles=if(lockPreviewSurface==LockscreenSettings.Surface.PIN)3 else 1,
                saturation=profile.saturation,brightness=profile.backdropBrightness/2)
        }
        ConfigPreviewSurface.ICONS,ConfigPreviewSurface.FOLDERS->{
            val folders=screen==ConfigPreviewSurface.FOLDERS
            val own=folders && flag(FolderSettingsKeys.OWN)
            fun key(base:String)=if(own)FolderSettingsKeys.key(base) else base
            val tone=flag(key(SettingsProvider.KEY_BLUR_TONE_ENABLED))
            GlassPreview.Material(
                enabled && flag(if(folders)SettingsProvider.KEY_FOLDER_BLUR_ENABLED else SettingsProvider.KEY_BLUR_ENABLED),
                read(key(SettingsProvider.KEY_BLUR_STYLE))==1,
                read(key(SettingsProvider.KEY_BLUR_RADIUS)),
                if(tone)read(key(SettingsProvider.KEY_BG_OPACITY))else 0,
                read(key(SettingsProvider.KEY_LIQUID_WIDTH)),read(key(SettingsProvider.KEY_LIQUID_DISTORTION)),
                read(if(own)GlassDispersionSettings.FOLDERS else GlassDispersionSettings.ICONS),28,
                if(tone)read(key(SettingsProvider.KEY_BLUR_SATURATION))else 100,
                if(tone)read(key(SettingsProvider.KEY_BLUR_VIBRANCY))else 0,
                if(tone)read(key(SettingsProvider.KEY_BLUR_LIGHTENING))else 50,
                tiles=if(folders)1 else 3)
                .copy(plateColor=if(folders) (if(iconDark)0xff181818.toInt() else 0xffeeeeee.toInt()) else null,
                    iconPalette = if (folders || !enabled) null else {
                    val keys = SettingsProvider.colorKeys(iconDark)
                    val clear = read(SettingsProvider.KEY_ICON_APPEARANCE) == 0
                    val tone = wallpaperTone
                        ?.takeIf { !clear && flag(com.cosmod.launcherglass.util.IconPalette.FOLLOW_WALLPAPER) }
                    com.cosmod.launcherglass.util.IconPalette.from(read(SettingsProvider.KEY_COLOR_MODE),
                        tone?.hue ?: read(keys[0]), tone?.saturationAt(read(keys[1])) ?: read(keys[1]),
                        read(if (clear) SettingsProvider.KEY_CLEAR_BRIGHTNESS else keys[2]), iconDark, clear)
                        .withLogo(flag("icon_logo_tint"),read("icon_logo_hue"),read("icon_logo_saturation"),read("icon_logo_brightness"))
                })
        }
        ConfigPreviewSurface.DOCK->GlassPreview.Material(enabled && read("dock_style")>0,read("dock_style")==2,
            read("dock_blur"),read("dock_opacity"),read("dock_liquid_width"),read("dock_liquid_distortion"),
            read(GlassDispersionSettings.DOCK),read("dock_corner"),
            backgroundFilter=android.graphics.ColorMatrixColorFilter(com.cosmod.launcherglass.util.DockToneMatrix.values(
                read("dock_backdrop_saturation"),read("dock_backdrop_darkness"))))
        ConfigPreviewSurface.PHOTO->GlassPreview.Material(enabled && flag(SettingsProvider.KEY_PHOTO_WIDGET_BLUR),
            read(SettingsProvider.KEY_PHOTO_WIDGET_MATERIAL)==1,read("photo_widget_blur_radius"),
            read(SettingsProvider.KEY_PHOTO_WIDGET_OPACITY),read(SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_WIDTH),
            read(SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_DISTORTION),read(GlassDispersionSettings.PHOTOS),
            read(SettingsProvider.KEY_PHOTO_WIDGET_CORNER))
        ConfigPreviewSurface.VOLUME->GlassPreview.Material(enabled && flag("volume_glass_enabled"),read("volume_glass_style")==1,
            read("volume_glass_blur"),read("volume_glass_opacity"),read("volume_glass_width"),read("volume_glass_distortion"),
            read("volume_glass_dispersion"),50,brightness=50+read("volume_glass_brightness")/2,vertical=true,
            rimStrength=read("volume_glass_rim"),volumeHeight=read("volume_glass_height").coerceIn(60,160))
        ConfigPreviewSurface.LIVE,ConfigPreviewSurface.BANNERS->{
            val prefix=if(screen==ConfigPreviewSurface.LIVE)"island_glass_" else "banner_glass_"
            GlassPreview.Material(enabled && flag(prefix+"enabled"),bundle.getInt(prefix+"style", 1) == 1,read(prefix+"blur"),
                read(prefix+"opacity"),read(prefix+"width"),read(prefix+"distortion"),
                read(if(screen==ConfigPreviewSurface.LIVE)GlassDispersionSettings.ALERTS else GlassDispersionSettings.BANNERS),
                read(prefix+"corner"))
        }
        else->return null
    }
    val tintScope=when(screen){ConfigPreviewSurface.FOLDERS->1;ConfigPreviewSurface.DOCK->3;ConfigPreviewSurface.LIVE->5;ConfigPreviewSurface.VOLUME->13;ConfigPreviewSurface.LOCKSCREEN->lockPreviewSurface.edgeSurface;else->-1}
    val tintKey=SurfaceTintSettings.key(tintScope,"enabled")
    val tinted=if(tintScope>=0 && flag(tintKey)){
        fun key(field:String)=SurfaceTintSettings.key(tintScope,field)
        val tintTone=wallpaperTone?.takeIf {flag(key("wallpaper"))}
        material.copy(plateColor=com.cosmod.launcherglass.xposed.SurfaceTints.color(
            tintTone?.hue ?: read(key("hue")),tintTone?.saturationAt(read(key("saturation"))) ?: read(key("saturation")),
            read(key("brightness")),read(key("lightness"))),opacity=read(key("opacity")))
    }else if(screen==ConfigPreviewSurface.PHOTO && flag(SettingsProvider.KEY_PHOTO_WIDGET_TINT)){
        material.copy(plateColor=com.cosmod.launcherglass.xposed.SurfaceTints.color(read(WidgetSettings.HUE),
            read(WidgetSettings.TINT_SATURATION),read("photo_widget_tint_brightness"),read(WidgetSettings.LIGHTNESS)),
            opacity=100-read(WidgetSettings.TINT_TRANSPARENCY))
    }else if(screen==ConfigPreviewSurface.BANNERS && flag("banner_plate_enabled")){
        material.copy(plateColor=com.cosmod.launcherglass.xposed.SurfaceTints.color(read("banner_plate_hue"),
            read("banner_plate_saturation"),read("banner_plate_brightness"),read("banner_plate_lightness")),opacity=read("banner_plate_opacity"))
    }else material
    val finished=when(screen){
        ConfigPreviewSurface.ICONS->{
            val palette=tinted.iconPalette
            tinted.copy(backgroundFilter=palette?.let {com.cosmod.launcherglass.util.IconBackdropFilter.create(tinted.vibrancy,it)},
                iconPalette=palette?.copy(background=com.cosmod.launcherglass.util.PlateTone.iconSaturation(palette.background,tinted.saturation,null)))
        }
        ConfigPreviewSurface.FOLDERS->tinted.copy(backgroundFilter=if(tinted.saturation==100)null else android.graphics.ColorMatrixColorFilter(
            android.graphics.ColorMatrix().apply {setSaturation(tinted.saturation/100f)}))
        ConfigPreviewSurface.PHOTO->if(flag(SettingsProvider.KEY_PHOTO_WIDGET_TINT))tinted.copy(opacity=0,plateColor=null,
            backgroundFilter=com.cosmod.launcherglass.util.widgetTintFilter(read(WidgetSettings.HUE),read(WidgetSettings.TINT_SATURATION),
                read(WidgetSettings.LIGHTNESS),read(WidgetSettings.TINT_TRANSPARENCY),read("photo_widget_tint_brightness")))else tinted
        else->tinted
    }
    var result=when(screen){
        ConfigPreviewSurface.PHOTO->finished.copy(opacity=0,contentOpacity=read(SettingsProvider.KEY_PHOTO_WIDGET_OPACITY),
            fade=read(SettingsProvider.KEY_PHOTO_WIDGET_GLOW),fadeHeight=read(WidgetSettings.FADE_HEIGHT),
            fadeSmoothness=read(WidgetSettings.FADE_SMOOTHNESS),shade=read(SettingsProvider.KEY_PHOTO_WIDGET_SHADE),rimStrength=read(SettingsProvider.KEY_PHOTO_WIDGET_RIM))
        ConfigPreviewSurface.ICONS->finished.copy(iconScale=read("launcher_icon_size"), logoSize=if (enabled) read("icon_logo_size") else 100)
        ConfigPreviewSurface.BANNERS->{
            val tint=if(flag("banner_plate_enabled"))androidx.core.graphics.ColorUtils.setAlphaComponent(
                com.cosmod.launcherglass.xposed.SurfaceTints.color(read("banner_plate_hue"),read("banner_plate_saturation"),read("banner_plate_brightness"),read("banner_plate_lightness")),
                read("banner_plate_opacity")*255/100)else Color.TRANSPARENT
            val dark=read("banner_top_darkness")>=45 || if(Color.alpha(tint)>=164)androidx.core.graphics.ColorUtils.calculateLuminance(tint)<.32 else dark
            finished.copy(banner=true,opacity=read("banner_glass_opacity"),plateColor=if(dark)0xff121214.toInt() else 0xfff7f7f9.toInt(),
                plateTint=tint,plateFade=read("banner_plate_bottom_fade"),topDarkness=read("banner_top_darkness"),
                shadowStrength=read("banner_shadow_strength"),shadowSize=read("banner_shadow_size"),rimStrength=read("banner_glass_rim"),
                rimWidth=read("banner_rim_width"),rimSoftness=read("banner_rim_softness"))
        }
        else->finished
    }
    if (screen == ConfigPreviewSurface.FOLDERS) {
        preview.setLargeFolderMaterial(if (flag("large_folder_glass_own")) finished.copy(
            liquid = read("large_folder_glass_style") == 1,
            blur = read(GlassEngineSettings.key(GlassEngineSettings.LARGE_FOLDERS,GlassEngineSettings.Parameter.BLUR_RADIUS)),
            width = read("large_folder_glass_width"),
            distortion = read("large_folder_glass_strength"),
            opacity = read("large_folder_glass_opacity"),
        ) else null)
    }
    if(screen==ConfigPreviewSurface.PHOTO){
        val profile=com.cosmod.launcherglass.xposed.WidgetMaterialSettings.read(bundle,wallpaperTone)
        val active=enabled && profile.enabled
        result=result.copy(
            plateColor = if (active) profile.backgroundTint?.color ?: Color.WHITE else Color.WHITE,
            opacity = if (active) profile.backgroundTint?.opacity ?: globalOpacity else globalOpacity,
            backgroundFilter = if (active) profile.backdropFilter else null,
            widgetContentFilter = if (active) profile.tintFilter else null,
            contentOpacity = if (active) profile.opacity else 100,
            fade=if(active)profile.fade else 0,elementsFollowBackground=active && bundle.getBoolean("widget_elements_follow_background"),
            elementFilter=if(active && bundle.getBoolean("widget_logo_tint") && !bundle.getBoolean("widget_elements_follow_background"))android.graphics.ColorMatrixColorFilter(
                com.cosmod.launcherglass.util.WidgetElementTint.matrix(com.cosmod.launcherglass.xposed.SurfaceTints.color(
                    read("widget_logo_hue"),read("widget_logo_saturation"),read("widget_logo_brightness"),0),read("widget_logo_transparency")))else null)
    }
    val previewOptics = when(screen) {
        ConfigPreviewSurface.GLASS -> GlassEngineSettings.Optics(
            blur=GlassEngineSettings.Blur(opacity=read(GlobalGlassSettings.BLUR_OPACITY)),
            lensHeight=read(GlobalGlassSettings.LENS_HEIGHT),
            softWidth=read(GlobalGlassSettings.SOFT_WIDTH).takeIf {read(GlobalGlassSettings.STYLE)==2})
        ConfigPreviewSurface.LOCKSCREEN -> GlassEngineSettings.optics(bundle,lockPreviewSurface.key("new_engine"))
        else -> null
    }
    preview.configure(bundle,when(screen){ConfigPreviewSurface.ICONS->0;ConfigPreviewSurface.FOLDERS->1;ConfigPreviewSurface.PHOTO->2;ConfigPreviewSurface.DOCK->3;ConfigPreviewSurface.BANNERS->4;ConfigPreviewSurface.LIVE->5;ConfigPreviewSurface.VOLUME->13;ConfigPreviewSurface.LOCKSCREEN->lockPreviewSurface.edgeSurface;else->-1},previewOptics)
    preview.show(result)
    return if(screen==ConfigPreviewSurface.BANNERS)result.plateColor==0xff121214.toInt() else null
}
