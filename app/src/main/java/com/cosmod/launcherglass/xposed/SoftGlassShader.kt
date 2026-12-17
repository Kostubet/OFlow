// AGSL optics adapted from ONextBox 17.0.1.200 by MiToverG422 and contributors.
// SPDX-License-Identifier: GPL-3.0-only
package com.cosmod.launcherglass.xposed

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.util.DisplayMetrics
import androidx.annotation.RequiresApi
import com.cosmod.launcherglass.ui.SoftGlassSettings.Material
import com.cosmod.launcherglass.ui.SoftGlassSettings.Parameter as P
import com.cosmod.launcherglass.ui.SoftGlassSettings.Profile
import kotlin.math.cos
import kotlin.math.sin

/** Extends only the ColorOS post-effect shader with its capture, mask and geometry intact. */
internal object SoftGlassShader {
    const val INPUT = "uniBDFBitmap"
    const val UNIFORM = "onbSoftGlass"
    private const val DECLARATION = "uniform float3 $UNIFORM;"
    private const val MAIN = "half4 main(float2 position)"
    private const val SAMPLE = "half4 outputCol = half4(uniBDFBitmap.eval(mapCoords).rgb, 1.0);"

    fun owns(source: String) = source.startsWith(DECLARATION)

    fun extend(source: String): String? {
        if (owns(source)) return null
        val main = source.indexOf(MAIN)
        if (main < 0 || "uniform shader $INPUT;" !in source || "uniform float u_commonArray[8];" !in source) return null
        val sample = source.indexOf(SAMPLE, main)
        if (sample < 0 || source.indexOf("ShapeResult shapeResult =", sample) < 0) return null
        val masked = source.lastIndexOf("return outputCol*shape;") > sample
        val finish = source.lastIndexOf(if (masked) "return outputCol*shape;" else "return outputCol;")
        if (finish <= sample) return null
        val hasNativeTint = source.indexOf("half4 inputColor =", sample) in (sample + 1) until finish
        return buildString(source.length + OPTICS.length + 900) {
            appendLine(DECLARATION)
            appendLine("""
                uniform float4 onbOptics;
                uniform float3 onbToneControls;
                uniform float onbKeepWhite;
                uniform float2 onbTint, onbLampOffset;
                uniform float onbDimming, onbSelectionState, cpiMaterialStyle;
                uniform float2 onbPanelSurface;
                uniform float4 cpiEngineBlur;
                uniform float2 cpiPanelOptics;
                uniform float2 cpiShadeAppearance;
                const bool onbLauncher = false;
                const float onbPreviewFolder = 0.0;
            """.trimIndent())
            append(source, 0, main)
            appendLine(OPTICS)
            append(source, main, sample)
            appendLine("half4 onbCapture = uniBDFBitmap.eval(mapCoords);")
            appendLine("half4 outputCol = half4(onbCapture.rgb, 1.0);")
            append(source, sample + SAMPLE.length, finish)
            // NONE in ColorOS still computes the contour. Its clip is applied by the owner.
            val distance = if (masked) "shapeResult.sdf" else
                "cpiControlSurface() ? shapeResult.sdf : max(abs(position.x - u_size.x*.5) - u_size.x*.5, abs(position.y - u_size.y*.5) - u_size.y*.5)"
            val contour = if (masked) "true" else "cpiControlSurface()"
            val releaseShape = if (masked) "u_commonArray[6] > .5 || onbPanelSurface.x >= 2.0"
                else "onbPanelSurface.x >= 2.0"
            appendLine("""
                if (onbSoftGlass.x > 0.0 && onbOptics.x > 0.0 && outputCol.a > .001 &&
                    min(u_size.x,u_size.y)>3.0 &&
                    (cpiShadeAppearance.y < .5 || $releaseShape) &&
                    (onbPanelSurface.x==4.0 || onbPanelSurface.x==5.0 || u_size.x<.94*onbSoftGlass.y || u_size.y<.82*onbSoftGlass.z)) {
                    half3 stock = outputCol.rgb/outputCol.a;
                    float brightnessMix = cpiBrightnessMix(stock,onbCapture.a)*onbOptics.x;
            """.trimIndent())
            if (hasNativeTint) appendLine("""
                    // The native tint follows the tile animator. Its RGB and alpha are independent of the backdrop.
                    float nativeTone = min(min(inputColor.r,inputColor.g),inputColor.b);
                    float tileTint = onbSelectionState < 0.0 ?
                        smoothstep(.72,.90,nativeTone) * smoothstep(.18,.65,inputColor.a) : 0.0;
                    half3 optics = onbMaterial(mix(stock,half3(.60),half(tileTint)), onbCapture, position,
                        mapCoords, matrixScale, $distance, $contour);
                    if (tileTint > 0.0) {
                        float3 tint = mix(float3(.52),float3(inputColor.rgb),mix(.33,1.0,onbKeepWhite) * inputColor.a);
                        float stockWhite = step(.94,nativeTone) * smoothstep(.70,1.0,inputColor.a);
                        float keepWhite = max(stockWhite,onbKeepWhite * smoothstep(.89,.99,nativeTone));
                        float whiteRim = 1.0-smoothstep(0.0,.18*min(u_size.x,u_size.y),-($distance));
                        float3 lit = mix(tint,float3(inputColor.rgb),keepWhite) +
                            (float3(optics)-float3(.60)) * mix(.72,.22*whiteRim,keepWhite) *
                            smoothstep(0.0,.85,onbCapture.a);
                        optics = mix(optics,half3(clamp(lit,0.0,1.0)),half(tileTint*max(onbOptics.x,keepWhite)));
                        brightnessMix *= 1.0-tileTint*keepWhite;
                    }
                    outputCol.rgb = outputCol.a * cpiGlassBrightness(optics,brightnessMix);
            """.trimIndent()) else appendLine("""
                    half3 optics = onbMaterial(stock, onbCapture,
                        position, mapCoords, matrixScale, $distance, $contour);
                    outputCol.rgb = outputCol.a * cpiGlassBrightness(optics,brightnessMix);
            """.trimIndent())
            appendLine("""
                }
            """.trimIndent())
            append(source, finish, source.length)
        }
    }

    /** Retains the input and uniforms while ColorOS redraws the same sampled geometry. */
    @RequiresApi(33)
    class Plate {
        val shader = RuntimeShader(activitySource()).apply { setInputShader(INPUT, emptyInput) }
        private var bitmap: Bitmap? = null
        private var input: BitmapShader? = null
        private val mapping = Matrix()
        private val shape = FloatArray(8)
        private var profile: Profile? = null
        private var role = 0f
        private var dark = false
        private var density = 0f
        private var screenWidth = 0
        private var screenHeight = 0
        private var lightX = 0f
        private var lightY = 0f
        private var tileColor = 0
        private var tileSelection = 0f
        private var tileStrength = 0f
        private var tileOpacity = 0

        fun apply(profile: Profile, role: Float, dark: Boolean, metrics: DisplayMetrics, x: Float, y: Float) {
            if (this.profile == profile && this.role == role && this.dark == dark &&
                density == metrics.density && screenWidth == metrics.widthPixels && screenHeight == metrics.heightPixels) {
                if (lightX != x || lightY != y) applyLight(shader, profile, x, y)
            } else {
                applyProfile(shader, profile, role, dark, metrics.density,
                    metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(), x, y, fullMix = true)
                this.profile = profile
                this.role = role
                this.dark = dark
                density = metrics.density
                screenWidth = metrics.widthPixels
                screenHeight = metrics.heightPixels
            }
            lightX = x
            lightY = y
        }

        fun bindImage(image: Bitmap, transform: Matrix) {
            if (bitmap === image && mapping == transform) return
            val source = if (bitmap === image) checkNotNull(input) else GlassGeometry.wallpaperShader(image)
            source.setLocalMatrix(transform)
            shader.setInputShader(INPUT, source)
            bitmap = image
            input = source
            mapping.set(transform)
        }

        fun clearImage() {
            if (bitmap == null) return
            shader.setInputShader(INPUT, emptyInput)
            input = null
            bitmap = null
        }

        fun setTileFill(color: Int, selection: Float, strength: Float, opacity: Int) {
            if (color == tileColor && selection == tileSelection && strength == tileStrength && opacity == tileOpacity) return
            tileColor = color
            tileSelection = selection
            tileStrength = strength
            tileOpacity = opacity
            shader.setFloatUniform("cpiTileFill", Color.red(color) / 255f, Color.green(color) / 255f,
                Color.blue(color) / 255f, selection)
            shader.setFloatUniform("cpiTileTone", strength, Color.alpha(color) / 255f, opacity / 255f * strength)
        }

        fun setShape(width: Float, height: Float, radius: Float) {
            val halfWidth = width * .5f
            val halfHeight = height * .5f
            if (shape[2] == halfWidth && shape[3] == halfHeight && shape[6] == radius) return
            shape[2] = halfWidth
            shape[3] = halfHeight
            shape[4] = halfWidth
            shape[5] = halfHeight
            shape[6] = radius
            shader.setFloatUniform("u_size", width, height)
            shader.setFloatUniform("u_commonArray", shape)
        }
    }

    private val emptyInput by lazy {
        LinearGradient(0f, 0f, 1f, 0f, Color.TRANSPARENT, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    @RequiresApi(33)
    fun applyProfile(shader: RuntimeShader, profile: Profile, role: Float, dark: Boolean, density: Float,
        screenWidth: Float, screenHeight: Float, x: Float = 0f, y: Float = 0f, fullMix: Boolean = false,
        nativeTile: Boolean = false) {
        val release = profile.usesReleaseGlass(role)
        val material = if (release) Material.SOFT_LIGHT else profile.material
        val optics = profile.optics.takeUnless { release }
        val brightness = if (role == 0f || role == 1f || role == 9f) profile.brightness / 100f else 1f
        shader.setFloatUniform("onbPanelSurface", role, if (dark) .30f else .63f)
        shader.setFloatUniform("cpiMaterialStyle", material.id.toFloat())
        shader.setFloatUniform("cpiShadeAppearance", brightness, if (release) 1f else 0f)
        shader.setFloatUniform("cpiEngineBlur", optics?.radius?.times(density) ?: -1f,
            optics?.blur?.opacity?.times(.01f) ?: 1f, optics?.backdropBrightness?.times(.01f) ?: 1f,
            optics?.heightScale ?: 1f)
        shader.setFloatUniform("cpiPanelOptics", optics?.edgeWidth?.times(.01f) ?: -1f,
            if (release) 0f else profile.dispersion*.01f)
        shader.setFloatUniform("onbOptics", (if (fullMix) 1f else profile[P.STRENGTH]) * ((profile.componentOpacity ?: 100) / 100f), profile[P.BLUR],
            profile[P.WIDTH], optics?.edgeLight?.times(.01f) ?: profile[P.SHINE])
        shader.setFloatUniform("onbToneControls", optics?.power?.times(.01f) ?: profile[P.REFRACTION],
            profile[P.SATURATION], if (material == Material.NEW_ENGINE && optics != null) 0f else profile[P.EXPOSURE])
        shader.setFloatUniform("onbTint", profile[P.WARMTH], profile[P.CONTRAST])
        shader.setFloatUniform("onbDimming", profile[P.DIMMING])
        shader.setFloatUniform("onbKeepWhite", if (profile.white) 1f else 0f)
        val glassTile = nativeTile && !release && material.hasLens
        shader.setFloatUniform("onbSelectionState", if (glassTile) -1f else if (role == 1f) 1f else 0f)
        applyLight(shader, profile, x, y)
        shader.setFloatUniform(UNIFORM, density, screenWidth, screenHeight)
    }

    @RequiresApi(33)
    private fun applyLight(shader: RuntimeShader, profile: Profile, x: Float, y: Float) {
        val angle = Math.toRadians(profile.value(P.ANGLE).toDouble())
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        shader.setFloatUniform("onbLampOffset", .4f * (1f - c) + .6f * s + x * profile[P.RESPONSE],
            .6f * (1f - c) - .4f * s + y * profile[P.RESPONSE])
    }

    // Older expanded cards use the compositor's BackgroundBlurDrawable instead of the
    // post-effect drawable. Sample CPI's wallpaper layer with the same optical function.
    fun activitySource() = plateSource

    private val plateSource by lazy { """
        uniform float3 onbSoftGlass;
        uniform float4 onbOptics;
        uniform float3 onbToneControls;
        uniform float onbKeepWhite;
        uniform float2 onbTint, onbLampOffset;
        uniform float onbDimming, onbSelectionState, cpiMaterialStyle;
        uniform float2 onbPanelSurface;
        uniform float4 cpiEngineBlur;
        uniform float2 cpiPanelOptics;
        uniform float2 cpiShadeAppearance;
        uniform float4 cpiTileFill;
        uniform float3 cpiTileTone;
        uniform shader uniBDFBitmap;
        uniform float2 u_size;
        uniform float u_commonArray[8];
        const float3x3 uMatrix = float3x3(1.0);
        const int uEnableMetaBall = 0;
        const bool onbLauncher = false;
        const float onbPreviewFolder = 0.0;
        $OPTICS
        half4 main(float2 p) {
            float r = u_commonArray[6];
            float2 q = abs(p - u_size * .5) - u_size * .5 + r;
            float sdf = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            half4 capture = uniBDFBitmap.eval(p);
            half3 stock = capture.rgb / max(.001, capture.a);
            half3 glass = half3(cpiTileFill.rgb);
            if (cpiTileFill.a == 0.0 || (cpiTileFill.a < 1.0 && cpiTileTone.z > 0.0)) {
                glass = onbMaterial(stock, capture, p, p, float2(1.0), sdf, true);
                glass = cpiGlassBrightness(glass,cpiBrightnessMix(stock,capture.a));
            }
            if (cpiTileFill.a > 0.0) {
                // The active tint comes from the tile palette, never from the captured pixel.
                // A missing sample leaves the same fill and alpha in place.
                half3 activeGlass = onbMaterial(half3(.66), capture, p, p, float2(1.0), sdf, true);
                float neutral = min(min(cpiTileFill.r,cpiTileFill.g),cpiTileFill.b);
                float stockWhite = step(.94,neutral) * smoothstep(.70,1.0,cpiTileTone.y);
                float keepWhite = max(stockWhite,onbKeepWhite * smoothstep(.89,.99,neutral));
                float whiteRim = 1.0-smoothstep(0.0,.18*min(u_size.x,u_size.y),-sdf);
                float transmission = mix(.66,.16*whiteRim,keepWhite);
                float baseTint = smoothstep(.72,.90,neutral) * smoothstep(.18,.65,cpiTileTone.y);
                float3 body = mix(cpiTileFill.rgb,mix(float3(.52),cpiTileFill.rgb,.33*cpiTileTone.y),
                    baseTint * cpiTileTone.x * (1.0-keepWhite));
                float3 tinted = body + (float3(activeGlass)-float3(.66)) *
                    transmission * cpiTileTone.x * smoothstep(0.0,.85,capture.a);
                half3 selectedColor = cpiGlassBrightness(half3(clamp(tinted,0.0,1.0)),cpiTileTone.x*(1.0-keepWhite));
                float4 selectedFill = float4(float3(selectedColor)*cpiTileTone.y,cpiTileTone.y);
                if (cpiTileFill.a >= 1.0) return half4(selectedFill);
                float base = cpiTileTone.y * (1.0-cpiTileTone.z);
                float4 unselectedFill = float4(float3(glass)*cpiTileTone.z+cpiTileFill.rgb*base,cpiTileTone.z+base);
                return half4(mix(unselectedFill,selectedFill,cpiTileFill.a));
            }
            return half4(glass, 1.0);
        }
    """.trimIndent() }

    const val HEIGHT_PROFILE = """
        float onbHeight(float x, float power) {
            float t = .5+.5*sqrt(clamp(x,0.0,1.0));
            float smoothHeight = 2.0*t*t*t*(t*(t*6.0-15.0)+10.0)-1.0;
            return 1.0-pow(clamp(1.0-smoothHeight,0.0,1.0),power);
        }

    """
    private const val OPTICS = HEIGHT_PROFILE + KyantGlassEngine.AGSL + """
        float3 onbTone(float3 color, float4 curve, float amount, float saturation, float brightness) {
            if (amount == 0.0) {
                return mix(float3(dot(color,float3(.2126,.7152,.0722))),color,saturation)+brightness;
            }
            float3 rgb = toLinearSrgb(clamp(color,0.0,1.0));
            float3 cone = pow(max(float3(dot(rgb,float3(.412221,.536333,.051446)),
                dot(rgb,float3(.211903,.680700,.107397)),dot(rgb,float3(.088302,.281719,.629979))),0.0),
                float3(1.0/3.0));
            float l = dot(cone,float3(.210454,.793618,-.004072));
            float t = clamp(l,0.0,1.0);
            float3 m = mix(curve.xyz,curve.yzw,t);
            float2 n = mix(m.xy,m.yz,t);
            cone += amount*(mix(n.x,n.y,t)-l);
            cone = cone*cone*cone;
            rgb = fromLinearSrgb(max(float3(dot(cone,float3(4.076742,-3.307712,.230970)),
                dot(cone,float3(-1.268438,2.609757,-.341319)),dot(cone,float3(-.004196,-.703419,1.707615))),0.0));
            return mix(float3(dot(rgb,float3(.2126,.7152,.0722))),rgb,saturation)+brightness;
        }

        float3 onbSample(float2 uv, float2 scale, float2 offset, float3 center) {
            float2 sampleAt = uv+(uMatrix*float3(offset/scale/scale,0.0)).xy;
            half4 sampleColor = uniBDFBitmap.eval(sampleAt);
            return mix(center, sampleColor.rgb/max(.001,sampleColor.a),smoothstep(.0,.8,sampleColor.a));
        }

        float3 onbRefract(float2 uv, float2 scale, float2 offset, float3 center) {
            float3 color = onbSample(uv,scale,offset,center);
            if (cpiPanelOptics.y > .0) {
                float spread = .08*cpiPanelOptics.y;
                color.r = onbSample(uv,scale,offset*(1.0+spread),center).r;
                color.b = onbSample(uv,scale,offset*(1.0-spread),center).b;
            }
            return color;
        }

        bool cpiControlSurface() {
            return !onbLauncher && cpiShadeAppearance.y < .5 && (onbPanelSurface.x == 1.0 || onbPanelSurface.x == 9.0);
        }

        bool onbPreservesWhite(half3 stock) {
            float fill = min(min(stock.r,stock.g),stock.b);
            return onbKeepWhite > .5 && (onbSelectionState > 1.5 ||
                (onbSelectionState > .5 && fill > .70 && max(max(stock.r,stock.g),stock.b)-fill < .17));
        }

        float cpiBrightnessMix(half3 stock, float captureAlpha) {
            if (cpiShadeAppearance.x == 1.0) return 0.0;
            if ((!cpiControlSurface() || cpiMaterialStyle == 1.0) && onbPreservesWhite(stock)) return 0.0;
            return smoothstep(0.0,.85,captureAlpha);
        }

        half3 cpiGlassBrightness(half3 color, float amount) {
            if (cpiShadeAppearance.x == 1.0 || amount <= 0.0) return color;
            return half3(clamp(float3(color)*mix(1.0,cpiShadeAppearance.x,amount),0.0,1.0));
        }

        half3 cpiControlGlass(half3 stock, half4 capture, float2 p, float2 uv, float2 scale,
                float sdf, bool nativeContour) {
            const float3 luma = float3(.2126,.7152,.0722);
            bool soft = cpiMaterialStyle == 0.0;
            float density = onbSoftGlass.x;
            float coverage = smoothstep(0.0,.85,capture.a);
            if (coverage < .001) return stock;

            float2 halfSize = max(float2(u_commonArray[4],u_commonArray[5]),float2(1.0));
            float radius = clamp(u_commonArray[6],0.0,min(halfSize.x,halfSize.y));
            float2 pos = p-float2(u_commonArray[2],u_size.y-u_commonArray[3]);
            float shortSide = 2.0*min(halfSize.x,halfSize.y);
            float inset = max(0.0,-(nativeContour ? sdf : kyantSd(pos,halfSize,radius)));
            float width = clamp(shortSide * (soft ? .27 : .39) * onbOptics.z,0.0,shortSide*.48);
            // Peak where the native 1.5px coverage ramp has already finished.
            float rimPeak = max(1.5,.75*density);
            float rimFalloff = density * (.48 + .72*max(0.0,cpiPanelOptics.x));
            float shoulder = max(rimPeak+rimFalloff*3.4,width*.56);
            float2 displacement = float2(0.0);
            float2 normal = float2(0.0);
            float fresnel = 0.0;
            float edgeLight = 0.0;
            float innerLight = 0.0;
            float innerShade = 0.0;
            if (uEnableMetaBall == 0 && inset < max(width,shoulder)) {
                normal = kyantNormal(pos,halfSize,radius);
                float power = max(0.0,onbToneControls.x);
                if (width > .01 && inset < width && power > 0.0 && cpiEngineBlur.w > 0.0) {
                    float t = clamp(inset/width,0.0,1.0);
                    float slope = 1.0-smoothstep(.04,1.0,t);
                    // The strongest bend sits in the body of the bevel, behind the rim.
                    float ray = (soft ? .22 : .64)*slope + (soft ? .78 : .36)*4.0*t*(1.0-t)*(1.0-t);
                    if (cpiMaterialStyle == 3.0)
                        ray = .72*slope + .28*kyantCircularProfile(1.0-t);
                    float depth = min(shortSide*(soft ? .14 : .34),density*(soft ? 13.0 : 32.0)) *
                        power/(.64+power);
                    displacement = -normal * min(shortSide*.38,depth*cpiEngineBlur.w) * ray;
                    fresnel = slope;
                }
                if (onbOptics.w > 0.0 && cpiPanelOptics.x != 0.0) {
                    float2 lamp = normalize(float2(-.4,-.6)+onbLampOffset+float2(.0001));
                    float facing = dot(normal,lamp);
                    float nearLight = clamp(facing,0.0,1.0);
                    float farLight = clamp(-facing,0.0,1.0);
                    float lightTaper = 1.0-smoothstep(rimPeak,rimPeak+rimFalloff,inset);
                    float coverageRamp = smoothstep(.0,rimPeak,inset);
                    float arc = .10 + .90*nearLight*nearLight + .60*farLight*farLight;
                    edgeLight = coverageRamp*lightTaper*arc;
                    float bevel = smoothstep(0.0,rimPeak,inset) *
                        (1.0-smoothstep(rimPeak*.72,shoulder,inset));
                    innerLight = bevel*(.17+.43*nearLight+.40*farLight);
                    innerShade = bevel*(.25+.75*(1.0-nearLight)*(1.0-nearLight));
                }
            }

            float3 center = capture.rgb/max(.001,capture.a);
            float3 color = center;
            if (dot(displacement,displacement) > .01) color = onbRefract(uv,scale,displacement,center);
            float3 reflected = center;
            if (cpiEngineBlur.x > 0.0 && cpiEngineBlur.y > 0.0) {
                float blur = cpiEngineBlur.x*.54;
                float2 axis = mix(float2(.895,.447),float2(-normal.y,normal.x)*.58,fresnel)*blur;
                float2 across = mix(float2(-.447,.895),normal*.15,fresnel)*blur;
                float3 side = onbSample(uv,scale,displacement+axis,color);
                reflected = onbSample(uv,scale,displacement-across,color);
                float3 diffuse = .2*(color + side + reflected +
                    onbSample(uv,scale,displacement-axis,color) + onbSample(uv,scale,displacement+across,color));
                color = mix(color,diffuse,cpiEngineBlur.y);
            }

            float local = clamp(dot(color,luma),0.0,1.0);
            float glare = smoothstep(.28,.83,local);
            float3 body = color*(soft ? .88 : .99-.14*glare) + (soft ? .065 : .049)+.040*(1.0-glare);
            float3 stockColor = float3(stock);
            float chroma = max(max(stockColor.r,stockColor.g),stockColor.b)-min(min(stockColor.r,stockColor.g),stockColor.b);
            float originalChroma = max(max(center.r,center.g),center.b)-min(min(center.r,center.g),center.b);
            float tint = .10 + .52*smoothstep(.08,.38,chroma-originalChroma);
            body = mix(body,stockColor,tint) * cpiEngineBlur.z;
            // A diffuse bloom for Soft Light and a narrow highlight with an inner reflection for Liquid Glass.
            float shine = min(onbOptics.w,2.0);
            body += shine*(edgeLight*(soft ? mix(.13,.04,glare) : mix(.43,.19,glare)) +
                innerLight*(mix(float3(soft ? .30 : .12),reflected,.67)-.34*body)*
                    (soft ? mix(.68,.30,glare) : mix(.66,.43,glare)) -
                innerShade*(soft ? mix(.01,.05,glare) : mix(.025,.12,glare)));
            body = mix(float3(dot(body,luma)),body,onbToneControls.y)+onbToneControls.z;
            body += (body-.5)*onbTint.y*.6 + float3(.10,.015,-.10)*onbTint.x*(1.0-abs(2.0*local-1.0));
            body = mix(body,float3(onbDimming < 0.0 ? 1.0 : 0.0),
                abs(onbDimming)*(onbDimming < 0.0 ? .24 : .50));
            return half3(mix(stockColor,clamp(body,0.0,1.0),coverage*onbOptics.x));
        }

        half3 onbMaterial(half3 stock, half4 capture, float2 p, float2 uv, float2 scale, float sdf, bool rounded) {
            float density = onbSoftGlass.x;
            float shortSide = min(u_size.x,u_size.y);
            bool workspace = onbLauncher && onbPreviewFolder > .5;
            bool widget = workspace && onbPreviewFolder > 1.5;
            bool folder = workspace && !widget;
            bool slider = !onbLauncher && u_size.y > u_size.x*1.65 && u_size.x < 110.0*density;
            bool volumeTrack = onbPanelSurface.x == 2.0 && slider;
            bool volumeMore = onbPanelSurface.x == 6.0;
            bool sideVolumeGlass = volumeTrack || volumeMore;
            bool externalPanel = onbPanelSurface.x == 4.0 || onbPanelSurface.x == 5.0 || onbPanelSurface.x == 7.0;
            float fill = min(min(stock.r,stock.g),stock.b);
            if (onbPreservesWhite(stock)) return stock;
            if (cpiControlSurface() && cpiMaterialStyle != 1.0)
                return cpiControlGlass(stock,capture,p,uv,scale,sdf,rounded);
            float showMaterial = (1.0-smoothstep(.82,.97,fill))*smoothstep(.0,.85,capture.a);
            if (showMaterial < .001) return stock;
            float3 color = capture.rgb/max(.001,capture.a);
            bool frosted = cpiMaterialStyle == 1.0;
            bool liquid = cpiMaterialStyle == 2.0;
            bool kyant = cpiMaterialStyle == 3.0;
            bool diffused = onbPanelSurface.x > .5 || widget;
            float diffusion = diffused || frosted ? onbOptics.y : onbOptics.y-1.0;
            bool customPanel = cpiEngineBlur.x >= 0.0;
            if (customPanel ? cpiEngineBlur.x > 0.0 && cpiEngineBlur.y > 0.0 : diffusion > 0.0) {
                float radius = widget ? 12.0 : (onbPanelSurface.x == 2.0 || volumeMore ? 23.0 : (onbPanelSurface.x == 4.0 ? 26.0 : 17.0));
                float spread = customPanel ? cpiEngineBlur.x*.54 : min(.28*shortSide,radius*density)*diffusion;
                float2 axis = float2(.895,.447)*spread;
                float2 across = float2(-axis.y,axis.x);
                float3 blurred = .20*(color + onbSample(uv,scale,axis,color) + onbSample(uv,scale,-axis,color)
                    + onbSample(uv,scale,across,color) + onbSample(uv,scale,-across,color));
                color = customPanel ? mix(color,blurred,cpiEngineBlur.y) : blurred;
            }
            float3 original = color;
            float edge = min((workspace?16.7:(slider?20.0:24.0))*density,.45*shortSide);
            if (sideVolumeGlass) edge = min(9.0*density,.18*shortSide);
            edge = min(edge*onbOptics.z,.49*shortSide);
            if (kyant && customPanel) edge = shortSide*clamp(onbOptics.z*.166,0.0,.49);
            float glintWidth = customPanel ?
                (cpiPanelOptics.x > .0 ? max(.7,shortSide*(.008+.055*cpiPanelOptics.x)) : 0.0) :
                max(.7,shortSide*(kyant?.027:.04));
            float opticalReach = liquid || kyant || customPanel ? max(edge,glintWidth) : edge;
            float thickness = min((workspace?33.3:26.7)*density,.5*shortSide);
            float inset = -sdf;
            float shine = 0.0;
            float stockShine = 0.0;
            if (!frosted && rounded && uEnableMetaBall == 0 && inset >= 0.0 && inset < opticalReach &&
                u_commonArray[6] > 0.0 && (onbLauncher || onbToneControls.x > 0.0 || onbOptics.w > 0.0)) {
                float2 halfSize = max(float2(u_commonArray[4],u_commonArray[5]),float2(1.0));
                float radius = min(u_commonArray[6],min(halfSize.x,halfSize.y));
                float2 pos = p-float2(u_commonArray[2],u_size.y-u_commonArray[3]);
                float2 q = abs(pos)-halfSize+radius;
                float2 corner = max(q,0.0);
                float2 direction = length(corner) > .001 ? normalize(corner) :
                    (q.x>q.y ? float2(1,0) : float2(0,1));
                if (liquid || kyant || customPanel) {
                    // Both lenses sample the same compositor image as the stock material.
                    // Blend the normals at the diagonal to prevent a seam in rounded corners.
                    float blend = max(1.0,min(radius*.22,min(halfSize.x,halfSize.y)*.07));
                    float2 weights = corner+blend*exp(clamp((q-max(q.x,q.y))/blend,-16.0,0.0));
                    float2 rimNormal = normalize(weights)*clamp(pos/blend,-1.0,1.0);
                    float force = onbToneControls.x;
                    if (force > 0.0 && inset < edge && cpiEngineBlur.w > 0.0) {
                        float t = 1.0-inset/edge;
                        float bend = kyant ? kyantCircularProfile(t) :
                            (liquid ? t*t*(3.0-2.0*t) : 1.0-onbHeight(1.0-t,3.8));
                        float depth = thickness*(kyant?.65:.40)*force/(1.0+.65*force)*cpiEngineBlur.w;
                        float2 ray = kyant
                            ? normalize(rimNormal+.28*pos/max(length(pos),.001)+float2(.0001))
                            : rimNormal;
                        float3 center = capture.rgb/max(.001,capture.a);
                        color += onbRefract(uv,scale,-ray*(bend*depth),center)-center;
                    }
                    if (glintWidth > 0.0 && inset < glintWidth) {
                        float2 lamp = float2(-.4,-.6)+onbLampOffset;
                        float angle = atan(lamp.y,lamp.x);
                        float rim = 1.0-smoothstep(0.0,glintWidth,inset);
                        shine = rim * kyantDirectionalHighlight(rimNormal,angle,kyant?1.25:1.9);
                    }
                } else {
                float uH = clamp(inset / edge, 0.0, 1.0);
                float rH = sqrt(uH);
                float tH = .5 + .5 * rH;
                float smoothH = 2.0 * tH * tH * tH * (tH * (tH * 6.0 - 15.0) + 10.0) - 1.0;
                float qH = clamp(1.0 - smoothH, 0.0, 1.0);
                float q28 = qH > 0.0 ? pow(qH, 2.8) : 0.0;
                float depth = 1.0 - q28 * qH;
                float omt = 1.0 - tH;
                float slope = 57.0 * q28 * tH * tH * omt * omt / max(rH, sqrt(.5 / max(edge, 1.0)));
                float3 normal = normalize(float3(direction*sign(pos)*slope,1.0));
                float2 reflectAt = normal.xy*(2.0*normal.z) * min((workspace?175.0:266.7)*density,2.25*shortSide)*(1.0-depth);
                float3 reflection = onbSample(uv,scale,reflectAt,original);
                if (onbToneControls.x > 0.0) {
                    float2 ray = refract(float3(0,0,-1),normal,slider||workspace ? .3333:.25).xy;
                    float2 transmit = ray*2.0*mix(max(thickness-edge,0.0),thickness,depth);
                    float3 centerSample = capture.rgb/max(.001,capture.a);
                    float3 refracted = onbSample(uv,scale,transmit,centerSample);
                    color += onbToneControls.x*(mix(refracted,reflection,(workspace?.38:.68)*qH) - centerSample);
                }
                color = clamp(color,0.0,1.0);
                const float3 lumaSoft = float3(.2126,.7152,.0722);
                color += onbOptics.w * reflection * ((workspace?.13:.21)*(1.0-depth)) *
                    (.3+.7*clamp(1.9-2.15*dot(color,lumaSoft),0.0,1.0));
                float3 lamp = normalize(float3(float2(-.4,-.6) + onbLampOffset,-.8));
                float2 light = max(float2(dot(normal,lamp),dot(normal,float3(-lamp.xy,lamp.z))),0.0);
                float2 arc = max(1.0-.602*sqrt(max(1.0-light,0.0)),0.0);
                shine = dot(light*arc,workspace?float2(1.8,1.0):float2(1.4,.7));
                if (onbLauncher && !workspace) {
                    float3 baseLamp = normalize(float3(-.4,-.6,-.8));
                    float2 baseLight = max(float2(dot(normal,baseLamp),dot(normal,float3(-baseLamp.xy,baseLamp.z))),0.0);
                    stockShine = dot(baseLight*(1.0-.602*sqrt(max(1.0-baseLight,0.0))),float2(1.4,.7));
                }
                }
            }
            const float3 weights = float3(.2126,.7152,.0722);
            float luminance = dot(color,weights);
            if (workspace) {
                // Wallpaper-backed cards and folder previews share a neutral transmission profile.
                float3 transmitted = mix(float3(luminance),color,.90);
                float neutral = mix(.82,.32,smoothstep(.18,.80,luminance));
                color = mix(transmitted,float3(neutral),.13);
            } else if (onbPanelSurface.x == 3.0 || onbPanelSurface.x == 8.0) {
                float3 glass = onbTone(color,float4(0.0,2.0,.3,.4),.15,1.4,.08);
                color = mix(glass,float3(stock),.32);
            } else if (sideVolumeGlass || externalPanel) {
                // The side-key track already has a dark platform tint. Light the diffused
                // backdrop directly so the center keeps the wallpaper's hue.
                color += .10*(1.0-luminance)*(1.0-luminance);
            } else {
                // Control-center sliders share the panel's exposure, including their unfilled track.
                color = onbTone(color,float4(.67,.16,.09,0.0),.24,1.4,-.02);
                float peak = max(max(color.r,color.g),color.b);
                color *= 1.0-.12*smoothstep(.34,.82,peak);
            }
            // Keep state tints, including filled sliders, while replacing the neutral vendor blend.
            float stockChroma = max(max(stock.r,stock.g),stock.b)-min(min(stock.r,stock.g),stock.b);
            float captureChroma = max(max(original.r,original.g),original.b)-min(min(original.r,original.g),original.b);
            float stateTint = smoothstep(.18,.50,stockChroma-captureChroma);
            if (widget) {
                color += .70*(dot(stock,weights)-dot(color,weights));
            }
            float3 body = externalPanel ? color : mix(color,float3(stock),(folder ? 0.0 : (slider || volumeMore ? .18 : .10))+.52*stateTint);
            if (onbPanelSurface.x > .5) {
                float localLuma = dot(body,weights);
                float diffuse = mix(onbPanelSurface.y,localLuma,.52);
                float coverage = frosted ? .52 : (liquid || kyant ? .17 :
                    (onbPanelSurface.x == 2.0 || volumeMore ? .48 : (onbPanelSurface.x == 3.0 || onbPanelSurface.x == 8.0 ? .22 :
                    (externalPanel ? .20 : .34))));
                float3 diffuseColor = float3(diffuse);
                // Keep the exposure of the frosted surface while transmitting its blurred backdrop hue.
                if (sideVolumeGlass || externalPanel) diffuseColor += .84*(body-localLuma);
                body = mix(body,diffuseColor,coverage*(1.0-.65*stateTint));
            }
            body *= cpiEngineBlur.z;
            float y = clamp(dot(body,weights),0.0,1.0);
            float ambient = smoothstep(0.0,.5,y);
            float weight = smoothstep(0.0,1.0,shine)*mix(.75,.4,ambient);
            float3 highlight = min((body+mix(1.0-y,y,ambient))*weight, float3(workspace?.115:.16));
            float3 baseHighlight = min((body+mix(1.0-y,y,ambient))*(smoothstep(0.0,1.0,stockShine)*mix(.75,.4,ambient)),float3(.16));
            body += onbOptics.w*highlight;
            float bottom = smoothstep(0.0,1.0,p.y/max(1.0,u_size.y));
            body += (workspace?.009:.018)*bottom*bottom;
            if (onbLauncher && !workspace) {
                // Preserve the adaptive tint on search/menu surfaces at the default settings.
                body = mix(float3(stock),dot(stock,weights)+original-dot(original,weights),.08);
                body += (onbOptics.w-1.0)*highlight + (onbToneControls.x-1.0)*(color-original)*.12;
                body += highlight-baseHighlight;
            }
            body = mix(float3(dot(body,weights)),body,onbToneControls.y)+onbToneControls.z;
            body += (body-.5)*onbTint.y*.6;
            body += float3(.10,.015,-.10)*onbTint.x*(1.0-abs(2.0*y-1.0));
            body = mix(body, float3(onbDimming < 0.0 ? 1.0 : 0.0),
                abs(onbDimming) * (onbDimming < 0.0 ? .24 : .50));
            return half3(mix(stock,clamp(body,0.0,1.0),showMaterial*onbOptics.x));
        }
    """
}
