package com.kostubet.cpi.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.ScrollBehavior
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.glowScrollOffsetPx
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.TopAppBarGlow
import io.github.suqi8.coui.kmp.blur.TopAppBarGlowDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

@Composable
internal fun ModuleCatalogHeader(
    title: String,
    refreshed: Boolean,
    searchState: TopAppBarSearchState,
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
    query: String,
    onQueryChange: (String) -> Unit,
    searching: Boolean,
    onSearch: (Boolean) -> Unit,
    searchModifier: Modifier,
    restartButton: @Composable () -> Unit,
) {
    val colors = COUITheme.colorScheme
    val insets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val sideInsets = Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Box {
                if (backdrop != null) {
                    TopAppBarGlow(
                        backdrop = backdrop,
                        scrollOffsetPx = scrollBehavior.glowScrollOffsetPx(),
                        isDark = colors.isDark,
                        baseColor = colors.backgroundWithCard,
                        blurRadiusPx = 44f,
                        enabled = true,
                    )
                } else {
                    val base = colors.backgroundWithCard
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        0f to base,
                        0.78f to base,
                        1f to base.copy(alpha = 0f),
                    )))
                }
            }
            Text(
                title,
                modifier = sideInsets.padding(horizontal = 24.dp).semantics { heading() },
                style = COUITheme.textStyles.headlineL,
                fontSize = if (refreshed) 36.sp else 40.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = sideInsets.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModuleSearchBar(query, onQueryChange, searching, onSearch, Modifier.weight(1f).then(searchModifier))
                if (!searching) restartButton()
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val heading = measurables[1].measure(loose)
        val row = measurables[2].measure(loose)
        val titleSpace = maxOf((if (refreshed) 88.dp else 104.dp).roundToPx(), heading.height + 24.dp.roundToPx())
        val state = scrollBehavior.state
        val limit = -titleSpace.toFloat()
        if (state.heightOffsetLimit != limit) state.heightOffsetLimit = limit
        val titleFraction = (1f + state.displayedHeightOffset / titleSpace).coerceIn(0f, 1f) *
            (1f - searchState.progress.coerceIn(0f, 1f))
        val rowTop = insets.getTop(this) + 6.dp.roundToPx() + (titleSpace * titleFraction).roundToInt()
        val height = rowTop + row.height + 7.dp.roundToPx()
        val frost = measurables[0].measure(Constraints.fixed(
            constraints.maxWidth,
            height + TopAppBarGlowDefaults.ExtraHeight.roundToPx(),
        ))
        layout(constraints.maxWidth, height) {
            frost.placeRelative(0, 0)
            if (titleFraction > 0f) {
                heading.placeRelativeWithLayer(0, rowTop - heading.height - 12.dp.roundToPx()) {
                    alpha = titleFraction * titleFraction
                    transformOrigin = TransformOrigin(if (layoutDirection == LayoutDirection.Rtl) 1f else 0f, 1f)
                    scaleX = 0.86f + 0.14f * titleFraction
                    scaleY = scaleX
                }
            }
            row.placeRelative(0, rowTop)
        }
    }
}
