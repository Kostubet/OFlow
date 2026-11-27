package com.cosmod.launcherglass.xposed

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.annotation.RequiresApi
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.OpticalSettings
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.WallpaperHelper
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Category glass samples a shared texture and composites through the stock card silhouette. */
@RequiresApi(33)
internal object DrawerGlass {
    private const val TAG = "DrawerGlass"
    private val main = Handler(Looper.getMainLooper())
    private val cards = WeakHashMap<View, Card>()
    private var reportedCategory = false
    @Volatile private var categoryStyle: GlassStyle? = null
    val categoriesEnabled get() = categoryStyle != null
    private val visibleBounds = Rect()

    private class Card {
        val bounds = RectF()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val location = IntArray(2)
        val crop = RectF()
        val sampleMatrix = Matrix()
        var mask: Shader? = null
        var lens: LiquidGlassShader? = null
        val appliedCrop = RectF()
        var image: Bitmap? = null
        var imageShader: Shader? = null
        var composite: Shader? = null
        var corner = -1f
        var smooth = false
        val outline = Outline()
        val outlineRect = Rect()
    }

    private class CategoryContract(
        val circle: Field,
        val blurDrawable: Field,
        val blurBounds: Field,
        val tablet: Field,
        val iconWidth: Field,
        val startPadding: Field,
        val columns: Method,
        val padding: Method,
        val radius: Method,
        val smoothDraw: Method?,
    )

    fun update(settings: Bundle, enabled: Boolean) {
        val next = if (enabled && settings.getBoolean(FeatureSections.key("DRAWER_FOLDERS"))) {
            fun number(key: String) = settings.getInt(key, OpticalSettings.integers.getValue(key))
                .coerceIn(0, OpticalSettings.maximum(key))
            val scope = GlassEngineSettings.DRAWER_FOLDERS
            GlassStyle(
                liquid = number("drawer_folders_glass_style") == 1,
                width = number("drawer_folders_glass_width"),
                distortion = number("drawer_folders_glass_distortion"),
                radius = number("drawer_folders_glass_blur"),
                opacity = number("drawer_folders_glass_opacity"),
                filter = null,

                surfaceScope = GlassSurface.DRAWER_FOLDERS,
                dispersion = number("drawer_folders_glass_dispersion"),
                newEngine = settings.getBoolean(scope) && !settings.getBoolean(GlassEngineSettings.softKey(scope)),
                engineOptics = GlassEngineSettings.optics(settings, scope),
            )
        } else null
        if (categoryStyle == next) return
        categoryStyle = next
        main.post {
            if (categoryStyle == null) WallpaperHelper.clearDrawerBackdrop()
            for (view in cards.keys) if (view.isAttachedToWindow) view.invalidate()
            if (categoryStyle == null) cards.clear()
        }
    }

    fun invalidateCards() {
        if (!categoriesEnabled) return
        for (view in cards.keys) {
            if (view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(visibleBounds)) view.invalidate()
        }
    }

    fun install(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val category = loader.loadClass("com.android.launcher3.allapps.OplusCategoryIconContainer")
            val dimensions = loader.loadClass("com.android.launcher3.allapps.CategoryIconDimenManager")
            fun field(name: String) = category.getDeclaredField(name).apply { isAccessible = true }
            val access = CategoryContract(
                field("mNeedCircleBg"),
                field("mBlurDrawable"),
                field("mBlurRect"),
                field("mIsSupportNewTabletLayout"),
                field("mIconWidth"),
                field("mStartPadding"),
                category.getDeclaredMethod("getColumn").apply { isAccessible = true },
                dimensions.getDeclaredMethod("getCategoryFolderPaddingStart", Resources::class.java),
                dimensions.getDeclaredMethod("getCategoryBgRadius", Resources::class.java),
                runCatching {
                    loader.loadClass("com.android.launcher3.util.SmoothRoundedManager").getDeclaredMethod(
                        "createSmoothCanvas", Canvas::class.java, RectF::class.java,
                        Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Paint::class.java,
                        Float::class.javaPrimitiveType,
                    )
                }.getOrNull(),
            )
            val draw = category.getDeclaredMethod("onDraw", Canvas::class.java)
            XposedBridge.hookMethod(draw, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val style = categoryStyle ?: return
                    val canvas = param.args[0] as Canvas
                    if (param.hasThrowable() || !canvas.isHardwareAccelerated) return
                    val view = param.thisObject as View
                    runCatching { drawCategory(canvas, view, access, style) }.onFailure {
                        GlassLogger.limited(TAG, "category-draw") { "Using stock category background: ${it.message}" }
                    }
                }
            })
            // The recycler moves child display lists without redrawing them.
            val list = runCatching {
                loader.loadClass("androidx.recyclerview.widget.RecyclerView")
                    .getDeclaredMethod("dispatchOnScrolled", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            }.getOrNull()
            if (list != null) XposedBridge.hookMethod(list, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!categoriesEnabled || (param.args[0] == 0 && param.args[1] == 0)) return
                    val view = param.thisObject as? View ?: return
                    if (IconGlassHook.isDrawerIcon(view)) invalidateCards()
                }
            })
            GlassLogger.i(TAG, "Category background contract loaded")
        }.onFailure {
            GlassLogger.limited(TAG, "category-contract") { "Stock category kept: ${it.message}" }
        }
    }

    private fun drawCategory(canvas: Canvas, view: View, access: CategoryContract, style: GlassStyle): Boolean {
        if (view.width <= 0 || view.height <= 0 || !view.isAttachedToWindow) return false
        val card = cards.getOrPut(view, ::Card)
        val circle = access.circle.getBoolean(view)
        val tablet = !circle && access.tablet.getBoolean(view)
        val native = access.blurDrawable.get(view) as? Drawable
        val nativeBounds = (access.blurBounds.get(view) as? Rect)?.takeIf { native != null && !it.isEmpty }
        val inset = if (nativeBounds != null) nativeBounds.left.toFloat() else if (tablet) {
            val columns = (access.columns.invoke(view) as Number).toInt()
            val pad = (view.width - access.iconWidth.getInt(view) * columns - view.paddingStart * 2) / 2
            access.startPadding.setInt(view, pad)
            pad.toFloat()
        } else {
            (access.padding.invoke(null, view.resources) as Number).toInt() / 2f
        }
        val localTop = nativeBounds?.top?.toFloat() ?: 0f
        val width = nativeBounds?.width() ?: (view.width - 2 * inset).toInt()
        val height = nativeBounds?.height() ?: view.height
        if (width <= 0 || height <= 0 || canvas.quickReject(inset, localTop, inset + width, localTop + height)) return false
        val metrics = view.resources.displayMetrics
        val blur = style.engineOptics.blur
        val image = WallpaperHelper.getDrawerBackdrop(view.context, style.radius * metrics.density, blur.opacity)
        if (image == null) return false
        val edge = minOf(width, height)
        // Use the compositor's bounds and round-rect when native window blur is
        // active. The smooth path belongs to the launcher's paint fallback.
        card.outline.setEmpty()
        native?.getOutline(card.outline)
        val outlineRadius = card.outline.radius.takeIf {
            it >= 0f && card.outline.getRect(card.outlineRect) && card.outlineRect == nativeBounds
        }
        val fallbackRadius = if (circle) edge / 2f else
            (access.radius.invoke(null, view.resources) as Number).toFloat()
        val corner = (outlineRadius ?: fallbackRadius).coerceIn(0f, edge / 2f)
        val smooth = nativeBounds == null && !circle && access.smoothDraw != null
        val bounds = card.bounds
        if (card.mask == null || bounds.width() != width.toFloat() || bounds.height() != height.toFloat() ||
            card.corner != corner || card.smooth != smooth) {
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
            card.paint.color = Color.WHITE
            val maskCanvas = Canvas(bitmap)
            if (smooth) access.smoothDraw?.invoke(null, maskCanvas, bounds, corner, corner, card.paint, 3f)
            else maskCanvas.drawRoundRect(bounds, corner, corner, card.paint)
            card.mask = GlassGeometry.wallpaperShader(bitmap)
            card.appliedCrop.setEmpty()
            card.composite = null
            card.corner = corner
            card.smooth = smooth
        }
        val mask = card.mask ?: return false
        view.getLocationOnScreen(card.location)
        val left = card.location[0] + inset
        val top = card.location[1] + localTop
        card.crop.set(left, top, left + width, top + height)
        WallpaperFootprint.source(image, metrics.widthPixels, metrics.heightPixels, card.crop, card.crop)
        val paint = card.backdropPaint
        val lens = if (style.liquid && PrefsHelper.gpuEffects) {
            card.lens ?: LiquidGlassShader.create().also { card.lens = it }
        } else null
        if (lens != null) {
            paint.shader = lens.update(image, mask, card.crop, width, height, style.backdropFilter, corner / edge, style)
            paint.colorFilter = null
        } else {
            if (card.image !== image) {
                card.image = image
                card.imageShader = GlassGeometry.wallpaperShader(image)
                card.appliedCrop.setEmpty()
                card.composite = null
            }
            val source = checkNotNull(card.imageShader)
            if (card.appliedCrop != card.crop) {
                card.sampleMatrix.setRectToRect(card.crop, bounds, Matrix.ScaleToFit.FILL)
                source.setLocalMatrix(card.sampleMatrix)
                card.appliedCrop.set(card.crop)
            }
            paint.shader = card.composite ?: ComposeShader(source, mask, PorterDuff.Mode.DST_IN).also { card.composite = it }
            paint.colorFilter = style.backdropFilter
        }
        if (!reportedCategory) {
            reportedCategory = true
            GlassLogger.i(TAG, "Category lens composited over native drawer material")
        }
        val saved = canvas.save()
        try {
            canvas.translate(inset, localTop)
            paint.alpha = 80
            canvas.drawRect(bounds, paint)
            if (style.opacity > 0) {
                val night = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
                card.paint.shader = mask
                card.paint.colorFilter = if (night) DARK_TINT else LIGHT_TINT
                card.paint.alpha = 255 * style.opacity / 100
                canvas.drawRect(bounds, card.paint)
                card.paint.shader = null
                card.paint.colorFilter = null
            }
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    private val DARK_TINT = PorterDuffColorFilter(0xff141414.toInt(), PorterDuff.Mode.SRC_IN)
    private val LIGHT_TINT = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
}
