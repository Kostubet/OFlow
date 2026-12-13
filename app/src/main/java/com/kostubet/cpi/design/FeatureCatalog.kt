package com.kostubet.cpi.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SegmentButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Favorites
import io.github.suqi8.coui.kmp.icon.extended.FavoritesFill
import io.github.suqi8.coui.kmp.icon.extended.Layers
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class FeatureStyle { Favorites, List }

internal fun featureGroupRoute(group: Group) = "feature-category-${group.rows.first().id}"

private val categoryLabels = mapOf(
    "Рабочий стол" to "Рабочий стол",
    "Система и уведомления" to "Система",
    "Камера" to "Камера",
    "Звук и вибрация" to "Звук",
    "Общее" to "Общее",
    "Профили и конфиги" to "Конфиги",
)
internal val catalogGutter = 16.dp
private val tileSpacing = 10.dp

@Composable
internal fun FeatureCatalogContent(
    chrome: CouiPageContentScope,
    padding: PaddingValues,
    listState: LazyListState,
    modifier: Modifier,
    fallback: LazyListScope.() -> Unit,
    isFeatures: Boolean,
    catalog: Catalog,
    settings: Settings,
    open: (String) -> Unit,
) {
    if (isFeatures && settings.featureStyle != FeatureStyle.List) {
        FeatureCatalogList(chrome, padding, catalog.featureGroups, settings, modifier, open)
    } else {
        PageList(chrome, padding, listState, modifier, content = fallback)
    }
}

@Composable
private fun FeatureCatalogList(
    chrome: CouiPageContentScope,
    padding: PaddingValues,
    groups: List<Group>,
    settings: Settings,
    modifier: Modifier,
    open: (String) -> Unit,
) {
    if (groups.isEmpty()) return
    key(settings.featureStyle) {
        var expanded by rememberSaveable { mutableStateOf<String?>(featureGroupRoute(groups.first())) }
        PageList(chrome, padding, rememberLazyListState(), modifier) {
            when (settings.featureStyle) {
                FeatureStyle.Favorites -> item(key = "favorites-catalog") {
                    FavoritesCatalog(groups, settings, open)
                }
                FeatureStyle.List -> Unit
            }
        }
    }
}

private fun LazyListScope.categoryTiles(groups: List<Group>, open: (String) -> Unit) {
    groups.chunked(2).forEach { pair ->
        item(key = featureGroupRoute(pair.first())) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = catalogGutter).padding(bottom = tileSpacing),
                horizontalArrangement = Arrangement.spacedBy(tileSpacing),
            ) {
                pair.forEach { group ->
                    Card(
                        modifier = Modifier.weight(1f).heightIn(min = 132.dp),
                        cornerRadius = 20.dp,
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 18.dp),
                        onClick = { open(featureGroupRoute(group)) },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(categoryIcon(group.title), null, Modifier.size(37.dp), tint = COUITheme.colorScheme.labelTheme)
                            Spacer(Modifier.height(9.dp))
                            Text(
                                categoryLabels[group.title] ?: group.title,
                                style = COUITheme.textStyles.headlineXS,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CollapsibleCategory(
    group: Group, expanded: Boolean, settings: Settings, open: (String) -> Unit, toggle: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = catalogGutter).padding(bottom = 8.dp),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(vertical = 2.dp),
    ) {
        val isEn = settings.isEn
        BasicComponent(
            modifier = Modifier.semantics {
                stateDescription = if (expanded) {
                    if (isEn) "Expanded" else "Развёрнуто"
                } else {
                    if (isEn) "Collapsed" else "Свёрнуто"
                }
            },
            title = group.title,
            startAction = { Icon(categoryIcon(group.title), null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTheme) },
            endIcon = {
                Icon(if (expanded) COUIIcons.ExpandMore else COUIIcons.ChevronForward, null,
                    Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary)
            },
            onClick = toggle,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
        )
        AnimatedVisibility(visible = expanded) {
            CatalogRows(group.rows, settings, open, icons = false)
        }
    }
}

@Composable
private fun FavoritesCatalog(groups: List<Group>, settings: Settings, open: (String) -> Unit) {
    val pagerState = rememberPagerState { groups.size }
    val density = LocalDensity.current
    val transitionalBlur = remember(density) {
        with(density) {
            (1..10).map { step ->
                val radius = (step * .95f).dp.toPx()
                BlurEffect(radius, radius, TileMode.Decal)
            }
        }
    }
    val categoryLabels = remember(groups) { groups.map { categoryLabels[it.title] ?: it.title } }
    Column(Modifier.fillMaxWidth()) {
        FavoriteRail(groups, settings, open)
        CategorySelector(categoryLabels, pagerState)
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            contentPadding = PaddingValues(horizontal = catalogGutter),
            pageSpacing = 8.dp,
            verticalAlignment = Alignment.Top,
            flingBehavior = PagerDefaults.flingBehavior(pagerState, snapAnimationSpec = spring(.82f, Spring.StiffnessMediumLow)),
            key = { featureGroupRoute(groups[it]) },
        ) { category ->
            Card(
                Modifier.fillMaxWidth().graphicsLayer {
                    val distance = abs(pagerState.getOffsetDistanceInPages(category)).coerceIn(0f, 1f)
                    val scale = 1f - .19f * distance
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - .68f * distance
                    val blurStep = (distance * transitionalBlur.size).roundToInt()
                    renderEffect = transitionalBlur.getOrNull(blurStep - 1)
                },
                cornerRadius = 20.dp,
                insideMargin = PaddingValues(vertical = 3.dp),
            ) {
                CatalogRows(groups[category].rows, settings, open, icons = true)
            }
        }
    }
}

@Composable
private fun CategorySelector(labels: List<String>, pager: PagerState) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val material = LocalCouiBlurEnabled.current
    val dark = COUITheme.colorScheme.isDark
    val style = SegmentButtonDefaults.textStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val inset = with(density) { SegmentButtonDefaults.Padding.roundToPx() }
    val widths = remember(labels, style, measurer, density) {
        with(density) {
            val textPadding = 2 * SegmentButtonDefaults.SegmentPaddingHorizontal.roundToPx()
            val minWidth = SegmentButtonDefaults.SegmentMinWidth.roundToPx()
            labels.map { label ->
                val width = measurer.measure(label, style, maxLines = 1, softWrap = false, constraints = Constraints()).size.width
                maxOf(width + textPadding, minWidth)
            }
        }
    }
    val selected = pager.targetPage.coerceIn(labels.indices)
    LaunchedEffect(selected, widths, scroll.viewportSize) {
        if (scroll.maxValue == Int.MAX_VALUE || scroll.viewportSize == 0) return@LaunchedEffect
        val start = inset + widths.take(selected).sum()
        val end = start + widths[selected] + inset
        val edge = when {
            start - inset < scroll.value -> start - inset
            end > scroll.value + scroll.viewportSize -> end - scroll.viewportSize
            else -> scroll.value
        }
        if (edge != scroll.value) scroll.animateScrollTo(
            edge.coerceIn(0, scroll.maxValue),
            spring(stiffness = Spring.StiffnessMediumLow),
        )
    }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = catalogGutter).padding(bottom = 12.dp)) {
        // Share the search capsule material. The selector only paints its moving selection.
        SearchCapsuleMaterial(Modifier.matchParentSize())
        SegmentButton(
            items = labels,
            selectedIndex = selected,
            onSelectedIndexChange = { index ->
                scope.launch { pager.animateScrollToPage(index, animationSpec = spring(.82f, Spring.StiffnessMediumLow)) }
            },
            modifier = Modifier.clip(CircleShape).horizontalScroll(scroll).widthIn(min = maxWidth),
            responsiveWidthEnabled = false,
            materialEffect = false,
            dragAnimationEnabled = material,
            colors = SegmentButtonDefaults.segmentButtonColors(
                backgroundColor = Color.Transparent,
                indicatorColor = if (dark) Color(0x24FFFFFF) else Color(0x1C000000),
                indicatorShadowColor = Color.Transparent,
                indicatorShadowEndColor = Color.Transparent,
            ),
            textStyle = style,
        )
    }
}

@Composable
private fun CatalogRows(rows: List<Setting>, settings: Settings, open: (String) -> Unit, icons: Boolean) {
    CardListGroup {
        rows.forEach { row ->
            val route = row.to ?: return@forEach
            item(key = row.id) {
                val favorite = route in settings.favoriteIds
                BasicComponent(
                    title = row.title,
                    startAction = if (icons) {
                        { Icon(rowIcon(row.icon.orEmpty()), null, Modifier.size(22.dp), tint = COUITheme.colorScheme.labelSecondary) }
                    } else null,
                    insideMargin = PaddingValues(start = 16.dp, end = 5.dp),
                    onClick = { open(route) },
                    endActions = {
                        IconButton(
                            onClick = { settings.toggleFavorite(route) },
                            minHeight = 48.dp,
                            minWidth = 48.dp,
                            material = false,
                        ) {
                            val isEn = settings.isEn
                            Icon(
                                if (favorite) COUIIcons.FavoritesFill else COUIIcons.Favorites,
                                if (favorite) {
                                    if (isEn) "Remove from favorites" else "Убрать из избранного"
                                } else {
                                    if (isEn) "Add to favorites" else "Добавить в избранное"
                                },
                                Modifier.size(20.dp),
                                tint = if (favorite) COUITheme.colorScheme.labelTheme else COUITheme.colorScheme.labelSecondary,
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun categoryIcon(title: String): ImageVector = when (title) {
    "Рабочий стол" -> COUIIcons.ScreenMirroring
    "Общее" -> COUIIcons.Layers
    "Камера" -> rowIcon("Camera")
    "Звук и вибрация" -> rowIcon("VolumeUp")
    "Профили и конфиги" -> rowIcon("Tune")
    else -> rowIcon("Settings")
}
