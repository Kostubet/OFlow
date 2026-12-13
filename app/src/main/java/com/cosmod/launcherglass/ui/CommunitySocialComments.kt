package com.cosmod.launcherglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunitySocialApi
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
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
internal fun CommunityComments(
    configId: String,
    onOpenProfile: (String) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    highlightedCommentId: String? = null,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest(configId)
    val focusManager = LocalFocusManager.current
    val composerFocus = remember(configId) { FocusRequester() }
    var threads by remember(configId) { mutableStateOf(emptyList<CommunitySocialApi.Comment>()) }
    var extraRoot by remember(configId) { mutableStateOf<CommunitySocialApi.Comment?>(null) }
    var replyPages by remember(configId) { mutableStateOf(emptyMap<String, ReplyPage>()) }
    var expanded by remember(configId) { mutableStateOf(emptySet<String>()) }
    var selectedId by remember(configId) { mutableStateOf(highlightedCommentId) }
    var missingSelection by remember(configId) { mutableStateOf(false) }
    var loaded by remember(configId) { mutableStateOf(false) }
    var hasMore by remember(configId) { mutableStateOf(false) }
    var signedIn by remember(configId) { mutableStateOf(false) }
    var draft by rememberSaveable(configId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var replyTo by remember(configId) { mutableStateOf<ReplyTarget?>(null) }
    var delete by remember(configId) { mutableStateOf<ReplyTarget?>(null) }

    fun load(focusId: String? = highlightedCommentId) {
        request.run({
            val page = CommunitySocialApi.threads(context, configId)
            val root = focusId?.let { id ->
                page.firstOrNull { it.id == id } ?: CommunitySocialApi.threads(context, configId, focusId = id).firstOrNull()
            }
            val replies = if (root != null && focusId != root.id) {
                val rows = CommunitySocialApi.replies(context, configId, root.id)
                val focus = focusId?.takeUnless { id -> rows.any { it.id == id } }
                    ?.let { CommunitySocialApi.replies(context, configId, root.id, focusId = it).firstOrNull() }
                ReplyPage(rows, rows.size == CommunityApi.PAGE_SIZE, focus)
            } else null
            ThreadSnapshot(page, root, replies, CommunityAccount.get(context).identity != null)
        }) { result ->
            threads = result.page
            extraRoot = result.root?.takeUnless { root -> result.page.any { it.id == root.id } }
            hasMore = result.page.size == CommunityApi.PAGE_SIZE
            selectedId = focusId
            missingSelection = focusId != null && result.root == null
            val root = result.root
            if (root != null && result.replies != null) {
                expanded = expanded + root.id
                replyPages = replyPages + (root.id to result.replies)
                missingSelection = result.replies.focused == null && result.replies.rows.none { it.id == focusId }
            }
            signedIn = result.signedIn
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
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SocialHeading(R.string.community_social_comments)
        if (loaded && signedIn) Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                replyTo?.let { target ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.community_social_reply_to, target.comment.author.nickname),
                            modifier = Modifier.weight(1f),
                            color = COUITheme.colorScheme.labelSecondary,
                            style = COUITheme.textStyles.bodyM,
                        )
                        IconButton(
                            onClick = { replyTo = null }, enabled = !request.busy,
                            material = false, backgroundColor = Color.Transparent,
                        ) {
                            Icon(COUIIcons.Close, stringResource(R.string.community_social_reply_cancel), Modifier.size(18.dp))
                        }
                    }
                }
                CommentComposer(
                    draft = draft,
                    onDraft = { draft = it },
                    enabled = !request.busy,
                    modifier = Modifier.focusRequester(composerFocus),
                    onSend = {
                        val content = draft.text.trim()
                        val target = replyTo
                        focusManager.clearFocus()
                        request.run({ CommunitySocialApi.addComment(context, configId, target?.comment?.id, content) }) { id ->
                            draft = TextFieldValue()
                            replyTo = null
                            load(id)
                        }
                    },
                )
            }
        } else if (loaded) {
            CouiAction(stringResource(R.string.community_social_sign_in), false, onSignIn)
        }

        request.error?.let { error ->
            if (error != R.string.community_social_sign_in) CommentStatus(error)
            when {
                error.isSignInError() -> CouiAction(stringResource(R.string.community_social_sign_in), false, onSignIn)
                !loaded && error != R.string.community_social_unavailable ->
                    CouiAction(stringResource(R.string.community_social_retry), false, { load() })
            }
        }
        if (missingSelection) CommentStatus(R.string.community_social_comment_missing)
        if (loaded && threads.isEmpty() && extraRoot == null) CommentStatus(R.string.community_social_no_comments)

        (listOfNotNull(extraRoot) + threads).forEach { root ->
            key(root.id) {
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Column {
                        CommentRow(
                            root, root.id == selectedId, !request.busy, onOpenProfile,
                            onReply = { showReplyTo(root, root) }, onDelete = { delete = ReplyTarget(root.id, root) },
                        )
                        val open = root.id in expanded
                        if (root.replyCount > 0) {
                            val label = if (open) stringResource(R.string.community_social_hide_replies)
                                else stringResource(R.string.community_social_show_replies, root.replyCount)
                            io.github.suqi8.coui.kmp.basic.TextButton(
                                text = label,
                                onClick = {
                                    if (open) expanded = expanded - root.id
                                    else if (root.id in replyPages) expanded = expanded + root.id
                                    else loadReplies(root.id)
                                },
                                enabled = !request.busy,
                                modifier = Modifier.align(Alignment.Start).padding(start = 38.dp),
                            )
                        }
                        if (open) replyPages[root.id]?.let { page ->
                            Column(Modifier.padding(start = 26.dp)) {
                                (listOfNotNull(page.focused) + page.rows).forEach { reply ->
                                    key(reply.id) {
                                        CommentRow(
                                            reply, reply.id == selectedId, !request.busy, onOpenProfile,
                                            onReply = { showReplyTo(root, reply) },
                                            onDelete = { delete = ReplyTarget(root.id, reply) },
                                        )
                                    }
                                }
                                if (page.hasMore) CouiAction(
                                    stringResource(R.string.community_more), false,
                                    { loadReplies(root.id, next = true) }, enabled = !request.busy,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (request.busy) CommunityLoading()
        if (hasMore) CouiAction(
            text = stringResource(R.string.community_more), primary = false, enabled = !request.busy,
            onClick = {
                request.run({ CommunitySocialApi.threads(context, configId, after = threads.last()) }) { page ->
                    threads = (threads + page).distinctBy { it.id }
                    if (threads.any { it.id == extraRoot?.id }) extraRoot = null
                    hasMore = page.size == CommunityApi.PAGE_SIZE
                }
            },
        )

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
                        load()
                    }
                },
            )
        }
    }
}

private data class ThreadSnapshot(
    val page: List<CommunitySocialApi.Comment>,
    val root: CommunitySocialApi.Comment?,
    val replies: ReplyPage?,
    val signedIn: Boolean,
)

@Composable
private fun CommentComposer(
    draft: TextFieldValue,
    onDraft: (TextFieldValue) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val match = currentMention(draft)
    var candidates by remember { mutableStateOf(emptyList<CommunitySocialApi.Author>()) }
    val prefix = match?.groupValues?.get(1)
    LaunchedEffect(prefix) {
        candidates = emptyList()
        if (prefix == null) return@LaunchedEffect
        delay(300)
        candidates = try {
            withContext(Dispatchers.IO) { CommunitySocialApi.mentionProfiles(context, prefix) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextField(
                value = draft,
                onValueChange = { if (it.text.length <= CommunitySocialApi.COMMENT_LIMIT) onDraft(it) },
                label = stringResource(R.string.community_social_comment),
                modifier = modifier.weight(1f),
                backgroundMode = TextFieldMode.Rectangle,
                cornerRadius = 16.dp,
                singleLine = false,
                maxLines = 4,
                enabled = enabled,
            )
            IconButton(
                onClick = onSend, enabled = enabled && draft.text.isNotBlank(),
                material = false, backgroundColor = Color.Transparent,
            ) {
                Icon(COUIIcons.Send, stringResource(R.string.community_social_send), Modifier.size(22.dp),
                    tint = if (enabled && draft.text.isNotBlank()) COUITheme.colorScheme.labelTheme
                    else COUITheme.colorScheme.labelSecondary)
            }
        }
        if (match != null && candidates.isNotEmpty()) Card(
            modifier = Modifier.fillMaxWidth(),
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
    }
}

@Composable
private fun CommentRow(
    comment: CommunitySocialApi.Comment,
    highlighted: Boolean,
    enabled: Boolean,
    onOpenProfile: (String) -> Unit,
    onReply: () -> Unit,
    onDelete: () -> Unit,
) {
    val focus = remember { BringIntoViewRequester() }
    var menu by remember(comment.id) { mutableStateOf(false) }
    val replyLabel = stringResource(R.string.community_social_reply)
    val deleteLabel = stringResource(R.string.community_social_comment_remove)
    LaunchedEffect(highlighted) {
        if (highlighted) {
            withFrameNanos { }
            focus.bringIntoView()
        }
    }
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(focus)) {
        Row(
            modifier = Modifier.fillMaxWidth().combinedClickable(
                enabled = enabled && comment.body != null,
                onClickLabel = replyLabel,
                onClick = onReply,
                onLongClick = { menu = true },
            ).padding(horizontal = 4.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val handle = "@" + comment.author.nickname
            CommunityAuthorAvatar(
                comment.author.avatarKey,
                Modifier.size(32.dp).clip(CircleShape).clickable(onClickLabel = handle) { onOpenProfile(comment.author.id) },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(handle, color = if (highlighted) COUITheme.colorScheme.labelTheme else COUITheme.colorScheme.labelPrimary,
                        style = COUITheme.textStyles.bodyM,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(rememberSocialDate(comment.createdAt), color = COUITheme.colorScheme.labelSecondary,
                        style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val replyTo = comment.replyTo
                if (replyTo != null) {
                    val parent = comment.replyToId
                    Text(
                        text = stringResource(R.string.community_social_reply_to, replyTo),
                        color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyS,
                        modifier = if (parent == null) Modifier else Modifier.clickable { onOpenProfile(parent) },
                    )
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
                    Text(content, style = COUITheme.textStyles.bodyM)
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
private fun CommentStatus(label: Int) {
    Text(
        text = stringResource(label),
        color = COUITheme.colorScheme.labelSecondary,
        style = COUITheme.textStyles.bodyM,
    )
}

private val DRAFT_MENTION = Regex("(?<![A-Za-z0-9_@])@([A-Za-z0-9_]{1,24})\\z")
private val POSTED_MENTION = Regex("(?<![A-Za-z0-9_@])@([A-Za-z0-9_]{3,24})(?![A-Za-z0-9_])")
private val MENTION_TAIL = Regex("[A-Za-z0-9_]+")

private fun currentMention(draft: TextFieldValue): MatchResult? =
    if (draft.selection.collapsed) DRAFT_MENTION.find(draft.text.substring(0, draft.selection.end)) else null
