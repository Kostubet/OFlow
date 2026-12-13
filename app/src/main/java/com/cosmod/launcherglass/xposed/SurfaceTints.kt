package com.cosmod.launcherglass.xposed
import android.graphics.*
import android.os.Bundle
import com.cosmod.launcherglass.ui.SurfaceTintSettings as Keys
import com.cosmod.launcherglass.util.ColorToneMath
import com.cosmod.launcherglass.util.IconPalette
/** Immutable colors rebuilt only when preferences/wallpaper change; no per-frame HSV allocation. */
internal object SurfaceTints {
    data class Tint(val color:Int,val opacity:Int) {
        val argb get() = (color and 0x00ffffff) or ((opacity * 255 / 100) shl 24)
    }
    @Volatile private var profiles=emptyMap<Int,Tint>()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    fun followsWallpaper(bundle:Bundle)=Keys.surfaces.any {bundle.getBoolean(Keys.key(it,"enabled")) && bundle.getBoolean(Keys.key(it,"wallpaper"))}
    fun update(bundle:Bundle,tone:IconPalette.WallpaperTone?=null):Boolean {
        val previous=profiles
        profiles=Keys.surfaces.mapNotNull { surface ->
            read(bundle, surface, tone)?.let { surface to it }
        }.toMap()
        return profiles!=previous
    }

    fun read(bundle: Bundle, surface: Int, tone: IconPalette.WallpaperTone?): Tint? {
        fun key(field: String) = Keys.key(surface, field)
        if (surface !in Keys.surfaces || !bundle.getBoolean(key("enabled"))) return null
        fun value(field: String) = bundle.getInt(key(field), Keys.integers.getValue(key(field)))
        return Tint(
            color(value("hue"), value("saturation"), value("brightness"), value("lightness"),
                tone.takeIf { bundle.getBoolean(key("wallpaper")) }),
            value("opacity").coerceIn(0, 100),
        )
    }

    fun get(surface:Int)=profiles[surface]
    fun color(hue: Int, saturation: Int, brightness: Int, lightness: Int, tone: IconPalette.WallpaperTone? = null): Int {
        val resolvedHue = tone?.hue ?: hue
        val resolvedSaturation = tone?.saturationAt(saturation) ?: saturation
        val hsv = ColorToneMath.hsv(resolvedHue, resolvedSaturation, brightness)
        return ColorToneMath.argb(Color.HSVToColor(hsv), lightness)
    }
    fun draw(canvas:Canvas,path:Path,bounds:RectF,surface:Int,alpha:Float=1f){
        val tint=get(surface) ?: return
        paint.color=tint.color;paint.alpha=(tint.opacity*2.55f*alpha).toInt().coerceIn(0,255)
        canvas.drawPath(path,paint)
    }
    fun draw(canvas:Canvas,bounds:RectF,radius:Float,surface:Int,alpha:Float=1f){
        val tint=get(surface) ?: return
        paint.color=tint.color;paint.alpha=(tint.opacity*2.55f*alpha).toInt().coerceIn(0,255)
        canvas.drawRoundRect(bounds,radius,radius,paint)
    }
}
