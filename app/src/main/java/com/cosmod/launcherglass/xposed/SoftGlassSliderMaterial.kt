package com.cosmod.launcherglass.xposed

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import androidx.annotation.RequiresApi
import com.cosmod.launcherglass.ui.SoftGlassSettings.Parameter
import com.cosmod.launcherglass.ui.SoftGlassSettings.Profile
import com.cosmod.launcherglass.util.GlassLogger
import java.util.WeakHashMap

/** Shares one live backdrop for tracks that the OEM draws through its older blur wrapper. */
@RequiresApi(33)
internal class SoftGlassSliderMaterial(context: Context) {
    private val screen = RectF()
    private val local = RectF()
    private val matrix = Matrix()
    private val location = IntArray(2)
    private val origin = FloatArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val visible: (View) -> Boolean = { it.isShown && it.windowVisibility == View.VISIBLE }
    private val plates = WeakHashMap<Drawable, SoftGlassShader.Plate>()
    private val visibleTargets = WeakHashMap<View, SoftGlassPanelTargets.Kind>()
    private val backdrop = ShadeBackdrop(context, View::postInvalidateOnAnimation, {
        plates.values.forEach(SoftGlassShader.Plate::clearImage)
        visibleTargets.clear()
    }) { error ->
        unavailable = true
        clear()
        GlassLogger.e("SoftGlass", "Slider capture unavailable; native tracks retained", error)
    }
    private var unavailable = false
    private var drawingUnderlay = false
    private val drawn = mutableSetOf<Float>()

    fun clear() { backdrop.clear() }

    fun diagnostics() = backdrop.diagnostics()

    fun hasVisibleTilt(active: (SoftGlassPanelTargets.Kind) -> Boolean) =
        visibleTargets.any { (view, kind) -> visible(view) && active(kind) }

    fun draw(canvas: Canvas, native: Drawable, view: View, profile: Profile,
        target: SoftGlassPanelTargets.Owner, dark: Boolean, lightX: Float, lightY: Float,
        tileColor: Int = 0, selection: Float = 0f, tileFilter: ColorFilter? = null,
        underlay: Drawable? = null,
    ): Boolean {
        val kind = target.kind
        val radius = target.cornerRadius(native)
        val role = kind.role
        val selectedTile = selection > 0f
        val alpha = if (selectedTile) Color.alpha(tileColor) else native.alpha
        if (!canvas.isHardwareAccelerated || !view.isAttachedToWindow || !visible(view) ||
            native.bounds.isEmpty || alpha <= 0 && (!selectedTile || selection >= 1f) || unavailable && !selectedTile
        ) return false
        local.set(native.bounds)
        matrix.reset()
        view.transformMatrixToGlobal(matrix)
        screen.set(local)
        matrix.mapRect(screen)
        origin.fill(0f)
        matrix.mapPoints(origin)
        view.getLocationOnScreen(location)
        screen.offset(location[0] - origin[0], location[1] - origin[1])
        if (screen.isEmpty) return false
        visibleTargets[view] = kind
        val metrics = view.resources.displayMetrics
        val frame = if (unavailable) null else backdrop.frameFor(view, screen, (112 * metrics.density).toInt(),
            visible, kind == SoftGlassPanelTargets.Kind.SEEK_TRACK, retainOnMiss = selectedTile || drawingUnderlay)
        val sample = frame?.takeUnless { it.image.isRecycled }
        if (!selectedTile && (sample == null || screen.top < sample.area.top || screen.bottom > sample.area.bottom ||
                screen.left < sample.area.left && sample.area.left > 0 ||
                screen.right > sample.area.right && sample.area.right < metrics.widthPixels)
        ) return false
        val w = local.width()
        val h = local.height()
        val left = local.left
        val top = local.top
        val edge = minOf(w, h)
        val corner = (if (radius > 0f) radius else edge * when (kind) {
            SoftGlassPanelTargets.Kind.NOTIFICATION -> .22f
            SoftGlassPanelTargets.Kind.CONTROL_TILE -> .28f
            else -> .5f
        }).coerceAtMost(edge * .5f)
        val optics = plates.getOrPut(native) { SoftGlassShader.Plate() }.apply {
            apply(profile, role, dark, metrics, lightX, lightY)
            if (sample == null) clearImage() else {
                matrix.setScale(sample.area.width() * w / (sample.image.width * screen.width()),
                    sample.area.height() * h / (sample.image.height * screen.height()))
                matrix.postTranslate((sample.area.left - screen.left) * w / screen.width(),
                    (sample.area.top - screen.top) * h / screen.height())
                bindImage(sample.image, matrix)
            }
            setShape(w, h, corner)
            setTileFill(tileColor, selection, if (selectedTile) profile[Parameter.STRENGTH] else 0f,
                if (selectedTile && selection < 1f && !target.nativeMask) native.alpha else 0)
        }
        val stockPath = target.path(native)?.takeUnless { it.isEmpty }
        if (underlay != null) {
            drawingUnderlay = true
            try {
                underlay.draw(canvas)
            } finally {
                drawingUnderlay = false
            }
        }
        val save = canvas.save()
        try {
            if (stockPath != null) canvas.clipPath(stockPath)
            canvas.translate(left, top)
            paint.shader = optics.shader
            paint.color = if (selectedTile) tileColor else Color.WHITE
            paint.colorFilter = tileFilter
            paint.alpha = if (selectedTile) 255 else (alpha * profile[Parameter.STRENGTH]).toInt()
            if (stockPath != null) canvas.drawRect(0f, 0f, w, h, paint)
            else canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)
        } finally {
            paint.shader = null
            paint.colorFilter = null
            canvas.restoreToCount(save)
        }
        if (drawn.add(role)) GlassLogger.i("SoftGlass", "Panel material applied: role=$role")
        return true
    }
}
