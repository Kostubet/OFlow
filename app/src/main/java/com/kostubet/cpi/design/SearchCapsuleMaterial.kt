package com.kostubet.cpi.design

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.cosmod.launcherglass.ui.onextbox.ColorOsToolbarGlass
import com.cosmod.launcherglass.ui.onextbox.ColorOsTopBarMaterialView
import com.cosmod.launcherglass.ui.onextbox.LocalChromeNativeBlurEnabled
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun SearchCapsuleMaterial(modifier: Modifier) {
    val dark = COUITheme.colorScheme.background.luminance() < 0.5f
    val nativeBlurEnabled = LocalChromeNativeBlurEnabled.current
    val fallbackColor = ColorOsToolbarGlass.fallbackColor(
        COUITheme.colorScheme.surfaceContainerHighest,
        COUITheme.colorScheme.surface,
    )
    AndroidView(
        factory = { context ->
            ColorOsTopBarMaterialView(
                context = context,
                darkTheme = dark,
                fallbackColor = fallbackColor.toArgb(),
                searchCapsule = false,
                nativeBlurEnabled = nativeBlurEnabled,
            )
        },
        update = { view ->
            view.updateAppearance(dark, fallbackColor.toArgb(), nativeBlurEnabled)
            view.updateSearchProgress(1f)
        },
        modifier = modifier,
    )
}
