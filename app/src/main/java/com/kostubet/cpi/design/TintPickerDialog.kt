package com.kostubet.cpi.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import io.github.suqi8.coui.kmp.basic.HsvAlphaSlider
import io.github.suqi8.coui.kmp.basic.HsvHueSlider
import io.github.suqi8.coui.kmp.basic.HsvSaturationSlider
import io.github.suqi8.coui.kmp.basic.HsvValueSlider
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.drawCheckerboard
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private val wheelColors = (0..6).map { Color.hsv(it * 60f, 1f, 1f) }
private val grid = listOf((0..7).map { Color.hsv(0f, 0f, 1f - it / 7f) }) +
    listOf(0.35f, 0.6f, 0.85f, 1f, 1f).mapIndexed { row, value ->
        (0..7).map { Color.hsv(it * 45f, if (row == 4) .3f else .9f, value) }
    }

@Composable
internal fun TintPickerDialog(target: TintTarget?, settings: Settings, dismiss: () -> Unit) {
    if (target == null) return
    val current = target.read(settings)
    var draft by remember(target) { mutableStateOf(current) }
    var mode by remember(target) { mutableIntStateOf(0) }
    var swatches by remember(target) { mutableStateOf(settings.savedTintSwatches()) }
    val wallpaper = target.wallpaper?.let { settings.read(target.row, false, it) } == true
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    val modes = listOf(stringResource(R.string.ui_tint_wheel), stringResource(R.string.ui_tint_grid),
        stringResource(R.string.ui_tint_sliders))

    OverlayDialog(
        show = true,
        title = target.row.title,
        backgroundModifier = blur?.backgroundModifier ?: Modifier,
        backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
        materialStroke = blur != null,
        renderInRootScaffold = false,
        onDismissRequest = dismiss,
        onDismissFinished = {},
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DetailPageSegment(
                labels = modes,
                selectedIndex = mode,
                onSelect = { mode = it },
                modifier = Modifier.fillMaxWidth(),
                choices = emptyList(),
                material = false,
                dragAnimation = false,
            )
            when (mode) {
                0 -> TintWheel(draft, { draft = it }, Modifier.widthIn(max = 218.dp).fillMaxWidth().aspectRatio(1f))
                1 -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))) {
                    grid.forEach { line ->
                        Row(Modifier.fillMaxWidth()) {
                            line.forEach { shade ->
                                val next = draft.select(shade)
                                Box(Modifier.weight(1f).aspectRatio(1f).background(shade)
                                    .semantics { contentDescription = next.hexLabel() }
                                    .clickable(role = Role.Button) { draft = next })
                            }
                        }
                    }
                }
                else -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    PickerLabel(stringResource(R.string.ui_tint_hue), "${draft.hue.toInt()}°")
                    HsvHueSlider(draft.hue, { draft = draft.copy(hue = it * 360f) })
                    PickerLabel(stringResource(R.string.ui_tint_saturation), "${(draft.saturation * 100).toInt()}%")
                    HsvSaturationSlider(draft.hue, draft.saturation, { draft = draft.copy(saturation = it) })
                    PickerLabel(stringResource(R.string.ui_tint_brightness), "${(draft.brightness * 100).toInt()}%")
                    HsvValueSlider(draft.hue, draft.saturation, draft.brightness, { draft = draft.copy(brightness = it) })
                }
            }
            if (target.opacity != null) {
                PickerLabel(stringResource(R.string.ui_tint_alpha), "${(draft.opacity * 100).toInt()}%")
                HsvAlphaSlider(draft.hue, draft.saturation, draft.brightness, draft.opacity,
                    { draft = draft.copy(opacity = it) })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TintSwatch(draft.color, draft.hexLabel())
                Text(draft.hexLabel(), modifier = Modifier.weight(1f), color = COUITheme.colorScheme.labelSecondary)
                val add = stringResource(R.string.ui_tint_add_swatch)
                Box(Modifier.size(44.dp).clip(CircleShape)
                    .background(COUITheme.colorScheme.cardBackground)
                    .semantics { contentDescription = add }
                    .clickable(role = Role.Button) { swatches = settings.saveTintSwatch(draft.color.toArgb()) },
                    contentAlignment = Alignment.Center) {
                    Text("+", color = COUITheme.colorScheme.labelPrimary, style = COUITheme.textStyles.bodyL)
                }
            }
            if (swatches.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    swatches.chunked(4).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            line.forEach { stored ->
                                val shade = Color(stored)
                                val selected = draft.select(shade)
                                TintSwatch(shade, selected.hexLabel()) {
                                    draft = selected.copy(opacity = if (target.opacity != null) shade.alpha else 1f)
                                }
                            }
                        }
                    }
                }
            }
        }
        val applyLabel = stringResource(if (wallpaper) R.string.ui_tint_apply_manual else R.string.ui_config_apply)
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = dismiss),
            positive = DialogButtonBarAction(applyLabel, recommended = true, onClick = {
                target.apply(settings, draft)
                dismiss()
            }),
        )
    }
}

@Composable
private fun PickerLabel(title: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, style = COUITheme.textStyles.bodyS)
        Text(value, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun TintSwatch(color: Color, label: String, pick: (() -> Unit)? = null) {
    val modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
        .semantics { contentDescription = label }
    Box(if (pick != null) modifier.clickable(role = Role.Button, onClick = pick) else modifier) {
        Box(Modifier.matchParentSize().drawCheckerboard().background(color)
            .border(1.dp, COUITheme.colorScheme.labelSecondary.copy(alpha = .35f), RoundedCornerShape(10.dp)))
    }
}

@Composable
private fun TintWheel(value: TintSelection, change: (TintSelection) -> Unit, modifier: Modifier) {
    val current by rememberUpdatedState(value)
    val update by rememberUpdatedState(change)
    Canvas(modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val extent = minOf(size.width, size.height).toFloat()
            val center = Offset(size.width * .5f, size.height * .5f)
            val delta = down.position - center
            val radius = delta.getDistance()
            val halfSide = extent * .21f
            val ring = radius in extent * .35f..extent * .50f
            if (ring || (kotlin.math.abs(delta.x) <= halfSide && kotlin.math.abs(delta.y) <= halfSide)) {
                fun select(position: Offset) {
                    val point = position - center
                    val next = if (ring) {
                        val angle = (atan2(point.y.toDouble(), point.x.toDouble()) * 180 / PI + 360) % 360
                        current.copy(hue = angle.toFloat())
                    } else {
                        current.copy(saturation = ((point.x + halfSide) / (halfSide * 2)).coerceIn(0f, 1f),
                            brightness = ((halfSide - point.y) / (halfSide * 2)).coerceIn(0f, 1f))
                    }
                    update(next)
                }
                select(down.position)
                down.consume()
                do {
                    val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (pointer.pressed) select(pointer.position)
                    pointer.consume()
                } while (pointer.pressed)
            }
        }
    }) {
        val extent = size.minDimension
        val radius = extent * .423f
        drawCircle(Brush.sweepGradient(wheelColors, center), radius = radius, style = Stroke(extent * .14f))
        val halfSide = extent * .21f
        val topLeft = center - Offset(halfSide, halfSide)
        val side = halfSide * 2
        val square = Size(side, side)
        drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(value.hue, 1f, 1f)),
            topLeft.x, topLeft.x + side), topLeft, square)
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black),
            topLeft.y, topLeft.y + side), topLeft, square)
        val radians = (value.hue * PI / 180).toFloat()
        val huePoint = center + Offset(cos(radians), sin(radians)) * radius
        val valuePoint = topLeft + Offset(value.saturation * side, (1f - value.brightness) * side)
        for (marker in listOf(huePoint, valuePoint)) {
            drawCircle(Color.Black, 7.dp.toPx(), marker, style = Stroke(3.dp.toPx()))
            drawCircle(Color.White, 7.dp.toPx(), marker, style = Stroke(1.5.dp.toPx()))
        }
    }
}
