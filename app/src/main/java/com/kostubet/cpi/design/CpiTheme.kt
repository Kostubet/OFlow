package com.kostubet.cpi.design

import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.theme.Colors
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme

internal fun cpiColorScheme(dark: Boolean): Colors {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    // The light text on a filled control needs a deeper red than a glyph on a dark card.
    val fill = if (dark) Color(0xFFCE202B) else Color(0xFFC71C27)
    val accent = if (dark) Color(0xFFFF605B) else fill
    val gentle = accent.copy(alpha = if (dark) 0.22f else 0.12f)
    val background = if (dark) Color(0xFF100D0E) else Color(0xFFF7F4F4)
    val card = if (dark) Color(0xFF211C1E) else Color.White
    val elevated = if (dark) Color(0xFF32292C) else Color(0xFFFFFBFC)
    return base.copy(
        primary = fill,
        onPrimary = Color.White,
        secondary = gentle,
        primaryTextOnPopup = accent,
        primaryText = accent,
        labelTheme = accent,
        link = accent,
        disable = accent.copy(alpha = 0.3f),
        containerTheme = fill,
        containerThemeHalftone = gentle,
        textColorHighlight = gentle,
        focus = gentle,
        focusOutline = accent.copy(alpha = 0.46f),
        tips = accent,
        additional = accent,
        assist = accent,
        background = background,
        backgroundWithCard = background,
        backgroundElevatedWithCard = background,
        backgroundElevated = card,
        surfaceWithCard = background,
        surface = if (dark) card else Color.White,
        surfaceContainerHighest = card,
        card = card,
        cardBackground = card,
        cardPressed = if (dark) Color(0xFF352A2E) else Color(0xFFFAE9ED),
        backgroundTop = elevated,
        surfaceTop = elevated,
        bar = if (dark) card else Color(0xFFFFFAFB),
        bottomBar = if (dark) card else Color(0xFFFFFAFB),
    )
}
