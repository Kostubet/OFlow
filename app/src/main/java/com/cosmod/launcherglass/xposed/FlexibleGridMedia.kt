package com.cosmod.launcherglass.xposed

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.AbsSeekBar
import android.widget.TextView
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.FlexibleGridSettings.PlayerLayout
import com.cosmod.launcherglass.util.GlassLogger
import java.lang.reflect.Proxy
import java.lang.ref.WeakReference
import java.text.DecimalFormatSymbols
import java.util.WeakHashMap
import org.xmlpull.v1.XmlPullParser
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Reuses the current OEM player and its controller for every editor footprint. */
internal object FlexibleGridMedia {
    const val SPEC = "innerFake_media"

    class Players internal constructor(
        val contains: (View) -> Boolean,
        val contentLayer: (View) -> View?,
    )

    fun install(host: FlexibleGrid.Host, frame: Class<*>, shapes: List<Any>): Players {
        val int = Int::class.javaPrimitiveType!!
        val flag = Boolean::class.javaPrimitiveType!!
        val span = host.type("com.android.systemui.plugins.qs.SpanSizeInPlugin")
        val newSpan = span.getConstructor(int, int)
        val columns = span.gridMethod("getColSpan")
        val rows = span.gridMethod("getRowSpan")
        val element = host.type("com.oplus.systemui.separate.OplusSeparateQSManager\$SeparateQSHost\$bindQSElement\$2")
        val create = element.gridMethod("createView", span, flag, flag)
        val factory = host.type("com.oplus.systemui.separate.OplusSeparateQSManager\$QSMediaFactory")
        val build = factory.gridMethod("createQSMediaPanelView", Context::class.java, span)
        val normal = host.type("com.oplus.systemui.qs.media.OplusQsNormalMediaPanelView")
        val seekStyle = runCatching { PlayerSeekStyle(host.type("com.coui.appcompat.seekbar.COUIIntentSeekBar")) }
            .onFailure { error ->
                GlassLogger.limited(FlexibleGrid.TAG, "media_intent_seek_bar") { "Native media seek bar: $error" }
            }.getOrNull()
        val scope = ThreadLocal<Int>()
        host.scope(create, scope)
        host.hook(build, before = true) { hook ->
            if (scope.get() == null) return@hook
            val size = hook.args[1]
            if (columns.invoke(size) == 4 && rows.invoke(size) == 2) {
                // The old large XML lacks the current base player's buttons and required placeholders.
                // Change only the factory input: the caller retains the actual footprint as its cache key.
                hook.args[1] = newSpan.newInstance(2, 2)
            }
        }
        val contents = WeakHashMap<View, Content>()
        host.hook(create) { hook ->
            val view = hook.result as? View ?: return@hook
            if (!normal.isInstance(view)) return@hook
            if (view !in contents) contents[view] = Content(view, seekStyle)
        }
        host.refreshPlayerLayout = {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                for (view in contents.keys) view.requestLayout()
            }
        }
        for (type in listOf(host.edit("data.model.TileStaticConfig"), host.edit("data.model.TileConfig"))) {
            val spec = type.gridMethod("getTileSpec")
            host.hook(type.gridMethod("getSupportSizes")) { hook ->
                if (spec.invoke(hook.thisObject) == SPEC) hook.result = shapes
            }
        }

        val current = frame.gridMethod("getCurrInnerView")
        val base = host.edit("view.animation.deform.BaseDeformationAnimationController")
        val forDrag = base.getDeclaredField("isForDrag").apply { isAccessible = true }
        val controller = host.edit("view.animation.deform.MediaDeformationAnimationController")
        val target = base.gridMethod("getCurrTargetViewHost")
        val result = base.gridMethod("getComputeResult")
        val reset = result.returnType.gridMethod("reset")
        host.hook(controller.gridMethod("calculateAnimationStartAndEndView", int, int, int, int), before = true) { hook ->
            if (!forDrag.getBoolean(hook.thisObject) || target.invoke(hook.thisObject) !in contents) return@hook
            // The stock controller interpolates only 1x2 <-> 2x2. Reflow the live native children instead.
            val value = result.invoke(hook.thisObject)
            reset.invoke(value)
            hook.result = value
        }
        host.hook(controller.gridMethod("createShareTransitionProperties", ViewGroup::class.java, Map::class.java)) { hook ->
            if (forDrag.getBoolean(hook.thisObject) && hook.args[0] in contents) hook.result = emptyMap<Any, Any>()
        }
        host.hook(controller.gridMethod("squeezeOrStretch", int, int, int), before = true) { hook ->
            if (forDrag.getBoolean(hook.thisObject) && target.invoke(hook.thisObject) in contents) hook.result = null
        }
        val player = normal.superclass!!
        val editing = player.getDeclaredField("isEditMode").apply { isAccessible = true }
        val primaryColor = player.getDeclaredField("primaryColor80").apply { isAccessible = true }
        val mediaBackground = player.gridMethod("getTransitionDrawable")
        val light = mediaBackground.returnType.getDeclaredField("mediaLightDrawable").apply { isAccessible = true }
        val lightAlpha = WeakHashMap<Drawable, Int>()
        val lightPaint = light.type.getDeclaredField("paint").apply { isAccessible = true }
        val circleAnimator = runCatching { light.type.getDeclaredField("circleAnimator").apply { isAccessible = true } }
            .getOrNull()
        val nativeDraw = light.type.gridMethod("draw", Canvas::class.java)
        host.hook(nativeDraw, before = true) { hook ->
            val alpha = lightAlpha[hook.thisObject as Drawable] ?: return@hook
            // The wide, one-row card suppresses the stationary stripe, but track changes still use the stock pulse.
            if ((circleAnimator?.get(hook.thisObject) as? android.animation.ValueAnimator)?.isRunning == true) return@hook
            if (alpha == 0) {
                hook.result = null
                return@hook
            }
            val paint = lightPaint.get(hook.thisObject) as Paint
            hook.setObjectExtra("cpiMediaLightAlpha", paint.alpha)
            paint.alpha = paint.alpha * alpha / 255
        }
        host.cleanup(nativeDraw) { hook ->
            val alpha = hook.getObjectExtra("cpiMediaLightAlpha") as? Int ?: return@cleanup
            (lightPaint.get(hook.thisObject) as Paint).alpha = alpha
        }
        val nativeBackgrounds = WeakHashMap<View, WeakReference<Drawable>>()
        val spreadScale = WeakHashMap<Drawable, Float>()
        runCatching {
            val nativeParams = light.type.getDeclaredField("params").apply { isAccessible = true }
            val getParam = nativeParams.type.gridMethod("getParamValueByArray", String::class.java, int)
            val box = Float::class.javaObjectType
            val setSpeed = nativeParams.type.gridMethod("setCircleSpeed", box, box)
            val setCircle = light.type.declaredMethods.single { it.name == "setCircleParams" && it.parameterCount == 1 }
            val spread = mediaBackground.returnType.gridMethod("applySpreadLight", Float::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!)
            val position = player.gridMethod("getDiffusionPositionOffsets")
            val pair = position.returnType.getConstructor(Any::class.java, Any::class.java)
            host.avoidInlining(spread)
            host.avoidInlining(player.gridMethod("refreshMultiLightEffect", String::class.java, flag))
            host.hook(setCircle) { hook ->
                val scale = spreadScale[hook.thisObject] ?: return@hook
                val params = nativeParams.get(hook.thisObject)
                val speed = getParam.invoke(params, "u_circleArray", 2) as Float
                val wavelength = getParam.invoke(params, "u_circleArray", 3) as Float
                // Native mask distance already follows card width. Scale propagation and wavelength together
                // so the ColorOS pulse reaches the far edge while keeping its stock cadence.
                setSpeed.invoke(params, speed * scale, wavelength * scale)
            }
            host.hook(position) { hook ->
                val view = hook.thisObject as View
                if (host.playerLayout == PlayerLayout.CENTERED && contents[view]?.centeredArtworkShown() == true) {
                    hook.result = pair.newInstance(0f, 0f)
                }
            }
        }.onFailure { error -> GlassLogger.limited(FlexibleGrid.TAG, "media_light") { "Native media light: $error" } }
        fun layout(view: View, width: Int, height: Int, resize: ResizeLayout? = null) {
            val content = contents[view] ?: return
            val lighting = nativeBackgrounds[view]?.get()
                ?: (light.get(mediaBackground.invoke(view)) as? Drawable)?.also {
                    nativeBackgrounds[view] = WeakReference(it)
                }
            if (lighting != null) {
                val alpha = content.lightingAlpha(width, height)
                val scale = content.lightingScale(width, height)
                if (scale > 1f) spreadScale[lighting] = scale else spreadScale.remove(lighting)
                val old = if (alpha == 255) lightAlpha.remove(lighting) else lightAlpha.put(lighting, alpha)
                if ((old ?: 255) != alpha) lighting.invalidateSelf()
            }
            content.layout(
                view, width, height, host.playerLayout, editing.getBoolean(view),
                primaryColor.getInt(view), host.playerSeek, resize,
            )
        }
        val helper = host.edit("view.animation.deform.DragResizeHelper")
        val frameField = helper.getDeclaredField("cellHostView").apply { isAccessible = true }
        val helperView = helper.getDeclaredField("currHostView").apply { isAccessible = true }
        val liveSizes = WeakHashMap<View, ResizeLayout>()
        fun layoutCurrent(frameView: View) {
            val view = current.invoke(frameView) as? View ?: return
            val resize = liveSizes[frameView]
            layout(view, resize?.width ?: view.width, resize?.height ?: view.height, resize)
        }
        val start = helper.gridMethod("onActionDown", MotionEvent::class.java, ViewGroup::class.java,
            host.type("kotlin.jvm.functions.Function0"))
        host.hook(start) { hook ->
            if (hook.result != true) return@hook
            val view = hook.args[1] as View
            if (view !in contents) return@hook
            val frameView = frameField.get(hook.thisObject) as View
            liveSizes[frameView] = ResizeLayout(view.width, view.height, host.motion.animationsEnabled)
        }
        host.hook(frame.gridMethod("onLayout", flag, int, int, int, int)) { hook ->
            layoutCurrent(hook.thisObject as View)
        }
        host.hook(helper.gridMethod("onTouchEvent", MotionEvent::class.java)) { hook ->
            val action = (hook.args[0] as MotionEvent).actionMasked
            if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return@hook
            val frameView = frameField.get(hook.thisObject) as View
            val resize = liveSizes[frameView] ?: return@hook
            val view = helperView.get(hook.thisObject) as? View ?: return@hook
            layout(view, resize.width, resize.height, resize)
        }
        val resizeCallback = host.edit("view.deformation.DeformationFrameLayout\$dragResizeHelperCallback\$1")
        val resizeFrame = resizeCallback.getDeclaredField("this\$0").apply { isAccessible = true }
        host.hook(resizeCallback.gridMethod("onSizeChanged", int, int)) { hook ->
            val frameView = resizeFrame.get(hook.thisObject) as View
            val view = current.invoke(frameView) as? View ?: return@hook
            val width = hook.args[0] as Int
            val height = hook.args[1] as Int
            val resize = liveSizes[frameView]
            resize?.update(width, height)
            layout(view, width, height, resize)
        }
        host.hook(helper.gridMethod("access\$onEnd", helper)) { hook ->
            val frameView = frameField.get(hook.args[0]) as View
            if (liveSizes.remove(frameView) != null) frameView.requestLayout()
        }
        for (method in listOf("onDetachedFromWindow", "onRecycled")) {
            host.hook(frame.gridMethod(method), before = true) { hook -> liveSizes.remove(hook.thisObject as View) }
        }
        val controllerGetter = player.gridMethod("getMediaController")
        val mediaData = host.type("com.android.systemui.media.controls.shared.model.MediaData")
        val packageName = mediaData.gridMethod("getPackageName")
        val artwork = mediaData.gridMethod("getArtwork")
        host.hook(player.gridMethod("bindMediaDataInner", mediaData, String::class.java)) { hook ->
            val view = hook.thisObject as View
            val content = contents[view] ?: return@hook
            content.bind(controllerGetter.invoke(hook.thisObject) as? MediaController,
                hook.args[0]?.let { packageName.invoke(it) as? String },
                hook.args[0]?.let { artwork.invoke(it) as? Icon })
            if (host.playerLayout != PlayerLayout.STOCK) view.requestLayout()
        }
        host.hook(player.gridMethod("onVisibilityAggregated", flag)) { hook ->
            contents[hook.thisObject as View]?.visibility(hook.args[0] == true)
        }
        host.hook(player.gridMethod("setLaunchingAnimating", flag)) { hook ->
            contents[hook.thisObject as View]?.setLaunching(hook.args[0] == true)
        }
        val mediaPanelData = host.type("com.oplusos.systemui.common.model.MediaPanelData")
        host.hook(player.gridMethod("setMediaData", mediaPanelData)) { hook ->
            if (hook.args[0] != null) return@hook
            val view = hook.thisObject as View
            contents[view]?.bind(null, null, null)
            view.requestLayout()
        }
        val seekBarPlaceholder = player.gridMethod("getSeekBarPlaceholder")
        runCatching {
            val panelAnimator = host.type("com.android.systemui.animation.OplusMediaPanelAnimator")
            host.avoidInlining(panelAnimator.gridMethod("prepareExpand", flag,
                host.type("${panelAnimator.name}\$MediaAnimValue")))
            host.avoidInlining(panelAnimator.gridMethod("finishExpand", flag))
            host.hook(seekBarPlaceholder) { hook ->
                contents[hook.thisObject as View]?.transitionSeekBar()?.let { hook.result = it }
            }
        }.onFailure { error ->
            GlassLogger.limited(FlexibleGrid.TAG, "media_transition_seek_bar") { "Native media transition: $error" }
        }
        return Players(contents::containsKey) { contents[it]?.contentLayer() }
    }

    private class ResizeLayout(var width: Int, var height: Int, private val animate: Boolean) {
        private var updatedAt = SystemClock.elapsedRealtimeNanos()
        private var blendWidth = width.toFloat()
        private var blendHeight = height.toFloat()
        val contentWidth get() = blendWidth.roundToInt()
        val contentHeight get() = blendHeight.roundToInt()

        fun update(width: Int, height: Int) {
            this.width = width
            this.height = height
            val now = SystemClock.elapsedRealtimeNanos()
            // Let the content follow the spring with a short delay while the glass tracks the actual bounds.
            val fraction = if (animate) FlexibleGridContentMotion.reflowFraction(now - updatedAt, 44) else 1f
            updatedAt = now
            blendWidth += (width - blendWidth) * fraction
            blendHeight += (height - blendHeight) * fraction
        }
    }

    private class Content(root: View, private val seekStyle: PlayerSeekStyle?) {
        private val panel = part(root, "oplus_qs_media_panel_layout")
        private val background = part(root, "bg")
        private val cover = part(root, "oplus_media_cover_image")
        private val coverOverlay = part(root, "oplus_media_cover_image_overlay")
        private val output = part(root, "oplus_media_output_switch_btn")
        private val title = part(root, "oplus_media_panel_title")
        private val artist = part(root, "oplus_media_panel_text")
        private val tip = part(root, "oplus_media_panel_defaulttip")
        private val previous = part(root, "oplus_media_panel_action_pre")
        private val play = part(root, "oplus_media_panel_action_play_or_pause")
        private val next = part(root, "oplus_media_panel_action_next")
        private val loading = part(root, "oplus_dot_animation")
        private val blurOverlay = part(root, "oplus_media_blur_overlay_placeholder")
        private var extraProgress = WeakReference<PlaybackProgress>(null)
        private var extraAppIcon = WeakReference<ImageView>(null)
        private var extraArtwork = WeakReference<ImageView>(null)
        private var mediaArtwork: Icon? = null
        private var controller: MediaController? = null
        private var mediaPackage: String? = null
        private var visible = false
        private var launching = false
        private var canCreateProgress = seekStyle != null
        private val stockTitleGravity = (title.get() as? TextView)?.gravity ?: Gravity.START
        private val stockArtistGravity = (artist.get() as? TextView)?.gravity ?: Gravity.START
        private val coverOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val round = minOf(view.width, view.height) / 2f
                outline.setRoundRect(0, 0, view.width, view.height,
                    round + (minOf(round, dp(12).toFloat()) - round) * roundedCover)
            }
        }
        private val artworkOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, minOf(dp(28).toFloat(), view.height / 2f))
            }
        }
        private val density = root.resources.displayMetrics.density
        private var roundedCover = 0f
        private fun dp(value: Int) = (value * density).roundToInt()

        fun contentLayer() = panel.get()

        fun transitionSeekBar() = extraProgress.get()?.transitionSeekBar()

        fun bind(controller: MediaController?, mediaPackage: String?, artwork: Icon?) {
            this.controller = controller
            if (this.mediaPackage != mediaPackage) {
                this.mediaPackage = mediaPackage
                extraAppIcon.get()?.let(::loadAppIcon)
            }
            if (artwork != mediaArtwork) {
                mediaArtwork = artwork
                extraArtwork.get()?.setImageIcon(artwork)
            }
            extraProgress.get()?.bind(controller)
        }

        fun visibility(visible: Boolean) {
            this.visible = visible
            updateProgressVisibility()
        }

        fun setLaunching(launching: Boolean) {
            this.launching = launching
            updateProgressVisibility()
        }

        private fun updateProgressVisibility() {
            extraProgress.get()?.setPlayerVisible(visible || launching)
        }

        fun lightingAlpha(width: Int, height: Int): Int {
            val wide = smoothFraction(width, dp(200), dp(245))
            val short = 1f - smoothFraction(height, dp(76), dp(115))
            return ((1f - wide * short) * 255).roundToInt()
        }

        fun lightingScale(width: Int, height: Int): Float = if (width >= dp(245)) {
            (width.toFloat() / maxOf(dp(138), height)).coerceAtLeast(1f)
        } else 1f

        fun centeredArtworkShown() = extraArtwork.get()?.visibility == View.VISIBLE

        fun layout(root: View, width: Int, height: Int, style: PlayerLayout, editing: Boolean, trackColor: Int,
            showProgress: Boolean, resize: ResizeLayout?,
        ) {
            if (width <= 0 || height <= 0) return
            val container = panel.get() as? ViewGroup ?: return
            place(container, 0, 0, width, height)
            place(background.get(), 0, 0, width, height)
            place(blurOverlay.get(), 0, 0, width, height)
            val contentWidth = resize?.contentWidth ?: width
            val contentHeight = resize?.contentHeight ?: height
            val wide = smoothFraction(contentWidth, dp(156), dp(248))
            val tall = smoothFraction(contentHeight, dp(72), dp(110))
            val row = wide * (1f - tall)
            val expansion = if (style == PlayerLayout.STOCK) 0f else
                smoothFraction(contentWidth, dp(205), dp(263)) * smoothFraction(contentHeight, dp(87), dp(128))
            val centered = style == PlayerLayout.CENTERED
            val artAlpha = if (centered && mediaArtwork != null) expansion * .28f else 0f
            if (artAlpha > 0f) {
                val backdrop = extraArtwork.get() ?: ImageView(root.context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = artworkOutline
                    setRenderEffect(RenderEffect.createBlurEffect(dp(19).toFloat(), dp(19).toFloat(), Shader.TileMode.CLAMP))
                    container.addView(this, 0)
                    extraArtwork = WeakReference(this)
                    setImageIcon(mediaArtwork)
                }
                backdrop.visibility = View.VISIBLE
                backdrop.alpha = artAlpha
                place(backdrop, 0, 0, width, height)
            } else {
                extraArtwork.get()?.visibility = View.GONE
            }
            val inset = minOf(dp(12), width / 8, height / 8)
            val expandedInset = minOf(dp(16), height / 10)
            val baseButton = minOf(dp(27), (width - inset * 2) / 3, height / 2)
            val button = mix(baseButton, minOf(dp(32), height / 3), expansion)
            val gap = minOf(dp(8), maxOf(0, (width - inset * 2 - baseButton * 3) / 2))
            val controlsWidth = baseButton * 3 + gap * 2
            val outputSize = mix(minOf(dp(24), height / 3), minOf(dp(27), height / 3), expansion)
            val centerX = (width - button) / 2
            val singleRowCenter = maxOf(inset, width - inset * 2 - outputSize - controlsWidth) + baseButton + gap
            val playX = mix(mix(centerX, singleRowCenter, row), centerX, expansion)
            val spacing = mix(baseButton + gap, minOf(width / 5, dp(64)), expansion)
            val rowY = height - expandedInset - button
            val controlY = mix(mix(height - inset - button, (height - button) / 2, row), rowY, expansion)
            val scrubHeight = minOf(dp(25), height / 5)
            val scrubY = rowY - scrubHeight - dp(2)
            val headerHeight = maxOf(0, scrubY - expandedInset)
            val baseCover = mix(0, minOf(dp(34), height / 3, width / 2), maxOf(row, tall))
            val coverSize = mix(baseCover, if (centered) 0 else minOf(dp(46), headerHeight), expansion)
            val coverLeft = mix(inset, expandedInset, expansion)
            val coverTop = mix(mix(inset, (height - coverSize) / 2, row), expandedInset, expansion)
            val rtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL
            fun x(left: Int, size: Int) = if (rtl) width - left - size else left
            if (roundedCover != expansion) {
                roundedCover = expansion
                cover.get()?.invalidateOutline()
            }
            cover.get()?.let { if (it.outlineProvider !== coverOutline) it.outlineProvider = coverOutline }
            place(cover.get(), x(coverLeft, coverSize), coverTop, coverSize, coverSize)
            place(coverOverlay.get(), x(coverLeft, coverSize), coverTop, coverSize, coverSize)
            val outputLeft = width - mix(inset, expandedInset, expansion) - outputSize
            val outputY = mix(mix(inset, (height - outputSize) / 2, row),
                rowY + (button - outputSize) / 2, expansion)
            place(output.get(), x(outputLeft, outputSize), outputY, outputSize, outputSize)
            place(previous.get(), x(playX - spacing, button), controlY, button, button)
            place(play.get(), x(playX, button), controlY, button, button)
            place(loading.get(), x(playX, button), controlY, button, button)
            place(next.get(), x(playX + spacing, button), controlY, button, button)

            val baseTextX = mix(inset, inset + baseCover + dp(8), row)
            val baseTextEnd = mix(width - inset - mix(outputSize, 0, tall),
                width - inset * 2 - outputSize - controlsWidth - dp(4), row)
            val baseLine = minOf(dp(18), height / 3)
            val baseSecondLine = mix(0, baseLine, maxOf(tall, row))
            val baseTitleY = mix(mix(inset / 2, minOf(inset + baseCover + dp(2), controlY - baseLine * 2), tall),
                (height - baseLine - baseSecondLine) / 2, row).coerceAtLeast(0)
            val appSize = if (centered || mediaPackage == null) 0 else minOf(dp(22), headerHeight)
            val expandedTextX = if (centered) expandedInset else expandedInset + minOf(dp(46), headerHeight) + dp(8)
            val rightReservation = if (appSize > 0) appSize + dp(8) else 0
            val expandedTextWidth = (width - expandedTextX - expandedInset - rightReservation).coerceAtLeast(0)
            fun placeText(view: TextView?, gravity: Int, baseTop: Int, expandedTop: Int, baseHeight: Int, expandedHeight: Int) {
                if (view == null) return
                if (view.gravity != gravity) view.gravity = gravity
                val textWidth = if (centered && expansion > 0f) {
                    val text = view.text
                    minOf(expandedTextWidth, (view.paint.measureText(text, 0, text.length) + view.paddingLeft +
                        view.paddingRight + dp(1)).roundToInt())
                } else expandedTextWidth
                val endX = if (centered) (width - textWidth) / 2 else expandedTextX
                val left = mix(baseTextX, endX, expansion)
                val size = mix((baseTextEnd - baseTextX).coerceAtLeast(0), textWidth, expansion)
                place(view, x(left, size), mix(baseTop, expandedTop, expansion), size, mix(baseHeight, expandedHeight, expansion))
            }
            val textHeight = headerHeight / 2
            placeText(title.get() as? TextView, stockTitleGravity, baseTitleY, expandedInset, baseLine, textHeight)
            placeText(artist.get() as? TextView, stockArtistGravity, baseTitleY + baseLine,
                expandedInset + textHeight, baseSecondLine, textHeight)
            placeText(tip.get() as? TextView, stockTitleGravity, baseTitleY, expandedInset,
                baseLine + baseSecondLine, headerHeight)

            val icon = extraAppIcon.get() ?: if (appSize > 0 && expansion > 0f) ImageView(root.context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.FIT_CENTER
                container.addView(this)
                extraAppIcon = WeakReference(this)
                loadAppIcon(this)
            } else null
            icon?.let {
                it.visibility = if (expansion > 0f && appSize > 0 && it.drawable != null) View.VISIBLE else View.GONE
                it.alpha = expansion
                place(it, x(width - expandedInset - appSize, appSize), expandedInset, appSize, appSize)
            }
            val styleSeekBar = seekStyle
            val rail = extraProgress.get() ?: if (showProgress && expansion > 0f && canCreateProgress && styleSeekBar != null) {
                runCatching { PlaybackProgress(root.context, styleSeekBar) }.onFailure { error ->
                    canCreateProgress = false
                    GlassLogger.limited(FlexibleGrid.TAG, "player_seek") { "Native media seek bar: $error" }
                }.getOrNull()?.also {
                    container.clipChildren = false
                    container.clipToPadding = false
                    container.addView(it)
                    extraProgress = WeakReference(it)
                    it.bind(controller)
                }
            } else null
            rail?.let {
                val show = showProgress && expansion > 0f && controller != null
                it.setShown(show)
                it.alpha = expansion
                it.setSeekingAllowed(show && !editing && expansion >= .98f)
                it.setPlayerVisible(visible || launching)
                it.tint((title.get() as? TextView)?.currentTextColor ?: Color.WHITE, trackColor)
                place(it, expandedInset, scrubY, width - expandedInset * 2, scrubHeight)
            }
        }

        private fun loadAppIcon(view: ImageView) {
            val name = mediaPackage
            view.setImageDrawable(name?.let { runCatching { view.context.packageManager.getApplicationIcon(it) }.getOrNull() })
        }

        private fun place(view: View?, left: Int, top: Int, width: Int, height: Int) {
            if (view == null) return
            if (view.measuredWidth != width || view.measuredHeight != height) {
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }
            if (view.left != left || view.top != top || view.width != width || view.height != height) {
                view.layout(left, top, left + width, top + height)
            }
        }
    }

    private class PlayerSeekStyle(private val type: Class<*>) {
        private val factory = AppearanceViewFactory(type, "couiIntentSeekBarStyle", "COUIIntentSeekBar")
        private val styled = type.getConstructor(Context::class.java, AttributeSet::class.java)
        private val listener = type.methods.single {
            it.name == "setOnSeekBarChangeListener" && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "com.coui.appcompat.seekbar.core.COUISeekBarCore\$OnSeekBarChangeListener"
        }
        private val playback = type.methods.single { it.name == "setPlaybackState" && it.parameterCount == 1 }
        private val playing = playback.parameterTypes.single().getField("PLAYING").get(null)
        private val paused = playback.parameterTypes.single().getField("PAUSED").get(null)
        private val conicLight = type.getMethod("setConicLightEnabled", Boolean::class.javaPrimitiveType!!)
        private val setConicColor = type.getMethod("setConicLightColor", Int::class.javaPrimitiveType!!)
        private val getConicColor = type.getMethod("getConicLightColor")
        private val followTheme = type.getMethod("setFollowSystemTheme", Boolean::class.javaPrimitiveType!!)
        private val followThumb = type.getMethod("setFollowThumb", Boolean::class.javaPrimitiveType!!)
        private val showThumb = type.getMethod("setShowThumb", Boolean::class.javaPrimitiveType!!)
        private val vibration = type.getMethod("setEnableVibrator", Boolean::class.javaPrimitiveType!!)
        private val physical = type.getMethod("setPhysicalEnabled", Boolean::class.javaPrimitiveType!!)

        fun create(context: Context, onStart: () -> Unit, onStop: () -> Unit, onChange: (Int) -> Unit): AbsSeekBar {
            val bar = createFromMediaLayout(context) ?: factory.create(context) as AbsSeekBar
            followTheme.invoke(bar, false)
            followThumb.invoke(bar, true)
            conicLight.invoke(bar, true)
            showThumb.invoke(bar, false)
            vibration.invoke(bar, false)
            physical.invoke(bar, false)
            bar.thumbOffset = 0
            val callback = listener.parameterTypes.single()
            listener.invoke(bar, Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { proxy, method, args ->
                when (method.name) {
                    "onStartTrackingTouch" -> {
                        onStart()
                        null
                    }
                    "onStopTrackingTouch" -> {
                        onStop()
                        null
                    }
                    "onProgressChanged" -> {
                        if (args?.get(2) == true) onChange(args[1] as Int)
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "CPI playback progress listener"
                    else -> null
                }
            })
            return bar
        }

        @SuppressLint("DiscouragedApi")
        private fun createFromMediaLayout(context: Context): AbsSeekBar? {
            val layoutId = context.resources.getIdentifier("qs_media_container_dialog_layout", "layout", context.packageName)
            if (layoutId == 0) return null
            return context.resources.getLayout(layoutId).use { xml ->
                // Read the stock track's attributes without inflating the legacy player around it.
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG && xml.name == type.name) {
                        return@use styled.newInstance(context, xml) as AbsSeekBar
                    }
                }
                null
            }
        }

        fun updatePlayback(bar: AbsSeekBar, playing: Boolean) {
            playback.invoke(bar, if (playing) this.playing else paused)
        }

        fun conicColor(bar: AbsSeekBar): Int = getConicColor.invoke(bar) as Int

        fun setConicColor(bar: AbsSeekBar, color: Int) {
            setConicColor.invoke(bar, color)
        }
    }

    private class PlaybackProgress(context: Context, private val style: PlayerSeekStyle) : LinearLayout(context), Runnable {
        private val elapsed = clock(context, Gravity.START)
        private val duration = clock(context, Gravity.END)
        private var controller: MediaController? = null
        private var playerVisible = false
        private var shown = false
        private var allowSeek = true
        private var dragging = false
        private var touchActive = false
        private var canceling = false
        private var total = -1L
        private var seekPendingUntil = 0L
        private var lastTint: Int? = null
        private var lastTrackTint: Int? = null
        private var playing = false
        private val seek = style.create(context, ::startTracking, ::stopTracking, ::updateTracking)
        private val defaultTrackTint = style.conicColor(seek)

        init {
            visibility = View.GONE
            // COUI's conic light extends outside the track's view, as in the stock player.
            clipChildren = false
            clipToPadding = false
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            seek.max = 1000
            seek.splitTrack = false
            seek.isClickable = true
            seek.contentDescription = runCatching {
                context.createPackageContext(BuildConfig.APPLICATION_ID, 0)
                    .getString(R.string.flexible_grid_player_seek)
            }.getOrNull()
            addView(elapsed, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(seek, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(duration, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }

        private fun startTracking() {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        fun transitionSeekBar(): View? = takeIf { shown && width > 0 }

        private fun stopTracking() {
            if (dragging) commitSeek(seek.progress)
            dragging = false
        }

        private fun updateTracking(progress: Int) {
            if (!seek.isEnabled || canceling || total <= 0) return
            val position = total * progress / seek.max
            setElapsed(position)
            if (!dragging) commitSeek(progress)
        }

        private fun commitSeek(progress: Int) {
            if (!seek.isEnabled || canceling || total <= 0) return
            val session = controller ?: return
            session.transportControls.seekTo(total * progress.coerceIn(0, seek.max) / seek.max)
            seekPendingUntil = SystemClock.uptimeMillis() + 1000L
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN && seek.isEnabled &&
                event.x >= seek.left && event.x < seek.right && event.y >= seek.top && event.y < seek.bottom) {
                canceling = false
                touchActive = true
                parent?.requestDisallowInterceptTouchEvent(true)
            } else if (action == MotionEvent.ACTION_CANCEL) {
                canceling = true
            }
            return try {
                super.dispatchTouchEvent(event)
            } finally {
                if (touchActive && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                    touchActive = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }

        fun setSeekingAllowed(value: Boolean) {
            if (allowSeek == value) return
            allowSeek = value
            if (!value) seek.isEnabled = false else refresh()
        }

        fun bind(value: MediaController?) {
            if (controller === value) return
            val sameSession = value != null && value.sessionToken == controller?.sessionToken
            controller = value
            if (sameSession) return
            dragging = false
            canceling = false
            seekPendingUntil = 0
            if (value == null) updatePlayback(false)
            refresh()
        }

        fun setPlayerVisible(value: Boolean) {
            if (playerVisible == value) return
            playerVisible = value
            if (!value) updatePlayback(false)
            refresh()
        }

        fun setShown(value: Boolean) {
            if (shown == value) return
            shown = value
            visibility = if (value) View.VISIBLE else View.GONE
            if (!value) updatePlayback(false)
            refresh()
        }

        fun tint(color: Int, trackColor: Int) {
            if (lastTint != color) {
                lastTint = color
                val label = (color and 0xffffff) or 0xab000000.toInt()
                elapsed.setTextColor(label)
                duration.setTextColor(label)
            }
            val glow = if (trackColor != 0) trackColor else defaultTrackTint
            if (lastTrackTint != glow) {
                lastTrackTint = glow
                style.setConicColor(seek, glow)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            refresh()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(this)
            dragging = false
            touchActive = false
            canceling = true
            updatePlayback(false)
            super.onDetachedFromWindow()
        }

        private fun updatePlayback(value: Boolean) {
            if (playing == value) return
            playing = value
            style.updatePlayback(seek, value)
        }

        private fun refresh() {
            removeCallbacks(this)
            if (isAttachedToWindow && playerVisible) run()
        }

        private fun setElapsed(position: Long) {
            val text = if (total > 0) DateUtils.formatElapsedTime(position / 1000) else ""
            if (!TextUtils.equals(elapsed.text, text)) elapsed.text = text
        }

        private fun updateDuration(value: Long) {
            if (total == value) return
            total = value
            val text = if (value > 0) DateUtils.formatElapsedTime(value / 1000) else ""
            duration.text = text
            val zero = DecimalFormatSymbols.getInstance().zeroDigit
            val digits = zero..(zero + 9)
            val widest = digits.maxBy { elapsed.paint.measureText(it.toString()) }
            val widthSample = text.map { if (it.isDigit()) widest else it }.joinToString("")
            val width = ceil(elapsed.paint.measureText(widthSample)).toInt()
            for (clock in arrayOf(elapsed, duration)) {
                val params = clock.layoutParams
                if (params.width != width) {
                    params.width = width
                    clock.layoutParams = params
                }
            }
        }

        override fun run() {
            val session = controller ?: return
            // The stock GhostView can temporarily hide the original view during the shared transition.
            if (!playerVisible || !shown) return
            val state = session.playbackState
            if (!dragging && !touchActive) {
                updateDuration(session.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L)
            }
            val playing = state?.state == PlaybackState.STATE_PLAYING
            updatePlayback(playing)
            val position = if (state == null) 0L else state.position + if (playing && state.lastPositionUpdateTime > 0) {
                ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
            } else 0L
            val canSeek = allowSeek && total > 0 && (state?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO != 0L
            if (seek.isEnabled != canSeek) seek.isEnabled = canSeek
            if (!dragging && !touchActive && SystemClock.uptimeMillis() >= seekPendingUntil) {
                val bounded = position.coerceIn(0L, total)
                val progress = if (total > 0) (bounded * seek.max / total).toInt() else 0
                if (seek.progress != progress) seek.progress = progress
                setElapsed(bounded)
            }
            postDelayed(this, 1000)
        }

        private fun clock(context: Context, alignment: Int) = TextView(context).apply {
            textSize = 11f
            isSingleLine = true
            gravity = alignment or Gravity.CENTER_VERTICAL
            fontFeatureSettings = "tnum"
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun part(root: View, name: String): WeakReference<View> {
        val id = root.resources.getIdentifier(name, "id", root.context.packageName)
        return WeakReference(if (id == 0) null else root.findViewById(id))
    }

    internal fun smoothFraction(value: Int, start: Int, end: Int): Float {
        val fraction = ((value - start).toFloat() / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)
        return fraction * fraction * (3f - 2f * fraction)
    }

    private fun mix(from: Int, to: Int, fraction: Float) = (from + (to - from) * fraction).roundToInt()
}
