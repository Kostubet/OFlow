@file:OptIn(io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi::class)

package com.kostubet.cpi.design

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.OpenFolderSettings
import com.cosmod.launcherglass.ui.CommunityAccountScreen
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.cosmod.launcherglass.BuildConfig
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.FloatingActionButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.VerticalScrollBar
import io.github.suqi8.coui.kmp.basic.rememberScrollBarAdapter
import io.github.suqi8.coui.kmp.basic.rememberTopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.topAppBarSearchContent
import io.github.suqi8.coui.kmp.basic.topAppBarSearchResults
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Download
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.GridView
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.icon.extended.Messages
import io.github.suqi8.coui.kmp.icon.extended.Music
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.icon.extended.Timer
import io.github.suqi8.coui.kmp.icon.extended.Tune
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.PreferenceCategoryTitleType
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import kotlinx.coroutines.launch

private val rootIds = listOf("overview", "features", "about")
private val rootLabelsRu = listOf("Главная", "Функции", "О модуле")
private val rootLabelsEn = listOf("Home", "Features", "About")

@Composable
internal fun RootPages(
    catalog: Catalog,
    settings: Settings,
    status: ModuleRuntimeStatus,
    actions: ModuleActions,
    open: (String) -> Unit,
    onMelody: () -> Unit,
    onProfile: () -> Unit,
    active: Boolean,
) {
    val bottomBackdrop = rememberPageBackdrop()
    val bottomMaterial = rememberMaterialBackdropProvider(bottomBackdrop, tint = moduleNavigationSurface().copy(alpha = 0.48f))
    val pagerState = rememberPagerState(pageCount = { rootIds.size })
    val layout = settings.layout
    val refreshed = layout == PreviewLayout.Refreshed
    val chromeTouch = remember { PagerTouchLock() }
    val coroutineScope = rememberCoroutineScope()
    var searching by rememberSaveable { mutableStateOf(false) }
    val rootLabels = if (settings.isEn) rootLabelsEn else rootLabelsRu
    var query by rememberSaveable { mutableStateOf("") }
    var dialog by remember { mutableStateOf<DialogModel?>(null) }

    val searchFocus = LocalFocusManager.current
    fun search(active: Boolean) {
        searching = active
        if (!active) {
            searchFocus.clearFocus()
            query = ""
        }
    }

    BackHandler(enabled = dialog == null && (searching || pagerState.currentPage != 0)) {
        if (searching) search(false) else coroutineScope.launch { pagerState.animateScrollToPage(0) }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            if (!searching) CompositionLocalProvider(LocalMaterialBackdrop provides bottomMaterial) {
                ModuleTabBar(rootLabels, selectedIndex = pagerState.targetPage) { index ->
                    coroutineScope.launch { pagerState.animateScrollToPage(index) }
                }
            }
        },
    ) { bottomPadding ->
        val layer = if (bottomBackdrop != null) Modifier.layerBackdrop(bottomBackdrop) else Modifier
        Box(Modifier.fillMaxSize().then(layer)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = pagerState.settledPage != 1 && !searching && dialog == null && !chromeTouch.locked,
                beyondViewportPageCount = 0,
                key = { rootIds[it] },
            ) { index ->
                val pageId = rootIds[index]
                val isFeatures = index == 1
                val searchState = rememberTopAppBarSearchState(active = isFeatures && searching)
                val pageState = rememberLazyListState()
                CouiPageScaffold(
                    title = rootLabels[index],
                    pageBackground = {
                        if (isFeatures) {
                            val mode = settings.read(Setting("restore-coloros_feature_background", "dropdownRow", ""), 1)
                            if (mode > 0) FeaturesGlow(Modifier.fillMaxSize(), animate = mode == 2 && active && pagerState.settledPage == 1 && !pageState.isScrollInProgress)
                        }
                    },
                    topBarStyle = if (refreshed) CouiTopBarStyle.Refreshed else CouiTopBarStyle.SettingsHome,
                    customTopBar = if (isFeatures) { scrollBehavior, backdrop ->
                        ModuleCatalogHeader(
                            title = rootLabels[index],
                            refreshed = refreshed,
                            searchState = searchState,
                            scrollBehavior = scrollBehavior,
                            backdrop = backdrop,
                            query = query,
                            onQueryChange = { query = it },
                            searching = searching,
                            onSearch = ::search,
                            searchModifier = Modifier.lockPagerOnPress(chromeTouch),
                        ) {
                            Row(Modifier.lockPagerOnPress(chromeTouch), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RestartMenu(actions) { dialog = it }
                                ModuleToolbarButton(COUIIcons.Contacts,
                                    stringResource(R.string.community_social_public_profile), onClick = onProfile)
                            }
                        }
                    } else null,
                    actions = {
                        if (!isFeatures) Row(
                            Modifier.lockPagerOnPress(chromeTouch), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (pageId == "overview") RestartMenu(actions) { dialog = it }
                            ModuleToolbarButton(COUIIcons.Contacts,
                                stringResource(R.string.community_social_public_profile), onClick = onProfile)
                        }
                    },
                ) { chrome ->
                    val padding = remember(chrome.contentPadding, bottomPadding) {
                        BottomPadding(chrome.contentPadding, bottomPadding)
                    }
                    val onRowAction: (Setting) -> Unit = { row ->
                        actions.handleRowAction(row) { dialog = it }
                    }
                    val onOpen: (String) -> Unit = {
                        if (searching) search(false)
                        open(it)
                    }
                    if (!isFeatures || searchState.isContentVisible) {
                        val bannerVisible by remember(pageState, index) {
                            derivedStateOf { index == 0 && pageState.firstVisibleItemIndex == 0 }
                        }
                        val modifier = if (isFeatures) Modifier.topAppBarSearchContent(searchState) else Modifier
                        FeatureCatalogContent(chrome, padding, pageState, modifier, {
                            val pageGroups = catalog.groups(pageId, layout)
                            if (index == 0) {
                                item("banner") {
                                    Banner(
                                        onMelody = onMelody,
                                        refreshed = refreshed,
                                        isEn = settings.isEn,
                                        playVideo = active && pagerState.settledPage == 0 && bannerVisible && !pageState.isScrollInProgress,
                                    )
                                }
                                groups(pageGroups, settings, status, onOpen, onRowAction)
                            } else {
                                if (index == 2) item("about") { Identity(refreshed, settings.isEn) }
                                groups(pageGroups, settings, status, onOpen, onRowAction)
                            }
                        }, isFeatures, catalog, settings, onOpen)
                    }
                    if (isFeatures && searchState.isResultsVisible) {
                        val groups = remember(query, layout) { catalog.search(query, layout) }
                        PageList(
                            chrome,
                            padding,
                            rememberLazyListState(),
                            modifier = Modifier.topAppBarSearchResults(searchState).imePadding(),
                        ) {
                            if (groups.isEmpty()) item("no-results") {
                                Box(Modifier.fillMaxWidth().padding(pageGutter(refreshed))) {
                                    Card(Modifier.fillMaxWidth()) { Text(if (settings.isEn) "Nothing found" else "Ничего не найдено") }
                                }
                            }
                            groups(groups, settings, status, onOpen, onRowAction)
                        }
                    }
                }
            }
        }
        // The root Scaffold places its popup host after the floating navigation bar. Keeping
        // the dialog outside the recorded pager also keeps its blur from sampling itself.
        CompositionLocalProvider(LocalPageBackdrop provides bottomBackdrop) {
            ModuleDialog(dialog, isEn = settings.isEn, root = true, onConfirm = actions::executeConfirmed) { dialog = it }
        }
    }
}

private val bannerSettingsPages = setOf("banners", "banners-colors", "banners-style")
private val processSettingsPages = (
    setOf("icons", "folders", "widgets", "dock", "banners", "live", "volume", "lock", "glass")
        .flatMap { listOf(it, "$it-colors", "$it-style") } +
        listOf("shade", "notifications", "sidebar", "light", "performance", "motion", "flex-grid",
            "app-menu", "drawer-folders")
    ).toSet()

@Composable
internal fun DetailPage(
    catalog: Catalog,
    settings: Settings,
    status: ModuleRuntimeStatus,
    actions: ModuleActions,
    session: OFlowSession,
    page: Page,
    onOpenProfile: (String) -> Unit,
    onEditProfile: () -> Unit,
    open: (String) -> Unit,
    back: () -> Unit,
) {
    val layout = settings.layout
    val refreshed = layout == PreviewLayout.Refreshed
    val tabs = page.tabs
    val tabState = rememberPagerState(page.selectedTab.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))) { tabs.size.coerceAtLeast(1) }
    val coroutineScope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<DialogModel?>(null) }
    var tintTarget by remember { mutableStateOf<TintTarget?>(null) }
    val showBannerTest = page.id in bannerSettingsPages
    val onRowAction: (Setting) -> Unit = { row ->
        actions.handleRowAction(row) { pending = it }
    }
    CouiPageScaffold(
        title = page.title,
        onBack = back,
        topBarStyle = iconDetailBarStyle(tabs, if (refreshed) CouiTopBarStyle.Refreshed else CouiTopBarStyle.Large),
        topBarGlowEnabled = page.id != "account",
        topBarBlurOnScroll = page.id == "account",
        wide = isWideWindow(),
        actions = {
            if (page.id == "camera") {
                ModuleToolbarButton(
                    icon = ModuleGlyphs.restart,
                    label = stringResource(R.string.ui_restart_camera),
                ) { pending = actions.restartDialog(ConfirmKind.RESTART_CAMERA) }
            } else if (page.id in processSettingsPages) {
                RestartMenu(actions) { pending = it }
            }
        },
        floatingActionButton = {
            if (showBannerTest) {
                FloatingActionButton(
                    onClick = actions::sendTestBanner,
                    material = LocalCouiBlurEnabled.current,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_catalog_bell),
                        contentDescription = stringResource(R.string.banner_test),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
        topBarBottomContent = {
            if (tabs.isNotEmpty()) {
                val tabLabels = remember(tabs) { tabs.map(Choice::label) }
                DetailPageSegment(
                    labels = tabLabels,
                    selectedIndex = tabState.targetPage,
                    onSelect = { i -> coroutineScope.launch { tabState.animateScrollToPage(i) } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = pageGutter(refreshed)).padding(bottom = 6.dp),
                    choices = tabs,
                    material = LocalCouiBlurEnabled.current,
                    dragAnimation = LocalCouiBlurEnabled.current,
                )
            }
        },
    ) { chrome ->
        when (page.id.substringBefore('/')) {
            "account" -> {
                PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
                    item(key = "account-native") {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = pageGutter(refreshed)),
                        ) {
                            CommunityAccountScreen(
                                session.communitySignIn,
                                onCatalog = { filter -> session.communityFilter = filter; open("community") },
                                onOpenProfile = onOpenProfile,
                                onEditProfile = onEditProfile,
                                onProfileChanged = session::communityProfileChanged,
                                profileRevision = session.communityRevision,
                            ) {
                                session.clearCommunitySignIn()
                            }
                        }
                    }
                }
            }
            "presets" -> {
                PresetsPageContent(
                    scope = remember(page.id, catalog) { ProfileScope.from(page.id, catalog.byId.values) },
                    chrome = chrome,
                    settings = settings,
                    actions = actions,
                    refreshed = refreshed,
                    onRowAction = onRowAction,
                )
            }
            else -> if (tabs.isEmpty()) {
                PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
                    val prepared = prepareIconStyleSections(page.id, this, catalog.groups(page.id, layout), settings)
                    groups(activeGlassGroups(page.id, prepared, catalog.byId, settings.isEn) { settings.read(it, it.selected) }, settings, status, open, onRowAction, { tintTarget = it })
                }
            } else {
                HorizontalPager(
                    state = tabState,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 0,
                    key = { tabs[it].to ?: it.toString() },
                ) { i ->
                    val selected = tabs[i].to?.let(catalog::get) ?: page
                    val pageGroups = catalog.groups(selected.id, layout)
                    val colors = selected.id.endsWith("-colors")
                    val colorSections = remember(selected.id, pageGroups, settings.isEn) {
                        if (colors) colorGroups(selected.id, pageGroups, settings.isEn) else emptyList()
                    }
                    var colorIndex by rememberSaveable(selected.id) { mutableIntStateOf(0) }
                    val visibleGroups = if (selected.id == "folders") {
                        val mode = pageGroups.firstNotNullOfOrNull { group ->
                            group.rows.find { it.id == "folders-ui_open_folder_material" }
                        }
                        if (mode != null && settings.read(mode, mode.selected) == OpenFolderSettings.CUSTOM) pageGroups
                        else pageGroups.filterNot { it.rows.firstOrNull()?.id == "folders-open-style" }
                    } else pageGroups
                    PageList(
                        chrome, chrome.contentPadding, rememberLazyListState(),
                        tailSpace = if (showBannerTest) 82.dp else 18.dp,
                    ) {
                        val prepared = prepareIconStyleSections(selected.id, this, visibleGroups, settings)
                        if (colorSections.size > 1) {
                            item(key = "color-group") {
                                Card(Modifier.fillMaxWidth().padding(horizontal = pageGutter(refreshed), vertical = 6.dp)) {
                                    OverlayDropdownPreference(
                                        title = if (settings.isEn) "Colour settings" else "Группа настроек цвета",
                                        items = colorSections.map { it.title },
                                        selectedIndex = colorIndex.coerceIn(colorSections.indices),
                                        onSelectedIndexChange = { colorIndex = it },
                                        renderInRootScaffold = false,
                                    )
                                }
                            }
                        }
                        val shownGroups = when {
                            colorSections.size > 1 -> listOf(colorSections[colorIndex.coerceIn(colorSections.indices)])
                            else -> activeGlassGroups(selected.id, prepared, catalog.byId, settings.isEn) { settings.read(it, it.selected) }
                        }
                        groups(shownGroups, settings, status, open, onRowAction, { tintTarget = it })
                    }
                }
            }
        }
        if (page.id in setOf("import-config", "export-config", "presets")) {
            actions.filePreview?.let { preview ->
                val metadata = preview.document.metadata
                val export = preview.exportJson != null
                val en = settings.isEn
                OverlayDialog(
                    show = true,
                    title = metadata.title.ifBlank { if (en) "Configuration preview" else "Предпросмотр конфигурации" },
                    renderInRootScaffold = false,
                    onDismissRequest = actions::closePreview,
                ) {
                    Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                        if (metadata.description.isNotBlank()) BasicComponent(title = metadata.description)
                        com.cosmod.launcherglass.ui.CommunityConfigPreview(preview.document)
                        if (export) BasicComponent(title = stringResource(R.string.ui_share_settings),
                            onClick = { actions.sharePreview(preview) })
                    }
                    DialogButtonBar(
                        negative = DialogButtonBarAction(if (en) "Cancel" else "Отмена", onClick = actions::closePreview),
                        positive = DialogButtonBarAction(
                            if (export) stringResource(R.string.ui_export_settings) else if (en) "Apply" else "Применить",
                            recommended = true, onClick = { actions.acceptPreview(preview) }),
                    )
                }
            }
        }
        TintPickerDialog(tintTarget, settings) { tintTarget = null }
        ModuleDialog(pending, isEn = settings.isEn, onConfirm = actions::executeConfirmed) { pending = it }
    }
}

@Composable
private fun PresetsPageContent(
    scope: ProfileScope,
    chrome: CouiPageContentScope,
    settings: Settings,
    actions: ModuleActions,
    refreshed: Boolean,
    onRowAction: (Setting) -> Unit,
) {
    val isEn = settings.isEn
    var nameInput by rememberSaveable { mutableStateOf("") }
    var profilesRevision by remember { mutableIntStateOf(0) }
    var applying by remember { mutableStateOf<String?>(null) }
    var reset by remember { mutableStateOf(false) }
    var backup by remember { mutableStateOf("") }
    val profiles = remember(scope, profilesRevision, settings.profilesRevision) { actions.loadLocalProfiles(scope) }
    val gutter = pageGutter(refreshed)
    val colors = COUITheme.colorScheme
    val corner = if (refreshed) 24.dp else CardDefaults.CornerRadius
    val saveLabel = stringResource(R.string.ui_preset_save)
    val exportLabel = stringResource(R.string.ui_export_settings)
    val presetsCategory = stringResource(R.string.ui_presets)
    val emptySummary = stringResource(R.string.ui_saved_settings_name)
    val deleteLabel = stringResource(R.string.ui_saved_settings_delete)

    if (reset) {
        OverlayDialog(show = true, title = stringResource(R.string.ui_reset_section),
            summary = stringResource(R.string.ui_reset_section_confirm), renderInRootScaffold = false,
            onDismissRequest = { reset = false }) {
            DialogButtonBar(
                negative = DialogButtonBarAction(if (isEn) "Cancel" else "Отмена", onClick = { reset = false }),
                positive = DialogButtonBarAction(if (isEn) "Reset" else "Сбросить", onClick = {
                    actions.resetSection(scope)
                    reset = false
                }),
            )
        }
    }
    applying?.let { name ->
        OverlayDialog(show = true, title = name, renderInRootScaffold = false,
            summary = if (isEn) "Enter a new name to save current settings before applying, or leave blank."
                else "Чтобы сохранить текущие настройки перед применением, введите имя профиля. Можно оставить поле пустым.",
            onDismissRequest = { applying = null }) {
            if (scope.name == "ALL") {
                BasicComponent(title = stringResource(R.string.ui_share_settings), onClick = {
                    profiles[name]?.let { actions.shareJson(it, name) }
                })
            }
            InputPreference(title = if (isEn) "Backup name" else "Имя копии",
                hint = if (isEn) "Optional" else "Необязательно", value = backup, onValueChange = { backup = it })
            DialogButtonBar(
                negative = DialogButtonBarAction(if (isEn) "Cancel" else "Отмена", onClick = { applying = null }),
                positive = DialogButtonBarAction(if (isEn) "Apply" else "Применить", recommended = true, onClick = {
                    if (backup.isBlank() || actions.saveLocalProfile(backup, scope)) {
                        actions.applyLocalProfile(name, scope)
                        profilesRevision++
                        applying = null
                    }
                }),
            )
        }
    }
    PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
        item(key = "presets-saved-list") {
            PreferenceCategory(title = presetsCategory)
            Box(Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = 16.dp)) {
                Card(Modifier.fillMaxWidth(), cornerRadius = corner, colors = CardDefaults.defaultColors(color = colors.cardBackground)) {
                    if (profiles.isEmpty()) {
                        BasicComponent(
                            title = if (isEn) "No saved presets yet" else "Сохранённых профилей пока нет",
                            summary = emptySummary,
                        )
                    } else {
                        CardListGroup {
                            profiles.keys.forEach { profileName ->
                                item(key = "profile-$profileName") {
                                    BasicComponent(
                                        title = profileName,
                                        summary = if (isEn) "Tap to apply" else "Нажмите, чтобы применить",
                                        onClick = {
                                            backup = ""
                                            applying = profileName
                                        },
                                        endActions = {
                                            IconButton(
                                                onClick = {
                                                    if (actions.deleteLocalProfile(profileName, scope)) {
                                                        profilesRevision++
                                                    }
                                                },
                                            ) {
                                                Icon(
                                                    painterResource(R.drawable.ic_close),
                                                    contentDescription = deleteLabel,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = colors.labelSecondary,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        item(key = "presets-create") {
            Box(Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = 16.dp)) {
                Card(Modifier.fillMaxWidth(), cornerRadius = corner, colors = CardDefaults.defaultColors(color = colors.cardBackground)) {
                    CardListGroup {
                        item(key = "preset-name") {
                            InputPreference(
                                title = if (isEn) "Preset name" else "Название конфига",
                                hint = if (isEn) "Enter profile name" else "Введите название профиля",
                                value = nameInput,
                                onValueChange = { nameInput = it },
                            )
                        }
                        item(key = "preset-save-local") {
                            BasicComponent(
                                title = saveLabel,
                                onClick = {
                                    if (actions.saveLocalProfile(nameInput, scope)) {
                                        nameInput = ""
                                        profilesRevision++
                                    }
                                },
                            )
                        }
                        if (scope.name != "ALL") item(key = "reset-section") {
                            BasicComponent(title = stringResource(R.string.ui_reset_section), onClick = { reset = true })
                        }
                        if (scope.name == "ALL") item(key = "preset-share") {
                            BasicComponent(title = stringResource(R.string.ui_share_settings),
                                onClick = { actions.shareCurrent(nameInput) })
                        }
                        if (scope.name == "ALL") item(key = "preset-export-file") {
                            BasicComponent(
                                title = exportLabel,
                                onClick = {
                                    settings.write(Setting("presets-2-0", "inputRow", ""), nameInput)
                                    onRowAction(Setting("presets-3-0", "button", saveLabel))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageList(
    chrome: CouiPageContentScope,
    padding: PaddingValues,
    state: LazyListState,
    modifier: Modifier = Modifier,
    tailSpace: Dp = 18.dp,
    content: LazyListScope.() -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().couiPageScroll(chrome),
            state = state,
            contentPadding = padding,
            horizontalAlignment = Alignment.CenterHorizontally,
            flingBehavior = rememberCOUIFlingBehavior(),
        ) {
            content()
            item("tail") { Spacer(Modifier.height(tailSpace)) }
        }
        VerticalScrollBar(
            adapter = rememberScrollBarAdapter(state),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            trackPadding = padding,
        )
    }
}

internal fun pageGutter(refreshed: Boolean) = if (refreshed) 20.dp else 16.dp

private fun LazyListScope.groups(
    groups: List<Group>,
    settings: Settings,
    status: ModuleRuntimeStatus,
    open: (String) -> Unit,
    action: (Setting) -> Unit,
    openTintPicker: ((TintTarget) -> Unit)? = null,
) {
    val refreshed = settings.layout == PreviewLayout.Refreshed
    val gutter = pageGutter(refreshed)
    groups.forEach { group ->
        item(key = group.rows.first().id, contentType = "preferences") {
            val colors = COUITheme.colorScheme
            if (group.title.isNotBlank()) {
                if (refreshed) {
                    PreferenceCategory(
                        title = group.title,
                        titleType = PreferenceCategoryTitleType.Medium,
                        titleColor = if (colors.isDark) colors.labelTheme else Color(0xFF9D1825),
                        insideMargin = PaddingValues(start = 26.dp, end = 26.dp, top = 7.dp, bottom = 9.dp),
                    )
                } else {
                    PreferenceCategory(title = group.title)
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = if (refreshed) 20.dp else 16.dp)) {
                Card(
                    Modifier.fillMaxWidth(),
                    cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
                    colors = CardDefaults.defaultColors(color = colors.cardBackground),
                ) {
                    CardListGroup {
                        group.rows.forEach { row ->
                            item(key = row.id) { SettingRow(row, settings, status, open, action, openTintPicker) }
                        }
                    }
                }
            }
        }
    }
}

private val clickableBasicRows = setOf(
    "diagnostics-2-0",
    "links-2-0",
    "links-2-1",
    "links-Сайт проекта",
)

@Composable
private fun SettingRow(
    row: Setting,
    settings: Settings,
    status: ModuleRuntimeStatus,
    open: (String) -> Unit,
    action: (Setting) -> Unit,
    openTintPicker: ((TintTarget) -> Unit)?,
) {
    val glyph = row.icon?.let { rowIcon(it) }
    val start: @Composable (() -> Unit)? = glyph?.let {
        { Icon(it, contentDescription = null, modifier = Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTheme) }
    }
    when (row.kind) {
        "arrowRow" -> ArrowPreference(
            title = row.title,
            summary = row.summary,
            startAction = start,
            onClick = { row.to?.let(open) ?: action(row) },
        )
        "switchRow" -> SwitchPreference(
            title = row.title,
            summary = row.summary,
            checked = settings.read(row, row.checked),
            onCheckedChange = { settings.write(row, it) },
        )
        "dropdownRow" -> if (row.choices.isNotEmpty()) {
            val choiceLabels = remember(row.choices) { row.choices.map(Choice::label) }
            OverlayDropdownPreference(
                title = row.title,
                summary = row.summary,
                items = choiceLabels,
                selectedIndex = settings.read(row, row.selected).coerceIn(row.choices.indices),
                renderInRootScaffold = false,
                onSelectedIndexChange = { settings.write(row, it) },
            )
        }
        "sliderRow" -> {
            val tintTarget = remember(row) { TintTarget.from(row) }
            if (tintTarget != null && openTintPicker != null) {
                TintPreference(tintTarget, settings, openTintPicker)
                return
            }
            val value = settings.read(row, row.value)
            val label = settings.formatSlider(row, value)
            StableSliderRow(
                value = value,
                onValueChange = { settings.write(row, it) },
                title = row.title,
                summary = row.summary,
                label = label,
                initialLabel = row.valueLabel,
                onValueChangeFinished = { settings.flushPendingCommits() },
            )
        }
        "inputRow", "textField" -> InputPreference(
            title = row.title,
            hint = row.summary.orEmpty(),
            value = settings.read(row, ""),
            onValueChange = { settings.write(row, it) },
        )
        "button" -> BasicComponent(title = row.title, summary = row.summary, onClick = { action(row) })
        else -> {
            val endLabel = status.valueFor(row.id, row.valueLabel)
            val onClick = if (row.id in clickableBasicRows) ({ action(row) }) else null
            BasicComponent(
                title = row.title,
                summary = row.summary,
                onClick = onClick,
                endActions = endLabel?.let { value ->
                    { Text(value, color = COUITheme.colorScheme.labelTertiary, style = COUITheme.textStyles.bodyM) }
                },
            )
        }
    }
}

@Composable
internal fun rowIcon(icon: String): ImageVector = when (icon) {
    "Tune" -> COUIIcons.Tune
    "Lock" -> COUIIcons.Lock
    "Settings" -> COUIIcons.Settings
    "Download" -> COUIIcons.Download
    "Contacts" -> COUIIcons.Contacts
    "Messages" -> COUIIcons.Messages
    "Folder" -> COUIIcons.Folder
    "Music" -> COUIIcons.Music
    "Info" -> COUIIcons.Info
    "Home" -> COUIIcons.Home
    "Photos", "Camera" -> COUIIcons.Photos
    "Theme" -> COUIIcons.Theme
    "Timer" -> COUIIcons.Timer
    "VolumeUp" -> COUIIcons.VolumeUp
    else -> COUIIcons.GridView
}

@Composable
private fun Banner(onMelody: () -> Unit, refreshed: Boolean, isEn: Boolean = false, playVideo: Boolean = true) {
    val colors = COUITheme.colorScheme
    val identity = remember(colors.labelTheme) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = Color.White)) { append("O") }
            withStyle(SpanStyle(color = colors.labelTheme)) { append("Flow") }
        }
    }
    val interaction = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth().padding(horizontal = pageGutter(refreshed)).padding(bottom = 18.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = {},
                    onLongClick = onMelody,
                    onLongClickLabel = if (isEn) "Banner melody" else "Мелодия баннера",
                    hapticFeedbackEnabled = false,
                ),
            cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
            insideMargin = PaddingValues(0.dp),
            colors = CardDefaults.defaultColors(color = Color(0xFF241E21)),
        ) {
            Box(Modifier.fillMaxWidth()) {
                Image(
                    painter = painterResource(R.drawable.oflow_banner_coloros),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                BannerVideoBackground(
                    rawResId = R.raw.oflow_banner_coloros17,
                    playing = playVideo,
                    modifier = Modifier.matchParentSize(),
                )
                Column(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = if (refreshed) 20.dp else 24.dp, vertical = 33.dp),
                ) {
                    Text(
                        identity,
                        style = COUITheme.textStyles.displayM,
                        fontSize = if (refreshed) 36.sp else 49.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (isEn) "ColorOS theming module" else "Модуль оформления ColorOS",
                        style = COUITheme.textStyles.bodyM,
                        color = Color(0xFFCBC1C5),
                    )
                }
            }
        }
    }
}

@Composable
private fun BannerVideoBackground(
    rawResId: Int,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val shouldPlay = playing && resumed
    val latestShouldPlay by rememberUpdatedState(shouldPlay)
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var prepared by remember { mutableStateOf(false) }
    val cropMatrix = remember { Matrix() }

    LaunchedEffect(shouldPlay, prepared, player) {
        val mp = player ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        runCatching {
            if (shouldPlay && !mp.isPlaying) mp.start()
            else if (!shouldPlay && mp.isPlaying) mp.pause()
        }
    }

    fun releaseActive() {
        prepared = false
        runCatching { player?.release() }
        player = null
        runCatching { surface?.release() }
        surface = null
    }

    DisposableEffect(Unit) {
        onDispose { releaseActive() }
    }

    fun applyCenterCrop(view: TextureView, videoWidth: Int, videoHeight: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoWidth <= 0 || videoHeight <= 0) return
        val ratioView = vw / vh
        val ratioVideo = videoWidth.toFloat() / videoHeight.toFloat()
        val scaleX: Float
        val scaleY: Float
        if (ratioVideo > ratioView) {
            scaleX = ratioVideo / ratioView
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = ratioView / ratioVideo
        }
        cropMatrix.setScale(scaleX, scaleY, vw * 0.5f, vh * 0.5f)
        view.setTransform(cropMatrix)
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            var videoW = 0
            var videoH = 0
            TextureView(ctx).apply {
                isOpaque = false
                alpha = 0f
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        releaseActive()
                        val s = Surface(st)
                        surface = s
                        val mp = MediaPlayer()
                        player = mp
                        runCatching {
                            ctx.resources.openRawResourceFd(rawResId).use { afd ->
                                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                            }
                            mp.setSurface(s)
                            mp.isLooping = false
                            mp.setVolume(0f, 0f)
                            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                            mp.setOnVideoSizeChangedListener { _, vw, vh ->
                                if (player !== mp) return@setOnVideoSizeChangedListener
                                videoW = vw
                                videoH = vh
                                applyCenterCrop(this@apply, vw, vh)
                            }
                            mp.setOnPreparedListener { ready ->
                                if (player !== ready) {
                                    runCatching { ready.release() }
                                    return@setOnPreparedListener
                                }
                                prepared = true
                                videoW = ready.videoWidth
                                videoH = ready.videoHeight
                                applyCenterCrop(this@apply, videoW, videoH)
                                if (latestShouldPlay) runCatching { ready.start() }
                            }
                            mp.setOnErrorListener { failed, _, _ ->
                                if (player === failed) releaseActive() else runCatching { failed.release() }
                                true
                            }
                            mp.prepareAsync()
                        }.onFailure {
                            releaseActive()
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                        applyCenterCrop(this@apply, videoW, videoH)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        releaseActive()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                        if (prepared && alpha < 1f) {
                            alpha = 1f
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun Identity(refreshed: Boolean, isEn: Boolean = false) {
    Box(Modifier.fillMaxWidth().padding(horizontal = pageGutter(refreshed)).padding(bottom = 16.dp)) {
        Card(
            Modifier.fillMaxWidth(),
            cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
            insideMargin = PaddingValues(horizontal = if (refreshed) 20.dp else 24.dp, vertical = 20.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text("OFlow", style = COUITheme.textStyles.headlineM)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isEn) "Module version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                    else "Версия модуля ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isEn) "ColorOS launcher, shade, and system interface customization module"
                    else "Модуль оформления лаунчера, шторки и системного интерфейса ColorOS",
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }
    }
}

private val RestartActions = listOf(
    ConfirmKind.RESTART_LAUNCHER,
    ConfirmKind.RESTART_SYSTEM_UI,
    ConfirmKind.RESTART_CAMERA,
    ConfirmKind.RESTART_SIDEBAR,
    ConfirmKind.SOFT_REBOOT,
)

@Composable
private fun RestartMenu(
    actions: ModuleActions,
    modifier: Modifier = Modifier,
    confirm: (DialogModel) -> Unit,
) {
    val label = stringResource(R.string.ui_restart_menu)
    var expanded by remember { mutableStateOf(false) }
    val onConfirm by rememberUpdatedState(confirm)
    val entry = remember(actions) {
        DropdownEntry(RestartActions.map { kind ->
            val dialog = actions.restartDialog(kind)
            DropdownItem(text = dialog.title, onClick = {
                expanded = false
                onConfirm(dialog)
            })
        })
    }
    Box(modifier) {
        ModuleToolbarButton(ModuleGlyphs.restart, label) { expanded = !expanded }
        OverlayDropdownPopup(
            entry = entry,
            show = expanded,
            onDismiss = { expanded = false },
            onDismissFinished = {},
            maxHeight = null,
            dropdownColors = DropdownDefaults.dropdownColors(),
            renderInRootScaffold = false,
        )
    }
}

@Composable
private fun ModuleDialog(
    model: DialogModel?,
    isEn: Boolean = false,
    root: Boolean = false,
    onConfirm: (ConfirmKind) -> Unit,
    set: (DialogModel?) -> Unit,
) {
    if (model == null) return
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    val dismiss = { set(model.copy(visible = false)) }
    val confirmAndDismiss = {
        val kind = model.kind
        set(model.copy(visible = false))
        onConfirm(kind)
    }
    OverlayDialog(
        show = model.visible,
        title = model.title,
        summary = model.summary,
        backgroundModifier = blur?.backgroundModifier ?: Modifier,
        backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
        materialStroke = blur != null,
        renderInRootScaffold = root,
        onDismissRequest = dismiss,
        onDismissFinished = { set(null) },
    ) {
        if (model.kind != ConfirmKind.INFO_ONLY) {
            DialogButtonBar(
                negative = DialogButtonBarAction(if (isEn) "Cancel" else "Отмена", onClick = dismiss),
                positive = DialogButtonBarAction(model.positiveLabel, recommended = true, onClick = confirmAndDismiss),
            )
        } else {
            DialogButtonBar(negative = null, positive = DialogButtonBarAction(if (isEn) "Close" else "Закрыть", onClick = dismiss))
        }
    }
}

private class BottomPadding(private val page: PaddingValues, private val host: PaddingValues) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = page.calculateLeftPadding(layoutDirection)
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = page.calculateRightPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = page.calculateTopPadding()
    override fun calculateBottomPadding(): Dp = max(page.calculateBottomPadding(), host.calculateBottomPadding())
}
