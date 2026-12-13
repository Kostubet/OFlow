package com.cosmod.launcherglass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.CouiTopBarStyle
import com.kostubet.cpi.design.PageList
import com.kostubet.cpi.design.couiPageScroll
import io.github.suqi8.coui.kmp.basic.Badge
import io.github.suqi8.coui.kmp.basic.BadgeBox
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.FloatingActionButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchBar
import io.github.suqi8.coui.kmp.basic.rememberTopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.topAppBarSearchContent
import io.github.suqi8.coui.kmp.basic.topAppBarSearchResults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Messages
import io.github.suqi8.coui.kmp.icon.extended.Pin
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityCatalogPage(
    snapshot: () -> String,
    filter: CatalogFilter,
    refreshRevision: Int,
    onFilterSelected: (CatalogFilter) -> Unit,
    onOpenConfig: (CommunityApi.Entry) -> Unit,
    onOpenPublish: (String) -> Unit,
    onAccount: () -> Unit,
    onInbox: () -> Unit,
    unread: Int,
    onUnreadChanged: (Int) -> Unit,
    onBack: () -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchState = rememberTopAppBarSearchState(active = searching)
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(context, lifecycle, refreshRevision) {
        if (!CommunityAccount.configured) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                val count = withContext(Dispatchers.IO) {
                    if (CommunityAccount.get(context).identity == null) 0
                    else CommunitySocialApi.unreadCount(context)
                }
                onUnreadChanged(count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the last confirmed count until the next successful refresh.
            }
        }
    }
    val focus = LocalFocusManager.current
    fun setSearch(active: Boolean) {
        searching = active
        if (!active) {
            query = ""
            focus.clearFocus()
        }
    }
    BackHandler(searching) { setSearch(false) }
    CouiPageScaffold(
        title = stringResource(R.string.community_title), onBack = onBack,
        topBarStyle = CouiTopBarStyle.Refreshed, topBarGlowEnabled = false, topBarBlurOnScroll = true,
        topBarSearchState = searchState.takeIf { CommunityAccount.configured },
        topBarBottomContent = {
            if (CommunityAccount.configured) TopAppBarSearchBar(
                query = query, onQueryChange = { query = it.take(80) }, expanded = searching,
                onExpandedChange = ::setSearch, cancelText = stringResource(android.R.string.cancel),
                label = stringResource(R.string.community_search),
            )
        },
        actions = {
            if (!searching && CommunityAccount.configured) {
                IconButton(onClick = onInbox) {
                    BadgeBox(badge = { Badge(count = unread, visible = unread > 0) }) {
                        Icon(COUIIcons.CommunityBell, stringResource(R.string.community_social_notifications),
                            Modifier.size(22.dp))
                    }
                }
                IconButton(onClick = onAccount) {
                    Icon(COUIIcons.Contacts, stringResource(R.string.community_account), Modifier.size(22.dp))
                }
            }
        },
    ) { chrome ->
        CommunityCatalog(
            snapshot = snapshot,
            onPreview = {},
            onAccount = onAccount,
            pagePadding = chrome.contentPadding,
            modifier = Modifier.fillMaxSize().then(
                if (searching) Modifier.topAppBarSearchResults(searchState)
                else Modifier.topAppBarSearchContent(searchState),
            ),
            externalQuery = query, selectedFilter = filter, onFilterSelected = onFilterSelected,
            onOpenConfig = onOpenConfig, onOpenPublish = onOpenPublish,
            showPublishButton = !searching, refreshRevision = refreshRevision,
            listModifier = Modifier.couiPageScroll(chrome),
        )
    }
}

@Composable
internal fun CommunityPublishScreen(
    nickname: String,
    snapshot: () -> String,
    onPublished: () -> Unit,
    onBack: () -> Unit,
) {
    val request = rememberCommunityRequest()
    var title by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var description by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var confirm by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(enabled = request.busy) {}
    CouiPageScaffold(
        title = stringResource(R.string.community_publish),
        onBack = { if (!request.busy) onBack() },
        topBarStyle = CouiTopBarStyle.Refreshed,
        topBarGlowEnabled = false, topBarBlurOnScroll = true,
        bottomBar = {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(16.dp)) {
                CatalogActionButton(stringResource(R.string.community_publish_action),
                    enabled = !request.busy && title.text.isNotBlank()) {
                    focus.clearFocus()
                    confirm = true
                }
            }
        },
    ) { chrome ->
        PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
            item {
                CommunityCard {
                    BasicComponent(title = stringResource(R.string.community_current_settings),
                        summary = stringResource(R.string.community_publish_hint, nickname))
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CatalogField(title, { title = it }, R.string.community_config_name, SettingsTransfer.TITLE_LIMIT,
                        enabled = !request.busy)
                    CatalogField(description, { description = it }, R.string.community_description,
                        SettingsTransfer.DESCRIPTION_LIMIT, multiline = true, enabled = !request.busy)
                }
            }
            if (request.busy) item { CommunityLoading() }
            else if (request.status != 0) item {
                CommunityCard { BasicComponent(title = stringResource(request.status)) }
            }
        }
        if (confirm) CommunityConfirm(
            R.string.community_publish, stringResource(R.string.community_publish_hint, nickname),
            R.string.community_publish_action, dismiss = { confirm = false },
            confirm = {
                confirm = false
                request.run({ publish(title.text.trim(), description.text.trim(), snapshot()) }) {
                    onPublished()
                }
            },
        )
    }
}

private data class CommunityDetail(
    val document: SettingsTransfer.Document,
    val entry: CommunityApi.Entry?,
    val sections: List<CommunityConfigSection>,
    val signedIn: Boolean,
    val permissions: CommunitySocialApi.CatalogPermissions,
    val owned: Boolean,
)

private enum class ConfigAction { APPLY, REMOVE, MODERATE }

@Composable
internal fun CommunityConfigScreen(
    configId: String,
    highlightedCommentId: String?,
    initialEntry: CommunityApi.Entry?,
    snapshot: () -> String,
    onApply: (SettingsTransfer.Document) -> Unit,
    onOpenAuthor: (String) -> Unit,
    onAccount: () -> Unit,
    onRemoved: () -> Unit,
    onBack: () -> Unit,
    revision: Int,
) {
    var detail by remember(configId) { mutableStateOf<CommunityDetail?>(null) }
    var action by remember(configId) { mutableStateOf<ConfigAction?>(null) }
    var showComments by rememberSaveable(configId, highlightedCommentId) {
        mutableStateOf(highlightedCommentId != null)
    }
    val request = rememberCommunityRequest()
    val context = LocalContext.current.applicationContext
    val listState = rememberLazyListState()

    fun load() {
        request.run(work = {
            val doc = download(configId)
            val row = entry(configId) ?: initialEntry
            val signedIn = identity != null
            val owns = signedIn && name()?.equals(doc.metadata.author, ignoreCase = true) == true
            val values = runCatching { SettingsTransfer.parse(snapshot()) }.getOrDefault(emptyMap())
            val permissions = if (signedIn) CommunitySocialApi.permissions(context)
                else CommunitySocialApi.CatalogPermissions()
            CommunityDetail(doc, row, CommunityConfigSection.changed(SettingsTransfer.appliedValues(doc.values), values),
                signedIn, permissions, owns)
        }) { detail = it }
    }

    LaunchedEffect(configId, revision) { load() }

    val loaded = detail
    val entry = loaded?.entry
    val prefixes by rememberProfilePrefixes(listOfNotNull(entry?.authorId), revision)
    val sectionLabels = CommunityConfigSection.entries.associateWith { stringResource(it.label) }
    CouiPageScaffold(
        title = loaded?.document?.metadata?.title?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.community_config_name),
        onBack = onBack, topBarStyle = CouiTopBarStyle.Refreshed, topBarGlowEnabled = false, topBarBlurOnScroll = true,
        bottomBar = {
            if (loaded != null) Row(
                Modifier.fillMaxWidth().background(COUITheme.colorScheme.background)
                    .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                entry?.reactions?.let { reactions ->
                    CatalogReaction(true, reactions.likes, reactions.liked, !request.busy, showCount = true, floating = true) {
                        if (!loaded.signedIn) onAccount()
                        else request.run({ setReaction(configId, CommunityApi.Reaction.LIKE, !reactions.liked) }) {
                            detail = loaded.copy(entry = entry.copy(reactions = it))
                        }
                    }
                    CatalogReaction(false, reactions.favorites, reactions.favorited, !request.busy, showCount = true, floating = true) {
                        if (!loaded.signedIn) onAccount()
                        else request.run({ setReaction(configId, CommunityApi.Reaction.FAVORITE, !reactions.favorited) }) {
                            detail = loaded.copy(entry = entry.copy(reactions = it))
                        }
                    }
                }
                FloatingActionButton(
                    onClick = { action = ConfigAction.APPLY },
                    modifier = Modifier.weight(1f),
                    enabled = !request.busy,
                    shape = RoundedCornerShape(24.dp),
                    minHeight = 44.dp,
                    containerColor = COUITheme.colorScheme.primary,
                    contentColor = COUITheme.colorScheme.onPrimary,
                ) {
                    Text(stringResource(R.string.ui_config_apply),
                        color = COUITheme.colorScheme.onPrimary, style = COUITheme.textStyles.bodyL)
                }
            }
        },
    ) { chrome ->
        PageList(chrome, chrome.contentPadding, listState) {
            if (loaded != null) {
                item(key = "metadata") {
                    val metadata = loaded.document.metadata
                    CommunityCard {
                        CardListGroup {
                            if (metadata.author.isNotBlank()) item {
                                ArrowPreference(
                                    title = stringResource(R.string.community_handle, metadata.author),
                                    summary = entry?.let { rememberSocialDate(it.createdAt) },
                                    startAction = { CommunityAuthorAvatar(entry?.avatarKey, Modifier.size(44.dp)) },
                                    endActions = { prefixes[entry?.authorId]?.let { ProfilePrefixTag(it) } },
                                    onClick = { onOpenAuthor(entry?.authorId ?: "@" + metadata.author) },
                                )
                            }
                            if (metadata.description.isNotBlank()) item {
                                Text(
                                    text = metadata.description,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelPrimary,
                                )
                            }
                        }
                    }
                }
                item(key = "preview") {
                    CommunityConfigPreview(loaded.document, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    val changes = if (loaded.sections.isEmpty()) stringResource(R.string.community_no_changes)
                    else loaded.sections.joinToString(" · ") { section -> sectionLabels.getValue(section) }
                    CommunityCard {
                        BasicComponent(title = stringResource(R.string.community_affected), summary = changes)
                    }
                }
                item(key = "manage") {
                    if (entry != null && (loaded.permissions.developer || loaded.owned || loaded.permissions.moderateConfigs)) CommunityCard {
                        CardListGroup {
                            if (loaded.permissions.developer) item {
                                BasicComponent(
                                    title = stringResource(if (entry.pinned) R.string.community_unpin else R.string.community_pin),
                                    startAction = { Icon(COUIIcons.Pin, null, Modifier.size(22.dp)) },
                                    enabled = !request.busy, onClick = {
                                        request.run({ setPin(configId, !entry.pinned) }) {
                                            detail = loaded.copy(entry = entry.copy(pinned = !entry.pinned))
                                        }
                                    },
                                )
                            }
                            if (loaded.owned || loaded.permissions.moderateConfigs) item {
                                BasicComponent(
                                    title = stringResource(if (loaded.owned) R.string.community_remove
                                        else R.string.community_social_moderate),
                                    startAction = { Icon(COUIIcons.Delete, null, Modifier.size(22.dp),
                                        tint = COUITheme.colorScheme.labelTheme) },
                                    enabled = !request.busy,
                                    onClick = { action = if (loaded.owned) ConfigAction.REMOVE else ConfigAction.MODERATE },
                                )
                            }
                        }
                    }
                }
                item(key = "comments") {
                    CommunityCard {
                        ArrowPreference(
                            title = stringResource(R.string.community_social_comments),
                            summary = entry?.comments?.let { it.toString() },
                            startAction = { Icon(COUIIcons.Messages, null, Modifier.size(22.dp)) },
                            onClick = { showComments = true },
                        )
                    }
                }
            }
            if (request.status != 0) item(key = "error") {
                CommunityCard {
                    ArrowPreference(stringResource(request.status), summary = stringResource(R.string.community_retry),
                        onClick = ::load)
                }
            } else if (loaded == null) item(key = "loading") { CommunityLoading() }
        }
        if (loaded != null && showComments) CommunityDiscussion(
            configId = configId,
            initialCount = entry?.comments,
            canModerate = loaded.permissions.moderateComments,
            onCountChange = { difference ->
                detail = detail?.let { current ->
                    current.copy(entry = current.entry?.let { row ->
                        row.copy(comments = (row.comments + difference).coerceAtLeast(0L))
                    })
                }
            },
            onOpenProfile = onOpenAuthor,
            onSignIn = onAccount,
            onDismiss = { showComments = false },
            highlightedCommentId = highlightedCommentId,
        )
        if (loaded != null) when (action) {
            ConfigAction.APPLY -> CommunityConfirm(
                R.string.community_apply_title,
                stringResource(R.string.community_apply_hint, loaded.document.metadata.title),
                R.string.ui_config_apply, dismiss = { action = null },
                confirm = {
                    action = null
                    onApply(loaded.document)
                    detail = loaded.copy(sections = emptyList())
                },
            )
            ConfigAction.REMOVE -> CommunityConfirm(
                R.string.community_remove,
                stringResource(R.string.community_remove_hint, loaded.document.metadata.title),
                R.string.community_remove_action, dismiss = { action = null },
                confirm = {
                    action = null
                    request.run({ remove(configId) }) { onRemoved() }
                },
            )
            ConfigAction.MODERATE -> CommunityModerationSheet(
                configId = configId,
                onDismiss = { action = null },
                onRemoved = { action = null; onRemoved() },
            )
            null -> Unit
        }
    }
}

@Composable
private fun CommunityCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp)) { content() }
}

@Composable
internal fun CatalogActionButton(
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    io.github.suqi8.coui.kmp.basic.TextButton(
        text = text, onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(),
        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
    )
}
