package com.cosmod.launcherglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunityNotifications
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.couiPageScroll
import com.kostubet.cpi.design.isWideWindow
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityProfileScreen(
    authorId: String,
    onBack: () -> Unit,
    onOpenConfig: (String) -> Unit,
    onSignIn: () -> Unit,
    onConnections: (String, Boolean) -> Unit,
    onEdit: () -> Unit,
    revision: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest(authorId)
    var profile by remember(authorId) { mutableStateOf<CommunitySocialApi.Profile?>(null) }
    var publications by remember(authorId) { mutableStateOf(emptyList<CommunitySocialApi.Publication>()) }
    var hasMore by remember(authorId) { mutableStateOf(false) }
    var loaded by remember(authorId) { mutableStateOf(false) }
    val load = {
        request.run({
            val author = CommunitySocialApi.profile(context, authorId)
            author to (author?.let { CommunitySocialApi.publications(context, it.author.id) } ?: emptyList())
        }) { (author, page) ->
            profile = author
            publications = page
            hasMore = page.size == CommunityApi.PAGE_SIZE
            loaded = true
        }
    }

    LaunchedEffect(authorId, revision) { load() }
    CouiPageScaffold(
        title = stringResource(R.string.community_social_profile),
        modifier = modifier,
        onBack = onBack,
        topBarGlowEnabled = false,
        wide = isWideWindow(),
    ) { pageScope ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().couiPageScroll(pageScope),
            contentPadding = pageScope.contentPadding,
        ) {
            val current = profile
            if (current != null) {
                item(key = "public-profile") {
                    SocialCard {
                        CardListGroup {
                            item {
                                BasicComponent(
                                    title = "@${current.author.nickname}",
                                    summary = stringResource(R.string.community_social_post_count, current.configCount),
                                    startAction = { CommunityAuthorAvatar(current.author.avatarKey, Modifier.size(52.dp)) },
                                )
                            }
                            item {
                                ArrowPreference(stringResource(R.string.community_social_following, current.followingCount),
                                    onClick = { onConnections(current.author.id, true) })
                            }
                            item {
                                ArrowPreference(stringResource(R.string.community_social_followers, current.followers),
                                    onClick = { onConnections(current.author.id, false) })
                            }
                            current.receivedLikes?.let { likes ->
                                item {
                                    BasicComponent(
                                        title = stringResource(R.string.community_social_received_likes, likes),
                                        startAction = { Icon(COUIIcons.CommunityHeart, null, Modifier.size(22.dp)) },
                                    )
                                }
                            }
                        }
                        if (current.isSelf) {
                            CouiAction(
                                text = stringResource(R.string.community_social_edit_profile),
                                primary = false, onClick = onEdit,
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            )
                        } else {
                            val label = when {
                                current.following -> R.string.community_social_unfollow
                                current.followedBy -> R.string.community_social_follow_back
                                else -> R.string.community_social_follow
                            }
                            CouiAction(
                                text = stringResource(label),
                                primary = !current.following,
                                onClick = {
                                    request.run({
                                        CommunitySocialApi.follow(context, current.author.id, !current.following)
                                    }) { profile = it }
                                },
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                enabled = !request.busy,
                            )
                        }
                    }
                }
                item(key = "publications-heading") { SocialHeading(R.string.community_social_publications, Modifier.padding(horizontal = 16.dp)) }
                if (publications.isEmpty()) {
                    item(key = "publications-empty") { SocialMessage(R.string.community_social_no_publications) }
                }
                items(publications, key = { it.id }) { entry ->
                    SocialCard {
                        ArrowPreference(
                            title = entry.title,
                            summary = listOfNotNull(
                                stringResource(R.string.community_pinned).takeIf { entry.pinned },
                                entry.description.takeIf(String::isNotBlank),
                            ).joinToString("\n").takeIf(String::isNotEmpty),
                            onClick = { onOpenConfig(entry.id) },
                        )
                    }
                }
                if (hasMore) item(key = "publications-more") {
                    SocialButton(R.string.community_more, !request.busy) {
                        request.run({
                            CommunitySocialApi.publications(context, current.author.id, publications.last())
                        }) { next ->
                            publications = (publications + next).distinctBy { it.id }
                            hasMore = next.size == CommunityApi.PAGE_SIZE
                        }
                    }
                }
            } else if (loaded) {
                item(key = "profile-missing") { SocialMessage(R.string.community_social_profile_missing) }
            }
            if (request.busy) item(key = "profile-loading") { CommunityLoading() }
            request.error?.let { error ->
                item(key = "profile-error") {
                    if (error != R.string.community_social_sign_in) SocialMessage(error)
                    when {
                        error.isSignInError() -> SocialButton(R.string.community_social_sign_in, onClick = onSignIn)
                        !loaded && error != R.string.community_social_unavailable ->
                            SocialButton(R.string.community_social_retry, onClick = load)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CommunityConnectionsScreen(
    profileId: String,
    outgoing: Boolean,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest(profileId)
    var people by remember(profileId, outgoing) { mutableStateOf(emptyList<CommunitySocialApi.Author>()) }
    var hasMore by remember(profileId, outgoing) { mutableStateOf(false) }
    var loaded by remember(profileId, outgoing) { mutableStateOf(false) }

    fun load(after: CommunitySocialApi.Author? = null) {
        request.run({ CommunitySocialApi.connections(context, profileId, outgoing, after) }) { page ->
            people = if (after == null) page else (people + page).distinctBy { it.id }
            hasMore = page.size == CommunityApi.PAGE_SIZE
            loaded = true
        }
    }

    LaunchedEffect(profileId, outgoing) { load() }
    CouiPageScaffold(
        title = stringResource(if (outgoing) R.string.community_social_following_title else R.string.community_social_followers_title),
        onBack = onBack, topBarGlowEnabled = false, wide = isWideWindow(),
    ) { pageScope ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().couiPageScroll(pageScope),
            contentPadding = pageScope.contentPadding,
        ) {
            items(people, key = { it.id }) { person ->
                SocialCard {
                    ArrowPreference(
                        title = stringResource(R.string.community_handle, person.nickname),
                        startAction = { CommunityAuthorAvatar(person.avatarKey) },
                        onClick = { onOpenProfile(person.id) },
                    )
                }
            }
            if (loaded && people.isEmpty()) item {
                SocialMessage(if (outgoing) R.string.community_social_no_following else R.string.community_social_no_followers)
            }
            if (request.busy) item { CommunityLoading() }
            request.error?.let { error ->
                item {
                    SocialMessage(error)
                    SocialButton(R.string.community_social_retry, onClick = { load(people.lastOrNull()) })
                }
            }
            if (hasMore && request.error == null) item {
                SocialButton(R.string.community_more, !request.busy) { load(people.last()) }
            }
        }
    }
}

@Composable
internal fun CommunityNotificationsScreen(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenConfig: (String, String?) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    onUnreadChanged: (Int) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest()
    var notices by remember { mutableStateOf(emptyList<CommunitySocialApi.Notice>()) }
    var hasMore by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var unread by remember { mutableStateOf(0) }
    val updateUnread: (Int) -> Unit = {
        unread = it
        if (it == 0) CommunityNotifications.dismiss(context)
        onUnreadChanged(it)
    }
    val load = {
        request.run({
            CommunitySocialApi.notifications(context) to CommunitySocialApi.unreadCount(context)
        }) { (page, count) ->
            loaded = true
            notices = page
            hasMore = page.size == CommunityApi.PAGE_SIZE
            updateUnread(count)
        }
    }
    val markRead: (String?, () -> Unit) -> Unit = { id, onRead ->
        request.run({ CommunitySocialApi.readNotifications(context, id) }) {
            val readAt = OffsetDateTime.now().toString()
            notices = notices.map { notice ->
                if (notice.readAt == null && (id == null || notice.id == id)) notice.copy(readAt = readAt) else notice
            }
            val changed = if (id == null) unread else 1
            updateUnread((unread - changed).coerceAtLeast(0))
            onRead()
            request.run({ CommunitySocialApi.unreadCount(context) }, reportFailure = false, onSuccess = updateUnread)
        }
    }

    LaunchedEffect(Unit) { load() }
    CouiPageScaffold(
        title = stringResource(R.string.community_social_notifications),
        modifier = modifier,
        onBack = onBack,
        topBarGlowEnabled = false,
        wide = isWideWindow(),
    ) { pageScope ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().couiPageScroll(pageScope),
            contentPadding = pageScope.contentPadding,
        ) {
            if (unread > 0) item(key = "read-all") {
                SocialButton(R.string.community_social_read_all, !request.busy) { markRead(null) {} }
            }
            if (loaded && notices.isEmpty()) {
                item(key = "notifications-empty") { SocialMessage(R.string.community_social_no_notifications) }
            }
            items(notices, key = { it.id }) { notice ->
                val navigate = {
                    val configId = notice.configId
                    if (configId == null) onOpenProfile(notice.actor.id)
                    else onOpenConfig(configId, notice.commentId)
                }
                SocialCard {
                    ArrowPreference(
                        title = stringResource(communityNoticeTitle(notice.kind), notice.actor.nickname),
                        summary = listOfNotNull(
                            notice.configTitle,
                            rememberSocialDate(notice.createdAt),
                            stringResource(R.string.community_social_unread).takeIf { notice.readAt == null },
                        ).joinToString("\n"),
                        startAction = { CommunityAuthorAvatar(notice.actor.avatarKey, Modifier.size(38.dp)) },
                        enabled = !request.busy,
                        onClick = {
                            if (notice.readAt == null) markRead(notice.id, navigate) else navigate()
                        },
                    )
                }
            }
            if (hasMore) item(key = "notifications-more") {
                SocialButton(R.string.community_more, !request.busy) {
                    request.run({ CommunitySocialApi.notifications(context, notices.last()) }) { page ->
                        notices = (notices + page).distinctBy { it.id }
                        hasMore = page.size == CommunityApi.PAGE_SIZE
                    }
                }
            }
            if (request.busy) item(key = "notifications-loading") { CommunityLoading() }
            request.error?.let { error ->
                item(key = "notifications-error") {
                    if (error == R.string.community_social_sign_in) {
                        SocialButton(error, onClick = onSignIn)
                    } else {
                        SocialMessage(error)
                        if (!loaded && error != R.string.community_social_unavailable) {
                            SocialButton(R.string.community_social_retry, onClick = load)
                        }
                    }
                }
            }
        }
    }
}

internal fun communityNoticeTitle(kind: CommunitySocialApi.NoticeKind): Int = when (kind) {
    CommunitySocialApi.NoticeKind.FOLLOW -> R.string.community_social_notice_follow
    CommunitySocialApi.NoticeKind.COMMENT -> R.string.community_social_notice_comment
    CommunitySocialApi.NoticeKind.REPLY -> R.string.community_social_notice_reply
    CommunitySocialApi.NoticeKind.MENTION -> R.string.community_social_notice_mention
}

@Composable
internal fun rememberSocialRequest(key: String? = null): SocialRequest {
    val scope = rememberCoroutineScope()
    return remember(scope, key) { SocialRequest(scope) }
}

internal class SocialRequest(
    private val scope: CoroutineScope,
) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    fun <T> run(block: () -> T, reportFailure: Boolean = true, onSuccess: (T) -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (reportFailure) error = socialError(failure)
                return@launch
            } finally {
                busy = false
            }
            onSuccess(result)
        }
    }
}

internal fun Int.isSignInError(): Boolean =
    this == R.string.community_social_sign_in || this == R.string.community_social_nickname_required

private fun socialError(error: Exception): Int = when {
    error !is CommunityApi.Failure -> R.string.community_error
    error.code == "PGRST202" -> R.string.community_social_unavailable
    error.code == "sign_in" || error.status == 401 -> R.string.community_social_sign_in
    error.code == "42501" || error.status == 403 -> R.string.community_social_nickname_required
    error.status == 429 -> R.string.community_rate_limited
    error.code == "comment_missing" -> R.string.community_social_comment_missing
    error.status == 404 -> R.string.community_missing_entry
    else -> R.string.community_error
}

@Composable
internal fun rememberSocialDate(createdAt: String): String {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val locale = configuration.locales[0]
    return remember(createdAt, locale) {
        runCatching {
            val date = OffsetDateTime.parse(createdAt).atZoneSameInstant(ZoneId.systemDefault())
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale).format(date)
        }.getOrDefault(createdAt)
    }
}

@Composable
private fun SocialCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(content = { content() })
    }
}

@Composable
internal fun SocialHeading(label: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(label),
        modifier = modifier.padding(bottom = 8.dp),
        color = COUITheme.colorScheme.labelSecondary,
        style = COUITheme.textStyles.bodyM,
    )
}

@Composable
private fun SocialMessage(label: Int) {
    SocialCard {
        CardListGroup {
            item { BasicComponent(title = stringResource(label)) }
        }
    }
}

@Composable
private fun SocialButton(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        CouiAction(stringResource(label), primary = false, onClick = onClick, enabled = enabled,
            modifier = Modifier.fillMaxWidth())
    }
}
