package com.cosmod.launcherglass.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.cosmod.launcherglass.community.CommunityOAuth
import com.cosmod.launcherglass.community.CommunityNotifications
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.FloatingActionButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SearchBar
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.window.WindowDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class CatalogFilter(val label: Int) {
    ALL(R.string.community_filter_all),
    FAVORITES(R.string.community_filter_favorites),
    MINE(R.string.community_mine),
}

@Composable
internal fun CommunityCatalog(
    snapshot: () -> String,
    onPreview: (SettingsTransfer.Document) -> Unit,
    onAccount: () -> Unit,
    modifier: Modifier = Modifier,
    externalQuery: String? = null,
    selectedFilter: CatalogFilter = CatalogFilter.ALL,
    onFilterSelected: (CatalogFilter) -> Unit = {},
    onOpenConfig: ((CommunityApi.Entry) -> Unit)? = null,
    onOpenPublish: ((String) -> Unit)? = null,
    showPublishButton: Boolean = true,
    refreshRevision: Int = 0,
    listModifier: Modifier = Modifier,
    pagePadding: PaddingValues = PaddingValues(0.dp),
) {
    if (!CommunityAccount.configured) {
        Column(Modifier.padding(pagePadding)) { CommunityUnavailable() }
        return
    }

    val focus = LocalFocusManager.current
    val request = rememberCommunityRequest()
    var localQuery by remember { mutableStateOf("") }
    val query = externalQuery ?: localQuery
    var loadedQuery by remember { mutableStateOf<String?>(null) }
    var catalogFilter by remember(selectedFilter) { mutableStateOf(selectedFilter) }
    val mine = catalogFilter == CatalogFilter.MINE
    val favorites = catalogFilter == CatalogFilter.FAVORITES
    var signedIn by remember { mutableStateOf(false) }
    var canPin by remember { mutableStateOf(false) }
    var supportsReactions by remember { mutableStateOf<Boolean?>(null) }
    var entries by remember { mutableStateOf<List<CommunityApi.Entry>>(emptyList()) }
    val prefixes by rememberProfilePrefixes(remember(entries) { entries.mapNotNull { it.authorId }.distinct() }, refreshRevision)
    var hasMore by remember { mutableStateOf(false) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var removeEntry by remember { mutableStateOf<CommunityApi.Entry?>(null) }
    var showRemoval by remember { mutableStateOf(false) }
    var showPublish by remember { mutableStateOf(false) }
    var showAccountRequired by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val filter = query.trim()

    var accountSync by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) accountSync++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(accountSync, refresh, refreshRevision) {
        try {
            val isSignedIn = withContext(Dispatchers.IO) { CommunityAccount.get(context).identity != null }
            signedIn = isSignedIn
            canPin = isSignedIn && onOpenConfig == null && withContext(Dispatchers.IO) {
                CommunityAccount.get(context).canPin()
            }
            if (!isSignedIn && catalogFilter != CatalogFilter.ALL) {
                catalogFilter = CatalogFilter.ALL
                entries = emptyList()
                loadedQuery = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            request.status = communityError(error)
        }
    }
    val canSearch = (!mine && !favorites) || signedIn
    LaunchedEffect(filter, catalogFilter, canSearch, refresh, refreshRevision) {
        if (!canSearch) return@LaunchedEffect
        searchLoading = true
        searchError = 0
        try {
            if (filter.isNotEmpty()) delay(320)
            val page = withContext(Dispatchers.IO) {
                CommunityAccount.get(context).search(filter, null, mine, favorites)
            }
            entries = page.entries
            supportsReactions = page.supportsReactions
            hasMore = page.entries.size == CommunityApi.PAGE_SIZE
            loadedQuery = filter
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            searchError = communityError(error)
        } finally {
            searchLoading = false
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (externalQuery == null) SearchBar(
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { localQuery = it.take(80) },
                        onSearch = { focus.clearFocus(); refresh++ },
                        expanded = query.isNotEmpty(),
                        onExpandedChange = { if (!it) focus.clearFocus() },
                        label = stringResource(R.string.community_search),
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                onExpandedChange = { if (!it) focus.clearFocus() },
                insideMargin = DpSize.Zero,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {}
            if (externalQuery == null) Spacer(Modifier.height(12.dp))
            // The list must extend under the top bar so COUI can sample the scrolling content.
            val listPadding = remember(pagePadding) {
                object : PaddingValues by PaddingValues(horizontal = 16.dp) {
                    override fun calculateTopPadding() = pagePadding.calculateTopPadding()
                    override fun calculateBottomPadding() = pagePadding.calculateBottomPadding() + 88.dp
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).then(listModifier),
                contentPadding = listPadding,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (signedIn && showPublishButton) item(key = "catalog-filters") {
                    val visibleFilters = remember(supportsReactions) {
                        CatalogFilter.entries.filter { supportsReactions != false || it != CatalogFilter.FAVORITES }
                    }
                    val selectedIdx = visibleFilters.indexOf(catalogFilter).coerceAtLeast(0)
                    SegmentButton(
                        items = visibleFilters.map { stringResource(it.label) },
                        selectedIndex = selectedIdx,
                        onSelectedIndexChange = { index ->
                            val picked = visibleFilters.getOrNull(index) ?: return@SegmentButton
                            if (picked != catalogFilter && !request.busy) {
                                catalogFilter = picked
                                onFilterSelected(picked)
                                entries = emptyList()
                                loadedQuery = null
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !request.busy,
                    )
                }
                if ((searchLoading || request.busy) && entries.isEmpty()) item { CommunityLoading() }
                val message = request.status.takeIf { it != 0 } ?: searchError.takeIf { it != 0 }
                when {
                    message != null -> item {
                        BasicComponent(title = stringResource(message),
                            onClick = if (searchError == 0) null else ({ refresh++ }))
                    }
                    loadedQuery == filter && entries.isEmpty() && !searchLoading -> item {
                        BasicComponent(title = stringResource(R.string.community_empty))
                    }
                }
                if (loadedQuery == filter) {
                    val pinned = entries.filter { it.pinned && catalogFilter == CatalogFilter.ALL && query.isBlank() }
                    val regular = if (pinned.isEmpty()) entries else entries.filterNot { it.pinned }
                    val groups = listOf(R.string.community_pinned to pinned,
                        (if (filter.isNotEmpty()) R.string.community_find else R.string.community_publications) to regular)
                    for ((label, group) in groups) {
                        if (group.isEmpty()) continue
                        item(key = label) { PreferenceCategory(title = stringResource(label)) }
                        group.chunked(8).forEach { chunk ->
                            item(key = chunk.first().id) {
                                Card(Modifier.fillMaxWidth()) {
                                    CardListGroup {
                                        chunk.forEach { entry ->
                                            item(key = entry.id) {
                                                CatalogEntry(
                                                    entry, !request.busy && !searchLoading, canPin && onOpenConfig == null,
                                                    mine && onOpenConfig == null,
                                                    prefix = prefixes[entry.authorId],
                                                    showLike = onOpenConfig == null,
                                                    onPreview = {
                                                        focus.clearFocus()
                                                        if (onOpenConfig != null) onOpenConfig(entry)
                                                        else request.run({ download(entry.id) }, onPreview)
                                                    },
                                                    onReaction = { reaction, selected ->
                                                        if (!signedIn) showAccountRequired = true
                                                        else request.run({ setReaction(entry.id, reaction, selected) }) { reactions ->
                                                            entries = entries.map { if (it.id == entry.id) it.copy(reactions = reactions) else it }
                                                            if (favorites && !reactions.favorited) refresh++
                                                        }
                                                    },
                                                    onPin = { request.run({ setPin(entry.id, !entry.pinned) }) { refresh++ } },
                                                    onRemove = { removeEntry = entry; showRemoval = true },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (hasMore && loadedQuery == filter && entries.isNotEmpty()) item {
                    CouiAction(stringResource(R.string.community_more), false, {
                        val cursor = entries.last()
                        val scope = catalogFilter
                        request.run({ search(filter, cursor, scope == CatalogFilter.MINE, scope == CatalogFilter.FAVORITES) }) { page ->
                            if (query.trim() == filter && catalogFilter == scope && entries.lastOrNull() == cursor) {
                                entries = (entries + page.entries).distinctBy { it.id }
                                hasMore = page.entries.size == CommunityApi.PAGE_SIZE
                            }
                        }
                    }, Modifier.fillMaxWidth(), enabled = !request.busy && !searchLoading)
                }
            }
        }
        if ((searchLoading || request.busy) && entries.isNotEmpty()) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 22.dp, bottom = 24.dp),
                size = 28.dp,
            )
        }
        FloatingActionButton(
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp + pagePadding.calculateBottomPadding()),
            enabled = !request.busy,
            visible = showPublishButton && !showPublish && !showAccountRequired,
            material = true,
            onClick = {
                focus.clearFocus()
                request.run({ name() }) { publicName ->
                    nickname = publicName
                    if (publicName == null) showAccountRequired = true
                    else if (onOpenPublish != null) onOpenPublish(publicName)
                    else showPublish = true
                }
            },
        ) {
            Icon(
                imageVector = COUIIcons.Add,
                contentDescription = stringResource(R.string.community_publish),
                modifier = Modifier.size(24.dp),
            )
        }
    }
    WindowDialog(
        show = showAccountRequired,
        title = stringResource(R.string.community_account),
        summary = stringResource(R.string.community_sign_in_required),
        onDismissRequest = { showAccountRequired = false },
    ) {
        CouiAction(stringResource(R.string.community_open_account), true, {
            showAccountRequired = false
            onAccount()
        }, Modifier.fillMaxWidth())
    }
    PublishConfigDialog(showPublish, nickname.orEmpty(), snapshot, { showPublish = false }) {
        showPublish = false
        request.status = R.string.community_published
        catalogFilter = CatalogFilter.ALL
        localQuery = ""
        refresh++
    }
    removeEntry?.let { entry ->
        CouiConfirmation(showRemoval, stringResource(R.string.community_remove),
            stringResource(R.string.community_remove_hint, entry.title),
            stringResource(android.R.string.cancel), stringResource(R.string.community_remove_action),
            onDismissRequest = { showRemoval = false }, onNegative = { showRemoval = false },
            onPositive = {
                showRemoval = false
                request.run({ remove(entry.id) }) { entries = entries.filterNot { it.id == entry.id } }
            }, onDismissFinished = { removeEntry = null }, content = null, useCouiWindow = true)
    }
}

@Composable
private fun CatalogEntry(
    entry: CommunityApi.Entry,
    enabled: Boolean,
    canPin: Boolean,
    canRemove: Boolean,
    prefix: CommunitySocialApi.ProfilePrefix?,
    showLike: Boolean,
    onPreview: () -> Unit,
    onReaction: (CommunityApi.Reaction, Boolean) -> Unit,
    onPin: () -> Unit,
    onRemove: () -> Unit,
) {
    BasicComponent(
        title = entry.title,
        summary = stringResource(R.string.community_publication_by_date, entry.author, rememberSocialDate(entry.createdAt)),
        enabled = enabled,
        startAction = { CommunityAuthorAvatar(entry.avatarKey) },
        endActions = {
            prefix?.let { ProfilePrefixTag(it, Modifier.widthIn(max = 88.dp)) }
            entry.reactions?.let { reactions ->
                if (showLike) CatalogReaction(true, reactions.likes, reactions.liked, enabled) {
                    onReaction(CommunityApi.Reaction.LIKE, !reactions.liked)
                }
                CatalogReaction(
                    like = false, reactions.favorites, reactions.favorited, enabled,
                ) { onReaction(CommunityApi.Reaction.FAVORITE, !reactions.favorited) }
            }
        },
        onClick = onPreview,
    )
    if (canPin) BasicComponent(title = stringResource(if (entry.pinned) R.string.community_unpin else R.string.community_pin),
        enabled = enabled, onClick = onPin)
    if (canRemove) BasicComponent(title = stringResource(R.string.community_remove), enabled = enabled, onClick = onRemove)
}

@Composable
internal fun CatalogReaction(
    like: Boolean,
    count: Long,
    active: Boolean,
    enabled: Boolean,
    showCount: Boolean = false,
    floating: Boolean = false,
    onClick: () -> Unit,
) {
    val vector = if (like) {
        if (active) COUIIcons.CommunityHeartFill else COUIIcons.CommunityHeart
    } else {
        if (active) COUIIcons.CommunityStarFill else COUIIcons.CommunityStar
    }
    val label = stringResource(if (like) {
        if (active) R.string.community_unlike else R.string.community_like
    } else {
        if (active) R.string.community_unfavorite else R.string.community_favorite
    })
    val labelModifier = Modifier.semantics { contentDescription = "$label, $count"; selected = active }
    val content: @Composable () -> Unit = {
        val tint = if (active) COUITheme.colorScheme.labelTheme else COUITheme.colorScheme.labelPrimary
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(vector, null, Modifier.size(22.dp), tint = tint)
            if (showCount) Text(count.toString(), color = tint, style = COUITheme.textStyles.bodyM)
        }
    }
    if (floating) {
        FloatingActionButton(
            onClick = onClick, modifier = labelModifier, enabled = enabled, material = true,
            minWidth = 64.dp, minHeight = 44.dp, containerColor = COUITheme.colorScheme.surface,
        ) { content() }
    } else {
        IconButton(onClick = onClick, modifier = labelModifier, enabled = enabled,
            material = false, backgroundColor = Color.Transparent) { content() }
    }
}

@Composable
internal fun CommunityLoading(label: Int = R.string.community_working) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(size = 22.dp, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(label), color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyM)
    }
}

@Composable
internal fun CommunityAccountScreen(
    signInResult: CommunityOAuth.Result?,
    onCatalog: ((CatalogFilter) -> Unit)? = null,
    onOpenProfile: ((String) -> Unit)? = null,
    onEditProfile: (() -> Unit)? = null,
    onProfileChanged: () -> Unit = {},
    profileRevision: Int = 0,
    onSignInHandled: () -> Unit,
) {
    if (!CommunityAccount.configured) {
        CommunityUnavailable()
        return
    }
    val request = rememberCommunityRequest()
    val context = LocalContext.current
    var connected by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf<CommunityApi.Profile?>(null) }
    var accountChecked by remember(profileRevision) { mutableStateOf(false) }
    var editLegacyProfile by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    LaunchedEffect(signInResult, profileRevision) {
        if (signInResult == null && accountChecked) return@LaunchedEffect
        accountChecked = true
        if (signInResult != null) onSignInHandled()
        when (signInResult) {
            CommunityOAuth.Result.CANCELLED -> request.status = R.string.community_github_cancelled
            CommunityOAuth.Result.FAILED -> request.status = R.string.community_github_failed
            else -> request.run({ identity?.let { profile() } }) { account ->
                connected = account != null
                profile = account
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!connected) {
            PreferenceCategory(title = stringResource(R.string.community_sign_in))
            Card(Modifier.fillMaxWidth()) {
                ArrowPreference(stringResource(R.string.community_github_sign_in),
                    summary = stringResource(R.string.community_github_hint), enabled = !request.busy,
                    startAction = { Icon(COUIIcons.Contacts, null, Modifier.size(24.dp)) }, onClick = {
                    request.run({ beginGitHubSignIn() }) { url ->
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure {
                            request.status = R.string.community_github_failed
                        }
                    }
                })
            }
        } else {
            val current = profile
            PreferenceCategory(title = stringResource(R.string.community_profile))
            Card(Modifier.fillMaxWidth()) {
                CardListGroup {
                    item {
                        val route = current?.id ?: current?.name?.let { "@$it" }
                        val canOpen = route != null && onOpenProfile != null
                        ArrowPreference(
                            title = current?.name?.let { stringResource(R.string.community_handle, it) }
                                ?: stringResource(R.string.community_social_edit_profile),
                            summary = stringResource(R.string.community_github_connected),
                            startAction = { CommunityAuthorAvatar(current?.avatarKey, Modifier.size(46.dp)) },
                            enabled = !request.busy,
                            onClick = {
                                if (canOpen) onOpenProfile.invoke(checkNotNull(route))
                                else if (onEditProfile != null) onEditProfile()
                                else editLegacyProfile = true
                            },
                        )
                    }
                }
            }
            onCatalog?.let { open ->
                PreferenceCategory(title = stringResource(R.string.community_publications))
                Card(Modifier.fillMaxWidth()) {
                    CardListGroup {
                        item { ArrowPreference(stringResource(R.string.community_filter_favorites),
                            startAction = { Icon(COUIIcons.CommunityStar, null, Modifier.size(24.dp)) },
                            onClick = { open(CatalogFilter.FAVORITES) }) }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                BasicComponent(title = stringResource(R.string.community_sign_out), enabled = !request.busy,
                    onClick = { confirmSignOut = true })
            }
        }
        if (request.busy) CommunityLoading()
        else if (request.status != 0) Card(Modifier.fillMaxWidth()) { BasicComponent(title = stringResource(request.status)) }
    }
    if (editLegacyProfile) OverlayBottomSheet(
        show = true, title = stringResource(R.string.community_social_edit_profile),
        renderInRootScaffold = false, onDismissRequest = { editLegacyProfile = false },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            CommunityProfileEditor(onChanged = { profile = it; onProfileChanged() })
        }
    }
    if (confirmSignOut) CommunityConfirm(R.string.community_sign_out, R.string.community_sign_out_hint,
        dismiss = { confirmSignOut = false }) {
        confirmSignOut = false
        request.run({ signOut() }) {
            CommunityNotifications.signOut(context)
            connected = false
            profile = null
            onProfileChanged()
        }
    }
}

@Composable
private fun PublishConfigDialog(
    show: Boolean,
    nickname: String,
    snapshot: () -> String,
    onDismiss: () -> Unit,
    onPublished: () -> Unit,
) {
    var title by remember { mutableStateOf(TextFieldValue()) }
    var description by remember { mutableStateOf(TextFieldValue()) }
    val request = rememberCommunityRequest()
    val name = title.text.trim()
    val dismiss = {
        if (!request.busy) {
            request.status = 0
            onDismiss()
        }
    }

    CouiConfirmation(
        show = show,
        title = stringResource(R.string.community_publish),
        summary = stringResource(R.string.community_publish_hint, nickname),
        negativeText = stringResource(android.R.string.cancel),
        positiveText = stringResource(R.string.community_publish_action),
        onDismissRequest = dismiss,
        onNegative = dismiss,
        onPositive = {
            val details = description.text.trim()
            request.run({ publish(name, details, snapshot()) }) {
                title = TextFieldValue()
                description = TextFieldValue()
                onPublished()
            }
        },
        onDismissFinished = {},
        positiveEnabled = !request.busy && name.isNotEmpty(),
        negativeEnabled = !request.busy,
        useCouiWindow = true,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CatalogField(title, { title = it }, R.string.community_config_name,
                    SettingsTransfer.TITLE_LIMIT, enabled = !request.busy)
                CatalogField(description, { description = it }, R.string.community_description,
                    SettingsTransfer.DESCRIPTION_LIMIT, multiline = true, enabled = !request.busy)
                if (request.busy) CommunityLoading()
                else if (request.status != 0) {
                    Text(stringResource(request.status), color = COUITheme.colorScheme.labelSecondary,
                        style = COUITheme.textStyles.bodyM)
                }
            }
        },
    )
}

@Composable
private fun CommunityUnavailable() {
    Card(Modifier.fillMaxWidth()) {
        BasicComponent(title = stringResource(R.string.community_unavailable),
            summary = stringResource(R.string.community_unavailable_hint))
    }
}

@Composable
internal fun CommunityConfirm(title: Int, summary: Int, dismiss: () -> Unit, confirm: () -> Unit) =
    CommunityConfirm(title, stringResource(summary), android.R.string.ok, dismiss, confirm)

@Composable
internal fun CommunityConfirm(title: Int, summary: String, action: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    OverlayBottomSheet(
        show = true, title = stringResource(title), onDismissRequest = dismiss,
        renderInRootScaffold = false,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(summary, color = COUITheme.colorScheme.labelSecondary)
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = dismiss),
                positive = DialogButtonBarAction(stringResource(action), recommended = true, onClick = confirm),
            )
        }
    }
}

@Composable
internal fun rememberCommunityRequest(): CommunityRequest {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    return remember(scope, context) { CommunityRequest(scope, context.applicationContext) }
}

internal class CommunityRequest(
    private val scope: CoroutineScope,
    private val context: Context,
) {
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf(0)

    fun <T> run(work: CommunityAccount.() -> T, onResult: (T) -> Unit) {
        if (busy) return
        status = 0
        busy = true
        scope.launch {
            try {
                onResult(withContext(Dispatchers.IO) { CommunityAccount.get(context).work() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = communityError(error)
            } finally {
                busy = false
            }
        }
    }
}

private fun communityError(error: Exception): Int = when {
    error !is CommunityApi.Failure -> R.string.community_error
    error.code == "23505" -> R.string.community_name_taken
    error.code == "PGRST202" -> R.string.community_backend_update
    error.status == 429 -> R.string.community_rate_limited
    error.status in 401..403 -> R.string.community_sign_in_required
    error.status == 404 -> R.string.community_missing_entry
    else -> R.string.community_error
}

@Composable
internal fun CatalogField(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    label: Int,
    limit: Int,
    multiline: Boolean = false,
    enabled: Boolean = true,
) {
    TextField(value = value, onValueChange = { if (it.text.length <= limit) onChange(it) },
        modifier = Modifier.fillMaxWidth(), backgroundMode = TextFieldMode.Rectangle,
        cornerRadius = 16.dp, label = stringResource(label), singleLine = !multiline, enabled = enabled,
        maxLines = if (multiline) 4 else 1)
}
