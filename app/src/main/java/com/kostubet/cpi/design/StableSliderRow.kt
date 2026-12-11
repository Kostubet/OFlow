package com.kostubet.cpi.design

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun StableSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    title: String?,
    summary: String?,
    label: String,
    initialLabel: String?,
    material: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val fontSize = COUITheme.textStyles.bodyS.fontSize
    val style = COUITheme.textStyles.bodyM.copy(fontSize = fontSize, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = remember(initialLabel, style, measurer, density) {
        val sampleMax = measurer.measure("888%", style, maxLines = 1, softWrap = false).size.width
        val initialWidth = initialLabel?.let {
            measurer.measure(it, style, maxLines = 1, softWrap = false).size.width
        } ?: 0
        with(density) { maxOf(sampleMax, initialWidth).toDp() }
    }
    SliderPreference(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        title = title,
        summary = summary,
        valueRange = 0f..100f,
        material = material,
        endActions = {
            Text(
                text = label,
                modifier = Modifier.width(width),
                color = COUITheme.colorScheme.labelSecondary,
                style = style,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        },
    )
}

