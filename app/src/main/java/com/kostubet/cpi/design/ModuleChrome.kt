@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.kostubet.cpi.design

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.cosmod.launcherglass.ui.UiLanguage
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.ui.onextbox.ColorOs17BottomNavigationBar
import com.cosmod.launcherglass.ui.onextbox.ColorOsSearchSurface
import com.cosmod.launcherglass.ui.onextbox.ColorOsTopBarButton
import com.cosmod.launcherglass.ui.onextbox.LocalChromeNativeBlurEnabled
import io.github.suqi8.coui.kmp.basic.CancelButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.NavigationItem
import io.github.suqi8.coui.kmp.basic.SearchBar
import io.github.suqi8.coui.kmp.basic.SearchBarDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme

internal val ModuleToolbarButtonSize = 46.dp
internal val ModuleToolbarIconSize = 22.dp

@Composable
internal fun ModuleSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isEn = remember(context) {
        com.cosmod.launcherglass.ui.UiLanguage.tag(context) == "en"
    }
    val textColor = moduleControlTextColor()
    val interaction = remember { MutableInteractionSource() }
    val colors = SearchBarDefaults.searchBarColors(
        backgroundColor = Color.Transparent,
        labelColor = textColor.copy(alpha = 0.74f),
        iconColor = textColor.copy(alpha = 0.80f),
        clearIconColor = textColor.copy(alpha = 0.50f),
        cancelTextColor = textColor,
    )
    SearchBar(
        inputField = {
            ColorOsSearchSurface(
                modifier = Modifier.fillMaxWidth().height(ModuleToolbarButtonSize),
                background = moduleControlSurface(),
                focused = expanded,
                editorEmpty = query.isEmpty(),
            ) {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = {},
                    expanded = expanded,
                    onExpandedChange = onExpandedChange,
                    modifier = Modifier.fillMaxSize(),
                    label = if (isEn) "Search" else "Поиск",
                    material = false,
                    colors = colors,
                    interactionSource = interaction,
                )
            }
        },
        onExpandedChange = onExpandedChange,
        modifier = modifier,
        insideMargin = DpSize.Zero,
        expanded = expanded,
        outsideEndAction = {
            CancelButton(onClick = { onExpandedChange(false) }, text = if (isEn) "Cancel" else "Отмена", colors = colors)
        },
    ) {}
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
internal fun ModuleToolbarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    ColorOsTopBarButton(
        onClick = onClick,
        modifier = Modifier.size(ModuleToolbarButtonSize),
        nativeBlurEnabled = LocalChromeNativeBlurEnabled.current,
        buttonWidth = ModuleToolbarButtonSize,
    ) {
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(ModuleToolbarIconSize),
            tint = moduleControlTextColor(),
        )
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
