@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.kostubet.cpi.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import androidx.compose.ui.platform.LocalContext
import com.cosmod.launcherglass.ui.UiLanguage
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.ui.onextbox.ColorOs17BottomNavigationBar
import com.cosmod.launcherglass.ui.onextbox.ColorOsSearchSurface
import com.cosmod.launcherglass.ui.onextbox.ColorOsTopBarButton
import com.cosmod.launcherglass.ui.onextbox.LocalChromeNativeBlurEnabled
import io.github.suqi8.coui.kmp.basic.Badge
import io.github.suqi8.coui.kmp.basic.BadgeBox
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.NavigationItem
import io.github.suqi8.coui.kmp.basic.SearchBarDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchState
import io.github.suqi8.coui.kmp.theme.COUITheme

internal val ModuleToolbarButtonSize = 46.dp
internal val ModuleToolbarIconSize = 22.dp

@Composable
internal fun ModuleSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    searchState: TopAppBarSearchState,
    modifier: Modifier = Modifier,
    toolbarActions: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val isEn = remember(context) { UiLanguage.tag(context) == "en" }
    val textColor = moduleControlTextColor()
    val background = moduleControlSurface()
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val colors = SearchBarDefaults.searchBarColors(
        backgroundColor = Color.Transparent,
        labelColor = textColor.copy(alpha = 0.74f),
        iconColor = textColor.copy(alpha = 0.80f),
        clearIconColor = textColor.copy(alpha = 0.50f),
        cancelTextColor = textColor,
    )
    Layout(
        modifier = modifier,
        content = {
            ColorOsSearchSurface(
                modifier = Modifier.height(ModuleToolbarButtonSize),
                background = background,
                focused = expanded,
                editorEmpty = query.isEmpty(),
            ) {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = { focus.clearFocus() },
                    expanded = expanded,
                    onExpandedChange = onExpandedChange,
                    modifier = Modifier.fillMaxSize(),
                    label = if (isEn) "Search" else "Поиск",
                    material = false,
                    colors = colors,
                    interactionSource = interaction,
                )
            }
            Box { toolbarActions() }
            Box(
                Modifier.height(ModuleToolbarButtonSize),
                contentAlignment = Alignment.Center,
            ) {
                ColorOsSearchSurface(
                    modifier = Modifier.matchParentSize().clickable(
                        interactionSource = null, indication = null, role = Role.Button,
                        onClick = { focus.clearFocus(); onExpandedChange(false) },
                    ),
                    background = background,
                    focused = false,
                ) {}
                Text(
                    text = stringResource(android.R.string.cancel),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = textColor,
                    style = COUITheme.textStyles.bodyM,
                    maxLines = 1,
                )
            }
        },
    ) { children, constraints ->
        val progress = searchState.progress.coerceIn(0f, 1f)
        val height = ModuleToolbarButtonSize.roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
        val width = constraints.maxWidth
        val gap = 12.dp.roundToPx()
        val trailingConstraints = Constraints(maxWidth = (width - 100.dp.roundToPx()).coerceAtLeast(0), maxHeight = height)
        val actions = children[1].measure(trailingConstraints)
        val cancel = children[2].measure(trailingConstraints)
        val restingWidth = if (actions.width == 0) 0 else actions.width + gap
        val reserved = lerp(restingWidth, cancel.width + gap, progress)
        val field = children[0].measure(Constraints.fixed((width - reserved).coerceAtLeast(0), height))
        layout(width, height) {
            field.placeRelative(0, 0)
            if (actions.width != 0 && progress < 0.5f) {
                actions.placeRelativeWithLayer(width - actions.width, (height - actions.height) / 2) {
                    alpha = 1f - 2f * progress
                }
            }
            if (progress > 0.5f) {
                cancel.placeRelativeWithLayer(width - cancel.width, (height - cancel.height) / 2) {
                    alpha = 2f * progress - 1f
                }
            }
        }
    }
}

@Composable
internal fun ModuleTabBar(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    val items = remember(labels) {
        labels.mapIndexed { index, label ->
            NavigationItem(label, ModuleGlyphs.filledTabs[index])
        }
    }
    ColorOs17BottomNavigationBar(
        items = items,
        selectedIndex = selectedIndex,
        onItemSelected = onSelect,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().height(88.dp),
        unselectedIcons = ModuleGlyphs.outlineTabs,
    )
}

@Composable
internal fun ModuleToolbarButton(icon: ImageVector, label: String, badgeCount: Int = 0, onClick: () -> Unit) {
    ColorOsTopBarButton(
        onClick = onClick,
        modifier = Modifier.size(ModuleToolbarButtonSize),
        nativeBlurEnabled = LocalChromeNativeBlurEnabled.current,
        buttonWidth = ModuleToolbarButtonSize,
    ) {
        BadgeBox(badge = { Badge(count = badgeCount, visible = badgeCount > 0) }) {
            Icon(
                icon, contentDescription = label, modifier = Modifier.size(ModuleToolbarIconSize),
                tint = moduleControlTextColor(),
            )
        }
    }
}

@Composable
internal fun moduleControlSurface(): Color =
    if (COUITheme.colorScheme.isDark) Color(0xFF1F1E22) else Color.White

@Composable
internal fun moduleNavigationSurface(): Color =
    if (COUITheme.colorScheme.isDark) Color(0xFF1A191D) else Color(0xFFFCFBFF)

@Composable
internal fun moduleControlTextColor(): Color =
    if (COUITheme.colorScheme.isDark) Color(0xFFF2F0F7) else Color(0xFF1C1B1F)
