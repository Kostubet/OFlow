package com.kostubet.cpi.design

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Favorites
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private data class Favorite(val id: String, val row: Setting)
private data class ExitingFavorite(val position: Int, val item: Favorite)

private class FavoritePresentation {
    var previous = emptyList<Favorite>()
    val exiting = mutableStateMapOf<String, ExitingFavorite>()
}

@Composable
internal fun FavoriteRail(groups: List<Group>, settings: Settings, open: (String) -> Unit) {
    val rowById = remember(groups) { groups.flatMap(Group::rows).associateBy(Setting::to) }
    val favorites = settings.favoriteIds
    val pins = remember(favorites, rowById) {
        favorites.mapNotNull { id -> rowById[id]?.let { Favorite(id, it) } }
    }
    val presentation = remember { FavoritePresentation() }
    val presentIds = remember(pins) { pins.mapTo(mutableSetOf(), Favorite::id) }
    val retiring = presentation.exiting.toMutableMap()
    presentation.previous.forEachIndexed { index, pin ->
        if (pin.id !in presentIds) retiring.putIfAbsent(pin.id, ExitingFavorite(index, pin))
    }
    presentIds.forEach(retiring::remove)
    val displayed = pins.toMutableList()
    retiring.values.sortedBy(ExitingFavorite::position).forEach { exit ->
        displayed.add(exit.position.coerceAtMost(displayed.size), exit.item)
    }
    SideEffect {
        presentation.previous = pins
        val iterator = presentation.exiting.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next() !in retiring) iterator.remove()
        }
        retiring.forEach { (id, exit) ->
            if (presentation.exiting[id] != exit) presentation.exiting[id] = exit
        }
    }
    // A card outside the lazy viewport has no composition to run its exit.
    retiring.keys.forEach { id ->
        key(id) {
            LaunchedEffect(Unit) {
                delay(1100)
                presentation.exiting.remove(id)
            }
        }
    }

    val isEn = settings.isEn
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.padding(start = catalogGutter + 6.dp, top = 7.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(COUIIcons.Favorites, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTheme)
            Text(
                if (isEn) "Favorites" else "Избранное",
                Modifier.semantics { heading() },
                style = COUITheme.textStyles.headlineS,
            )
        }
        if (displayed.isEmpty()) {
            Text(
                if (isEn) "Tap the heart icon to add a feature to Favorites"
                else "Нажмите на сердечко, чтобы добавить функцию в избранное",
                Modifier.padding(horizontal = catalogGutter).padding(bottom = 14.dp),
                color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyM,
            )
        } else {
            FavoriteCards(displayed, presentIds, settings, open) { id ->
                if (id !in settings.favoriteIds) presentation.exiting.remove(id)
            }
        }
    }
}

@Composable
private fun FavoriteCards(
    pins: List<Favorite>,
    presentIds: Set<String>,
    settings: Settings,
    open: (String) -> Unit,
    onExited: (String) -> Unit,
) {
    val scroll = rememberLazyListState()
    val drag = remember(scroll) { FavoriteDrag(scroll) }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val density = LocalDensity.current
    val labelStyle = COUITheme.textStyles.headlineXS
    val lineHeight = if (labelStyle.lineHeight.isSp) labelStyle.lineHeight else labelStyle.fontSize * 1.25f
    val height = with(density) { 64.dp + lineHeight.toDp() * 2 }
    val edgeWidth = with(density) { 38.dp.toPx() }
    val blur = remember(density) {
        with(density) {
            (1..9).map { level ->
                val radius = (level * .9f).dp.toPx()
                BlurEffect(radius, radius, TileMode.Decal)
            }
        }
    }
    val added = settings.addedFavorite
    LaunchedEffect(added) {
        if (added == null) return@LaunchedEffect
        val index = pins.indexOfFirst { it.id == added }
        if (index >= 0 && drag.activeId == null && scroll.layoutInfo.visibleItemsInfo.none { it.key == added }) {
            scroll.animateScrollToItem(index)
        }
    }

    val activeId = drag.activeId
    LaunchedEffect(activeId, edgeWidth) {
        if (activeId == null) return@LaunchedEffect
        var previousFrame = 0L
        while (drag.activeId == activeId) {
            val frame = withFrameNanos { it }
            val elapsed = if (previousFrame == 0L) 0f else ((frame - previousFrame) / 1_000_000_000f).coerceIn(0f, .05f)
            previousFrame = frame
            val edgeMotion = drag.edgeVelocity(edgeWidth)
            if (edgeMotion != 0f) {
                scroll.scrollBy(edgeMotion * elapsed)
                drag.reorder(settings::moveFavorite)
            }
        }
    }

    val landing = drag.landing
    LaunchedEffect(landing) {
        if (landing != null) {
            animate(1f, 0f, animationSpec = spring(.82f, Spring.StiffnessMediumLow)) { fraction, _ ->
                drag.landingProgress = fraction
            }
            drag.landing = null
        }
    }

    LazyRow(
        state = scroll,
        userScrollEnabled = activeId == null,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).pointerInput(drag, settings, direction) {
            fun finishDrag() {
                if (drag.end()) settings.saveFavoriteOrder()
            }
            try {
                detectDragGesturesAfterLongPress(
                    onDragStart = { point ->
                        drag.start(if (direction == 1) point.x else size.width - point.x)
                    },
                    onDrag = { change, movement ->
                        if (drag.activeId != null) {
                            change.consume()
                            drag.move(movement.x * direction)
                            drag.reorder(settings::moveFavorite)
                        }
                    },
                    onDragEnd = ::finishDrag,
                    onDragCancel = ::finishDrag,
                )
            } finally {
                finishDrag()
            }
        },
        contentPadding = PaddingValues(horizontal = catalogGutter, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        flingBehavior = rememberCOUIFlingBehavior(),
    ) {
        itemsIndexed(pins, key = { _, pin -> pin.id }) { index, pin ->
            val lifted = drag.activeId == pin.id
            val settling = drag.landing?.id == pin.id
            val placement = if (lifted || settling) null else spring<IntOffset>(
                dampingRatio = .82f, stiffness = Spring.StiffnessMediumLow,
            )
            val lift = animateFloatAsState(
                targetValue = if (lifted) 1.045f else 1f,
                animationSpec = spring(.76f, Spring.StiffnessMediumLow),
            )
            val visible = pin.id in presentIds
            val reveal = remember { Animatable(if (pin.id == settings.addedFavorite) 0f else 1f) }
            LaunchedEffect(visible) {
                reveal.animateTo(if (visible) 1f else 0f, spring(.68f, Spring.StiffnessMediumLow))
                if (visible) settings.finishFavoriteEntrance(pin.id) else onExited(pin.id)
            }
            val moveBefore = pins.getOrNull(index - 1)?.id
            val moveAfter = pins.getOrNull(index + 1)?.id
            val isEn = settings.isEn
            val accessibleMoves = buildList {
                moveBefore?.let { target ->
                    add(CustomAccessibilityAction(if (isEn) "Move earlier" else "Переместить раньше") {
                        settings.moveFavorite(pin.id, target).also { if (it) settings.saveFavoriteOrder() }
                    })
                }
                moveAfter?.let { target ->
                    add(CustomAccessibilityAction(if (isEn) "Move later" else "Переместить позже") {
                        settings.moveFavorite(pin.id, target).also { if (it) settings.saveFavoriteOrder() }
                    })
                }
            }
            Card(
                modifier = Modifier.fillParentMaxWidth(.48f).height(height)
                    .zIndex(if (lifted || settling) 1f else 0f)
                    .animateItem(fadeInSpec = null, placementSpec = placement, fadeOutSpec = null)
                    .graphicsLayer {
                        translationX = drag.translation(pin.id) * direction
                        val fraction = reveal.value
                        val scale = (.76f + .24f * fraction) * lift.value
                        scaleX = scale
                        scaleY = scale
                        alpha = (fraction / .90f).coerceIn(0f, 1f)
                        val blurLevel = ((1f - fraction) * blur.size).roundToInt().coerceIn(0, blur.size)
                        renderEffect = blur.getOrNull(blurLevel - 1)
                    }
                    .semantics { if (visible) customActions = accessibleMoves },
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                onClick = if (visible) { { if (drag.activeId == null) open(pin.id) } } else null,
            ) {
                Icon(rowIcon(pin.row.icon.orEmpty()), null, Modifier.size(27.dp), tint = COUITheme.colorScheme.labelTheme)
                Spacer(Modifier.height(7.dp))
                Text(pin.row.title, style = labelStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private data class Landing(val id: String, val center: Float)

private class FavoriteDrag(private val scroll: LazyListState) {
    var activeId by mutableStateOf<String?>(null)
        private set
    var landing by mutableStateOf<Landing?>(null)
    var landingProgress by mutableFloatStateOf(0f)
    private var finger by mutableFloatStateOf(0f)
    private var grabOffset = 0f
    private var expectedIndex: Int? = null

    private val LazyListItemInfo.center get() = offset + size / 2f
    private val activeCenter get() = finger - grabOffset

    fun start(x: Float) {
        val info = scroll.layoutInfo
        finger = x + info.viewportStartOffset
        val item = info.visibleItemsInfo.firstOrNull { finger >= it.offset && finger < it.offset + it.size }
        val id = item?.key as? String ?: return
        landing = null
        expectedIndex = null
        grabOffset = finger - item.center
        activeId = id
    }

    fun move(delta: Float) {
        finger += delta
    }

    fun reorder(move: (String, String) -> Boolean) {
        val id = activeId ?: return
        val items = scroll.layoutInfo.visibleItemsInfo
        val dragged = items.firstOrNull { it.key == id } ?: return
        if (expectedIndex != null && dragged.index != expectedIndex) return
        expectedIndex = null
        val center = activeCenter
        val target = when {
            center > dragged.center -> items.lastOrNull { it.index > dragged.index && center >= it.center }
            center < dragged.center -> items.firstOrNull { it.index < dragged.index && center <= it.center }
            else -> null
        } ?: return
        val targetId = target.key as? String ?: return
        if (move(id, targetId)) expectedIndex = target.index
    }

    fun edgeVelocity(edge: Float): Float {
        val info = scroll.layoutInfo
        val before = ((info.viewportStartOffset + edge - finger) / edge).coerceIn(0f, 1f)
        val after = ((finger - info.viewportEndOffset + edge) / edge).coerceIn(0f, 1f)
        return (after - before) * edge * 13f
    }

    fun end(): Boolean {
        val id = activeId ?: return false
        landingProgress = 1f
        landing = Landing(id, activeCenter)
        activeId = null
        expectedIndex = null
        return true
    }

    fun translation(id: String): Float {
        val drop = landing
        val center = when (id) {
            activeId -> activeCenter
            drop?.id -> drop.center
            else -> return 0f
        }
        val itemCenter = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.center ?: return 0f
        return (center - itemCenter) * if (id == activeId) 1f else landingProgress
    }
}
