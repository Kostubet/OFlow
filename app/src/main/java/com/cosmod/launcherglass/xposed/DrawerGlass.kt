package com.cosmod.launcherglass.xposed

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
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
    private var cardInvalidationPosted = false
    private val clearCardInvalidation = Choreographer.FrameCallback { cardInvalidationPosted = false }

    private class Card(val radiusId: Int) {
        val bounds = RectF()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val location = IntArray(2)
        val crop = RectF()
        val sampleMatrix = Matrix()
        val silhouette = Path()
        var lens: LiquidGlassShader? = null
        val appliedCrop = RectF()
        var image: Bitmap? = null
        var imageShader: Shader? = null
        var corner = -1f
        var smooth = false
        val outline = Outline()
        val outlineRect = Rect()
    }

    private class CategoryContract(
        val circle: Field,
        val blurDrawable: Field?,
        val blurBounds: Field?,
        val tablet: Field?,
        val iconWidth: Field?,
        val columns: Method?,
        val padding: Method,
        val legacyRadius: Method?,
    )

    fun update(settings: Bundle, enabled: Boolean, tone: com.cosmod.launcherglass.util.IconPalette.WallpaperTone?) {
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
                plateColor = MenuAppearance.tint(settings, "drawer_folders_glass_", tone),
                menuCornerPercent = settings.getInt("drawer_folders_glass_corner", -1).coerceIn(-1, 50),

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
        if (!categoriesEnabled || cards.isEmpty() || cardInvalidationPosted) return
        cardInvalidationPosted = true
        Choreographer.getInstance().postFrameCallback(clearCardInvalidation)
        for (view in cards.keys) {
            if (view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(visibleBounds)) {
                view.postInvalidateOnAnimation()
            }
        }
    }

    fun install(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val category = loader.loadClass("com.android.launcher3.allapps.OplusCategoryIconContainer")
            val dimensions = loader.loadClass("com.android.launcher3.allapps.CategoryIconDimenManager")
            fun field(name: String) = category.getDeclaredField(name).apply { isAccessible = true }
            fun optionalField(name: String) = runCatching { field(name) }.getOrNull()
            val access = CategoryContract(
                field("mNeedCircleBg"),
                optionalField("mBlurDrawable"),
                optionalField("mBlurRect"),
                optionalField("mIsSupportNewTabletLayout"),
                optionalField("mIconWidth"),
                runCatching { category.getDeclaredMethod("getColumn").apply { isAccessible = true } }.getOrNull(),
                dimensions.getDeclaredMethod("getCategoryFolderPaddingStart", Resources::class.java),
                runCatching { dimensions.getDeclaredMethod("getCategoryBgRadius", Resources::class.java) }.getOrNull(),
            )
            val draw = category.getDeclaredMethod("onDraw", Canvas::class.java)
            val nativeDraw = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val style = categoryStyle ?: return
                    val drawable = param.thisObject as Drawable
                    val view = drawable.callback as? View ?: return
                    if (!category.isInstance(view) || view.background !== drawable) return
                    val canvas = param.args[0] as Canvas
                    if (canvas.isHardwareAccelerated && renderCard(canvas, view, access, style)) {
                        param.result = null
                    }
                }
            }
            val backgroundMethods = HashSet<Method>()
            // BlurTransitionDrawable is abstract on current ColorOS. The installed View background
            // supplies the concrete draw method and can differ between blur backends.
            val update = category.getDeclaredMethod("updateBlurBackground", Boolean::class.javaPrimitiveType)
            XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val view = param.thisObject as View
                    val background = view.background ?: return
                    runCatching {
                        val method = background.javaClass.getMethod("draw", Canvas::class.java)
                        if (method !in backgroundMethods) {
                            XposedBridge.hookMethod(method, nativeDraw)
                            backgroundMethods.add(method)
                        }
                    }.onFailure {
                        GlassLogger.limited(TAG, "category-background") { "Using stock category background: ${it.message}" }
                    }
                }
            })
            XposedBridge.hookMethod(draw, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as View
                    val canvas = param.args[0] as Canvas
                    val style = categoryStyle ?: return
                    if (!canvas.isHardwareAccelerated || view.background != null) return
                    if (!renderCard(canvas, view, access, style)) return
                    // Retain the native onDraw bookkeeping, including the tablet inset.
                    param.setObjectExtra("cpiCategoryClip", canvas.save())
                    canvas.clipRect(0, 0, 0, 0)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val save = param.getObjectExtra("cpiCategoryClip") as? Int ?: return
                    (param.args[0] as Canvas).restoreToCount(save)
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

    private fun renderCard(canvas: Canvas, view: View, access: CategoryContract, style: GlassStyle): Boolean =
        runCatching { drawCategory(canvas, view, access, style) }.getOrElse {
            GlassLogger.limited(TAG, "category-draw") { "Using stock category background: ${it.message}" }
            false
        }

    private fun drawCategory(canvas: Canvas, view: View, access: CategoryContract, style: GlassStyle): Boolean {
        if (view.width <= 0 || view.height <= 0 || !view.isAttachedToWindow) return false
        val card = card(view)
        val circle = access.circle.getBoolean(view)
        val tablet = !circle && access.tablet?.getBoolean(view) == true
        val native = access.blurDrawable?.get(view) as? Drawable
        val nativeBounds = (access.blurBounds?.get(view) as? Rect)?.takeIf { native != null && !it.isEmpty }
        val inset = if (nativeBounds != null) nativeBounds.left.toFloat() else if (tablet &&
            access.columns != null && access.iconWidth != null
        ) {
            val columns = (access.columns.invoke(view) as Number).toInt()
            ((view.width - access.iconWidth.getInt(view) * columns - view.paddingStart * 2) / 2f).coerceAtLeast(0f)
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
        val corner = resolveSilhouette(card, view, access, native, nativeBounds, width, height, style.menuCornerPercent)
        val bounds = card.bounds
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
            paint.shader = lens.update(image, opaqueMask, card.crop, width, height, style.backdropFilter, corner / edge, style)
            paint.colorFilter = null
        } else {
            if (card.image !== image) {
                card.image = image
                card.imageShader = GlassGeometry.wallpaperShader(image)
                card.appliedCrop.setEmpty()
            }
            val source = checkNotNull(card.imageShader)
            if (card.appliedCrop != card.crop) {
                card.sampleMatrix.setRectToRect(card.crop, bounds, Matrix.ScaleToFit.FILL)
                source.setLocalMatrix(card.sampleMatrix)
                card.appliedCrop.set(card.crop)
            }
            paint.shader = source
            paint.colorFilter = style.backdropFilter
        }
        if (!reportedCategory) {
            reportedCategory = true
            GlassLogger.i(TAG, "Category lens rendered as the card background")
        }
        val saved = canvas.save()
        try {
            canvas.translate(inset, localTop)
            canvas.drawPath(card.silhouette, paint)
            if (style.opacity > 0) {
                val night = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
                card.paint.color = style.plateColor ?: if (night) 0xff141414.toInt() else Color.WHITE
                card.paint.alpha = 255 * style.opacity / 100
                canvas.drawPath(card.silhouette, card.paint)
            }
            EdgeLight.drawPath(canvas, card.silhouette, bounds, view, 1f, com.cosmod.launcherglass.ui.EdgeSettings.drawerFolders)
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    private fun card(view: View) = cards.getOrPut(view) {
        Card(view.resources.getIdentifier("category_bg_radius_corner", "dimen", view.context.packageName))
    }

    private fun resolveSilhouette(card: Card, view: View, access: CategoryContract, native: Drawable?,
        nativeBounds: Rect?, width: Int, height: Int, cornerPercent: Int): Float {
        val circle = access.circle.getBoolean(view)
        val maxRadius = minOf(width, height) / 2f
        card.outline.setEmpty()
        native?.getOutline(card.outline)
        // BlurTransitionDrawable can expose a rectangular outline for a rounded plate.
        val outlineRadius = card.outline.radius.takeIf {
            it.isFinite() && it > 0f && card.outline.getRect(card.outlineRect) && card.outlineRect == nativeBounds
        }
        val resources = view.resources
        val fallback = if (card.radiusId != 0) resources.getDimensionPixelSize(card.radiusId).toFloat()
            else (access.legacyRadius?.invoke(null, resources) as? Number)?.toFloat() ?: 0f
        val corner = if (cornerPercent >= 0) maxRadius * cornerPercent / 50f else if (circle) maxRadius else
            (outlineRadius ?: fallback.takeIf { it > 0f } ?: 24f * resources.displayMetrics.density)
                .coerceAtMost(maxRadius)
        val smooth = nativeBounds == null && !circle
        val bounds = card.bounds
        if (bounds.width() != width.toFloat() || bounds.height() != height.toFloat() ||
            card.corner != corner || card.smooth != smooth) {
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            card.silhouette.rewind()
            if (smooth) com.cosmod.launcherglass.ui.onextbox.addOplusSmoothRoundRect(
                card.silhouette, bounds, corner, 3f,
            )
            if (card.silhouette.isEmpty) card.silhouette.addRoundRect(bounds, corner, corner, Path.Direction.CW)
            card.appliedCrop.setEmpty()
            card.corner = corner
            card.smooth = smooth
        }
        return corner
    }

    // Canvas supplies the silhouette for both the refracted texture and tint.
    private val opaqueMask by lazy {
        GlassGeometry.wallpaperShader(Bitmap.createBitmap(intArrayOf(Color.WHITE), 1, 1, Bitmap.Config.ARGB_8888))
    }
}
