package com.cosmod.launcherglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.kostubet.cpi.design.panelBlur
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.icon.extended.Sort
import io.github.suqi8.coui.kmp.icon.extended.ExpandLess
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.COUIIndication
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class ReplyTarget(val rootId: String, val comment: CommunitySocialApi.Comment)
private data class ReplyPage(
    val rows: List<CommunitySocialApi.Comment>,
    val hasMore: Boolean,
    val focused: CommunitySocialApi.Comment? = null,
)

@Composable
internal fun CommunityDiscussion(
    configId: String,
    initialCount: Long?,
    canModerate: Boolean,
    onCountChange: (Long) -> Unit,
    onOpenProfile: (String) -> Unit,
    onSignIn: () -> Unit,
    onDismiss: () -> Unit,
    highlightedCommentId: String? = null,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest(configId)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val closeDiscussion = {
        focusManager.clearFocus()
        keyboard?.hide()
        onDismiss()
    }
    val composerFocus = remember(configId) { FocusRequester() }
    val listState = rememberLazyListState()
    var threads by remember(configId) { mutableStateOf(emptyList<CommunitySocialApi.Comment>()) }
    var extraRoot by remember(configId) { mutableStateOf<CommunitySocialApi.Comment?>(null) }
    var replyPages by remember(configId) { mutableStateOf(emptyMap<String, ReplyPage>()) }
    var expanded by remember(configId) { mutableStateOf(emptySet<String>()) }
    var reactions by remember(configId) { mutableStateOf(emptyMap<String, CommunitySocialApi.CommentLike>()) }
    var selectedId by remember(configId) { mutableStateOf(highlightedCommentId) }
    var missingSelection by remember(configId) { mutableStateOf(false) }
    var loaded by remember(configId) { mutableStateOf(false) }
    var hasMore by remember(configId) { mutableStateOf(false) }
    var signedIn by remember(configId) { mutableStateOf(false) }
    var ownAvatar by remember(configId) { mutableStateOf<String?>(null) }
    var popular by rememberSaveable(configId) { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var draft by rememberSaveable(configId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var replyTo by remember(configId) { mutableStateOf<ReplyTarget?>(null) }
    var delete by remember(configId) { mutableStateOf<ReplyTarget?>(null) }
    var moderate by remember(configId) { mutableStateOf<ReplyTarget?>(null) }

    fun load(focusId: String? = highlightedCommentId, orderByLikes: Boolean = popular) {
        val readAvatar = !loaded
        request.run({
            val page = CommunitySocialApi.threads(context, configId, popular = orderByLikes)
            val root = focusId?.let { id ->
                page.firstOrNull { it.id == id } ?: CommunitySocialApi.threads(context, configId, focusId = id).firstOrNull()
            }
            val replies = if (root != null && focusId != root.id) {
                val rows = CommunitySocialApi.replies(context, configId, root.id)
                val focus = focusId.takeUnless { id -> rows.any { it.id == id } }
                    ?.let { CommunitySocialApi.replies(context, configId, root.id, focusId = it).firstOrNull() }
                ReplyPage(rows, rows.size == CommunityApi.PAGE_SIZE, focus)
            } else null
            val account = CommunityAccount.get(context)
            val authenticated = account.identity != null
            ThreadSnapshot(page, root, replies, authenticated,
                if (authenticated && readAvatar) runCatching { account.profile().avatarKey }.getOrNull() else null)
        }) { result ->
            threads = result.page
            extraRoot = result.root?.takeUnless { root -> result.page.any { it.id == root.id } }
            hasMore = result.page.size == CommunityApi.PAGE_SIZE
            popular = orderByLikes
            // A sort refresh replaces roots, but leaves expanded reply pages in place.
            reactions = reactions - result.page.map { it.id }.toSet()
            selectedId = focusId
            missingSelection = focusId != null && result.root == null
            val root = result.root
            if (root != null && result.replies != null) {
                expanded = expanded + root.id
                replyPages = replyPages + (root.id to result.replies)
                missingSelection = result.replies.focused == null && result.replies.rows.none { it.id == focusId }
            }
            signedIn = result.signedIn
            if (readAvatar) ownAvatar = result.avatarKey
            loaded = true
        }
    }

    fun showReplyTo(root: CommunitySocialApi.Comment, comment: CommunitySocialApi.Comment) {
        if (!signedIn) onSignIn()
        else {
            replyTo = ReplyTarget(root.id, comment)
            composerFocus.requestFocus()
        }
    }

    fun loadReplies(rootId: String, next: Boolean = false) {
        val existing = replyPages[rootId]
        val after = existing?.rows?.lastOrNull().takeIf { next }
        request.run({ CommunitySocialApi.replies(context, configId, rootId, after) }) { page ->
            val rows = if (after == null) page else (existing?.rows.orEmpty() + page).distinctBy { it.id }
            val focused = existing?.focused?.takeUnless { target -> rows.any { it.id == target.id } }
            replyPages = replyPages + (rootId to ReplyPage(rows, page.size == CommunityApi.PAGE_SIZE, focused))
            expanded = expanded + rootId
        }
    }

    LaunchedEffect(configId, highlightedCommentId) { load() }
    val lines = remember(threads, extraRoot, replyPages, expanded) {
        buildList {
            (listOfNotNull(extraRoot) + threads).forEach { root ->
                add(DiscussionLine(root, root))
                if (root.id in expanded) replyPages[root.id]?.let { page ->
                    val rows = listOfNotNull(page.focused) + page.rows
                    rows.forEachIndexed { index, reply ->
                        add(DiscussionLine(root, reply, page.hasMore && index == rows.lastIndex))
                    }
                }
            }
        }
    }
    val prefixes by rememberProfilePrefixes(remember(lines) { lines.map { it.comment.author.id }.distinct() })
    LaunchedEffect(selectedId, loaded) {
        val target = lines.indexOfFirst { it.comment.id == selectedId }
        if (target >= 0) listState.scrollToItem(target)
    }

    val title = initialCount?.let {
        pluralStringResource(R.plurals.community_social_comment_count, pluralCount(it), it)
    } ?: stringResource(R.string.community_social_comments)
    val recentLabel = stringResource(R.string.community_social_sort_recent)
    val popularLabel = stringResource(R.string.community_social_sort_popular)
    val material = panelBlur(MaterialBlurDefaults::bottomSheet)
    OverlayBottomSheet(
        show = true,
        title = title,
        startAction = {
            IconButton(onClick = closeDiscussion, material = false, backgroundColor = Color.Transparent) {
                Icon(COUIIcons.Close, stringResource(R.string.ui_close), Modifier.size(22.dp))
            }
        },
        endAction = {
            if (threads.any { it.reaction != null }) Box {
                IconButton(
                    onClick = { sortMenu = true }, enabled = !request.busy,
                    material = false, backgroundColor = Color.Transparent,
                ) {
                    Icon(COUIIcons.Sort, stringResource(R.string.community_social_sort), Modifier.size(22.dp))
                }
                OverlayDropdownPopup(
                    entry = DropdownEntry(listOf(
                        DropdownItem(text = recentLabel, onClick = {
                            sortMenu = false
                            if (popular) load(focusId = null, orderByLikes = false)
                        }),
                        DropdownItem(text = popularLabel, onClick = {
                            sortMenu = false
                            if (!popular) load(focusId = null, orderByLikes = true)
                        }),
                    )),
                    show = sortMenu, onDismiss = { sortMenu = false }, onDismissFinished = {},
                    maxHeight = null, dropdownColors = DropdownDefaults.dropdownColors(),
                    renderInRootScaffold = false,
                )
            }
        },
        onDismissRequest = closeDiscussion,
        backgroundModifier = material?.backgroundModifier ?: Modifier,
        backgroundColor = material?.backgroundColor ?: COUITheme.colorScheme.surface,
        materialStroke = material != null,
        showDragHandle = true,
        enablePullUp = false,
        renderInRootScaffold = false,
    ) {
        // The COUI sheet already moves above the keyboard and measures its remaining height.
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.64f).navigationBarsPadding()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                items(lines, key = { it.comment.id }) { line ->
                    val root = line.root
                    val comment = line.comment
                    val nested = root.id != comment.id
                    val visibleReaction = reactions[comment.id] ?: comment.reaction
                    Column(Modifier.padding(start = if (nested) 42.dp else 0.dp)) {
                        CommentRow(
                            comment = comment,
                            prefix = prefixes[comment.author.id],
                            highlighted = comment.id == selectedId,
                            nested = nested,
                            enabled = !request.busy,
                            reaction = visibleReaction,
                            onOpenProfile = onOpenProfile,
                            onReply = { showReplyTo(root, comment) },
                            onDelete = { delete = ReplyTarget(root.id, comment) },
                            onModerate = if (canModerate && !comment.canDelete) {
                                { moderate = ReplyTarget(root.id, comment) }
                            } else null,
                            onLike = {
                                if (visibleReaction != null) {
                                    if (!signedIn) onSignIn()
                                    else request.run({
                                        CommunitySocialApi.setCommentLike(context, configId, comment.id, !visibleReaction.selected)
                                    }) { updated -> reactions = reactions + (comment.id to updated) }
                                }
                            },
                        )
                        if (!nested && root.replyCount > 0) {
                            val open = root.id in expanded
                            ReplyDisclosure(root.replyCount, open, !request.busy) {
                                if (open) expanded = expanded - root.id
                                else if (root.id in replyPages) expanded = expanded + root.id
                                else loadReplies(root.id)
                            }
                        }
                        if (line.moreReplies) CouiAction(
                            stringResource(R.string.community_more), false,
                            { loadReplies(root.id, next = true) }, enabled = !request.busy,
                        )
                    }
                }
                if (missingSelection) item("missing") { CommentStatus(R.string.community_social_comment_missing) }
                if (loaded && lines.isEmpty()) item("empty") { CommentStatus(R.string.community_social_no_comments) }
                request.error?.let { error -> item("error") {
                    if (error != R.string.community_social_sign_in) CommentStatus(error)
                    when {
                        error.isSignInError() -> CouiAction(stringResource(R.string.community_social_sign_in), false, onSignIn)
                        !loaded && error != R.string.community_social_unavailable ->
                            CouiAction(stringResource(R.string.community_social_retry), false, { load() })
                    }
                } }
                if (request.busy) item("loading") { CommunityLoading() }
                if (hasMore) item("more") {
                    CouiAction(
                        text = stringResource(R.string.community_more), primary = false, enabled = !request.busy,
                        onClick = {
                            request.run({ CommunitySocialApi.threads(context, configId, after = threads.last(), popular = popular) }) { page ->
                                threads = (threads + page).distinctBy { it.id }
                                if (threads.any { it.id == extraRoot?.id }) extraRoot = null
                                hasMore = page.size == CommunityApi.PAGE_SIZE
                            }
                        },
                    )
                }
            }
            if (loaded) {
                HorizontalDivider()
                if (signedIn) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        replyTo?.let { target ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(R.string.community_social_reply_to, target.comment.author.nickname),
                                    modifier = Modifier.weight(1f), color = COUITheme.colorScheme.labelSecondary,
                                    style = COUITheme.textStyles.bodyS,
                                )
                                IconButton(onClick = { replyTo = null }, enabled = !request.busy,
                                    material = false, backgroundColor = Color.Transparent) {
                                    Icon(COUIIcons.Close, stringResource(R.string.community_social_reply_cancel), Modifier.size(18.dp))
                                }
                            }
                        }
                        CommentComposer(
                            draft = draft,
                            onDraft = { draft = it },
                            avatarKey = ownAvatar,
                            enabled = !request.busy,
                            modifier = Modifier.focusRequester(composerFocus),
                            onSend = {
                                val content = draft.text.trim()
                                val target = replyTo
                                focusManager.clearFocus()
                                request.run({ CommunitySocialApi.addComment(context, configId, target?.comment?.id, content) }) { id ->
                                    draft = TextFieldValue()
                                    replyTo = null
                                    onCountChange(1L)
                                    load(id)
                                }
                            },
                        )
                    }
                } else CouiAction(stringResource(R.string.community_social_sign_in), false, onSignIn,
                    modifier = Modifier.fillMaxWidth().padding(8.dp))
            }
        }
        moderate?.let { target ->
            CommunityModerationSheet(
                configId = configId, commentId = target.comment.id,
                onDismiss = { moderate = null },
                onRemoved = {
                    moderate = null
                    if (replyTo?.comment?.id == target.comment.id) replyTo = null
                    replyPages = replyPages - target.rootId
                    expanded = expanded - target.rootId
                    onCountChange(-1L)
                    load()
                },
            )
        }
        delete?.let { target ->
            CommunityConfirm(
                R.string.community_social_comment_remove,
                stringResource(R.string.community_social_comment_remove_hint),
                R.string.community_remove_action,
                dismiss = { delete = null },
                confirm = {
                    delete = null
                    request.run({ CommunitySocialApi.removeComment(context, target.comment.id) }) {
                        if (replyTo?.comment?.id == target.comment.id) replyTo = null
                        replyPages = replyPages - target.rootId
                        expanded = expanded - target.rootId
                        onCountChange(-1L)
                        load()
                    }
                },
            )
        }
    }
}

private data class DiscussionLine(
    val root: CommunitySocialApi.Comment,
    val comment: CommunitySocialApi.Comment,
    val moreReplies: Boolean = false,
)

private data class ThreadSnapshot(
    val page: List<CommunitySocialApi.Comment>,
    val root: CommunitySocialApi.Comment?,
    val replies: ReplyPage?,
    val signedIn: Boolean,
    val avatarKey: String?,
)

@Composable
private fun CommentComposer(
    draft: TextFieldValue,
    onDraft: (TextFieldValue) -> Unit,
    avatarKey: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val match = currentMention(draft)
    val prefix = match?.groupValues?.get(1)?.lowercase()
    var candidates by remember(prefix) { mutableStateOf(emptyList<CommunitySocialApi.Author>()) }
    LaunchedEffect(prefix) {
        candidates = emptyList()
        if (prefix == null) return@LaunchedEffect
        if (prefix.isNotEmpty()) delay(220)
        candidates = try {
            withContext(Dispatchers.IO) { CommunitySocialApi.commentMentions(context, prefix) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (match != null && candidates.isNotEmpty()) Card(
            modifier = Modifier.fillMaxWidth().heightIn(max = 112.dp).verticalScroll(rememberScrollState()),
            insideMargin = PaddingValues(0.dp),
        ) {
            CardListGroup {
                for (author in candidates) {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.community_social_mention, author.nickname),
                            startAction = { CommunityAuthorAvatar(author.avatarKey, Modifier.size(26.dp)) },
                            enabled = enabled,
                            onClick = {
                                val end = MENTION_TAIL.matchAt(draft.text, draft.selection.end)
                                    ?.range?.last?.plus(1) ?: draft.selection.end
                                val selected = "@${author.nickname} "
                                val text = draft.text.replaceRange(match.range.first, end, selected)
                                if (text.length <= CommunitySocialApi.COMMENT_LIMIT) {
                                    onDraft(TextFieldValue(text, TextRange(match.range.first + selected.length)))
                                }
                            },
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CommunityAuthorAvatar(avatarKey, Modifier.size(28.dp))
            TextField(
                value = draft,
                onValueChange = { if (it.text.length <= CommunitySocialApi.COMMENT_LIMIT) onDraft(it) },
                label = stringResource(R.string.community_comment_input),
                modifier = modifier.weight(1f),
                backgroundMode = TextFieldMode.Rectangle,
                insideMargin = DpSize(10.dp, 7.dp),
                textStyle = COUITheme.textStyles.bodyM,
                cornerRadius = 18.dp,
                singleLine = false,
                maxLines = 3,
                enabled = enabled,
            )
            IconButton(
                onClick = onSend, minWidth = 42.dp, minHeight = 42.dp, enabled = enabled && draft.text.isNotBlank(),
                material = false, backgroundColor = Color.Transparent,
            ) {
                Icon(COUIIcons.Send, stringResource(R.string.community_social_send), Modifier.size(20.dp),
                    tint = if (enabled && draft.text.isNotBlank()) COUITheme.colorScheme.labelTheme
                    else COUITheme.colorScheme.labelSecondary)
            }
        }
    }
}

@Composable
private fun CommentRow(
    comment: CommunitySocialApi.Comment,
    prefix: CommunitySocialApi.ProfilePrefix?,
    highlighted: Boolean,
    nested: Boolean,
    enabled: Boolean,
    reaction: CommunitySocialApi.CommentLike?,
    onOpenProfile: (String) -> Unit,
    onReply: () -> Unit,
    onDelete: () -> Unit,
    onModerate: (() -> Unit)?,
    onLike: () -> Unit,
) {
    var menu by remember(comment.id) { mutableStateOf(false) }
    val replyLabel = stringResource(R.string.community_social_reply)
    val deleteLabel = stringResource(R.string.community_social_comment_remove)
    val moderateLabel = stringResource(R.string.community_social_moderate)
    val highlight = COUITheme.colorScheme.labelPrimary.copy(alpha = 0.075f)
    val press = remember(highlight) { COUIIndication(pressColor = highlight) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(
                interactionSource = null,
                indication = press,
                enabled = enabled && comment.body != null,
                onClickLabel = replyLabel,
                onClick = onReply,
                onLongClick = { menu = true },
            ).padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val handle = "@" + comment.author.nickname
            CommunityAuthorAvatar(
                comment.author.avatarKey,
                Modifier.size(if (nested) 26.dp else 36.dp).clip(CircleShape)
                    .clickable(onClickLabel = handle) { onOpenProfile(comment.author.id) },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(handle,
                        color = if (highlighted) COUITheme.colorScheme.labelTheme else COUITheme.colorScheme.labelSecondary,
                        style = COUITheme.textStyles.bodyM,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    prefix?.let { ProfilePrefixTag(it, Modifier.widthIn(max = 96.dp)) }
                    comment.replyTo?.let { replyTo ->
                        val parent = comment.replyToId
                        Icon(COUIIcons.ChevronForward, null, Modifier.size(13.dp),
                            tint = COUITheme.colorScheme.labelSecondary)
                        Text(
                            text = "@" + replyTo, color = COUITheme.colorScheme.labelSecondary,
                            style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).then(
                                if (parent == null) Modifier else Modifier.clickable { onOpenProfile(parent) },
                            ),
                        )
                    }
                }
                val body = comment.body
                if (body == null) CommentStatus(R.string.community_social_comment_removed)
                else {
                    val latestOpenProfile by rememberUpdatedState(onOpenProfile)
                    val mentionColor = COUITheme.colorScheme.labelTheme
                    val content = remember(body, comment.mentions, mentionColor) {
                        buildAnnotatedString {
                            var start = 0
                            for (match in POSTED_MENTION.findAll(body)) {
                                val id = comment.mentions[match.groupValues[1].lowercase()] ?: continue
                                append(body.substring(start, match.range.first))
                                withLink(LinkAnnotation.Clickable(
                                    tag = id,
                                    styles = TextLinkStyles(style = SpanStyle(
                                        color = mentionColor,
                                        textDecoration = TextDecoration.Underline,
                                    )),
                                    linkInteractionListener = { latestOpenProfile(id) },
                                )) { append(match.value) }
                                start = match.range.last + 1
                            }
                            append(body.substring(start))
                        }
                    }
                    Text(content, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(rememberCommentTime(comment.createdAt), style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary)
                    if (body != null && reaction != null) {
                        val label = stringResource(if (reaction.selected) R.string.community_unlike else R.string.community_like)
                        val tint = if (reaction.selected) COUITheme.colorScheme.labelTheme else COUITheme.colorScheme.labelSecondary
                        IconButton(
                            onClick = onLike, enabled = enabled, minWidth = 48.dp, minHeight = 32.dp,
                            material = false, backgroundColor = Color.Transparent,
                            modifier = Modifier.semantics { contentDescription = "$label, ${reaction.count}" },
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (reaction.selected) COUIIcons.CommunityHeartFill else COUIIcons.CommunityHeart,
                                    null, Modifier.size(19.dp), tint = tint)
                                Text(reaction.count.toString(), color = tint, style = COUITheme.textStyles.bodyS)
                            }
                        }
                    }
                }
            }
        }
        if (menu && comment.body != null) {
            OverlayDropdownPopup(
                entry = DropdownEntry(buildList {
                    add(DropdownItem(text = replyLabel, onClick = { menu = false; onReply() }))
                    if (comment.canDelete) add(DropdownItem(
                        text = deleteLabel, onClick = { menu = false; onDelete() },
                    ))
                    if (onModerate != null) add(DropdownItem(
                        text = moderateLabel, onClick = { menu = false; onModerate() },
                    ))
                }),
                show = menu,
                onDismiss = { menu = false },
                onDismissFinished = {},
                maxHeight = null,
                dropdownColors = DropdownDefaults.dropdownColors(),
                renderInRootScaffold = false,
            )
        }
    }
}

@Composable
private fun ReplyDisclosure(count: Long, open: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = COUITheme.colorScheme.labelSecondary
    val label = if (open) stringResource(R.string.community_social_hide_replies)
        else pluralStringResource(R.plurals.community_social_view_replies, pluralCount(count), count)
    Row(
        Modifier.padding(start = 52.dp, bottom = 4.dp).clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(modifier = Modifier.width(20.dp))
        Text(label, color = ink, style = COUITheme.textStyles.bodyS)
        Icon(if (open) COUIIcons.ExpandLess else COUIIcons.ExpandMore, null, Modifier.size(16.dp), tint = ink)
    }
}

private fun pluralCount(value: Long) = value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

@Composable
private fun rememberCommentTime(timestamp: String): String {
    val fallback = rememberSocialDate(timestamp)
    return remember(timestamp, fallback) {
        try {
            val time = OffsetDateTime.parse(timestamp).toInstant().toEpochMilli()
            android.text.format.DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(),
                android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        } catch (_: java.time.format.DateTimeParseException) {
            fallback
        }
    }
}

@Composable
private fun CommentStatus(label: Int) {
    Text(
        text = stringResource(label),
        color = COUITheme.colorScheme.labelSecondary,
        style = COUITheme.textStyles.bodyM,
    )
}

private val DRAFT_MENTION = Regex("(?<![A-Za-z0-9_@])@([A-Za-z0-9_]{0,24})\\z")
private val POSTED_MENTION = Regex("(?<![A-Za-z0-9_@])@([A-Za-z0-9_]{3,24})(?![A-Za-z0-9_])")
private val MENTION_TAIL = Regex("[A-Za-z0-9_]+")

private fun currentMention(draft: TextFieldValue): MatchResult? =
    if (draft.selection.collapsed) DRAFT_MENTION.find(draft.text.substring(0, draft.selection.end)) else null
