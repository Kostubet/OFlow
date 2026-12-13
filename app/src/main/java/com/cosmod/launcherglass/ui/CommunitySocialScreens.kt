package com.cosmod.launcherglass.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunityNotifications
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.CouiTopBarStyle
import com.kostubet.cpi.design.couiPageScroll
import com.kostubet.cpi.design.isWideWindow
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.FloatingActionButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SegmentButtonDefaults
import io.github.suqi8.coui.kmp.icon.extended.File
import io.github.suqi8.coui.kmp.icon.extended.Pin
import io.github.suqi8.coui.kmp.icon.extended.Settings as SettingsIcon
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
    onManage: (String?) -> Unit,
    revision: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberSocialRequest(authorId)
    val favoriteRequest = rememberSocialRequest(authorId)
    var profile by remember(authorId) { mutableStateOf<CommunitySocialApi.Profile?>(null) }
    var publications by remember(authorId) { mutableStateOf(emptyList<CommunitySocialApi.Publication>()) }
    var favorites by remember(authorId) { mutableStateOf(emptyList<CommunityApi.Entry>()) }
    var hasMorePosts by remember(authorId) { mutableStateOf(false) }
    var hasMoreFavorites by remember(authorId) { mutableStateOf(false) }
    var loaded by remember(authorId) { mutableStateOf(false) }
    var favoritesLoaded by remember(authorId) { mutableStateOf(false) }
    var selected by rememberSaveable(authorId) { mutableIntStateOf(0) }

    fun load() {
        request.run({
            val author = CommunitySocialApi.profile(context, authorId)
            author to (author?.let { CommunitySocialApi.publications(context, it.author.id) } ?: emptyList())
        }) { (author, page) ->
            profile = author
            if (author?.isSelf != true) {
                selected = 0
                favorites = emptyList()
                favoritesLoaded = false
            }
            publications = page
            hasMorePosts = page.size == CommunityApi.PAGE_SIZE
            loaded = true
        }
    }

    fun loadFavorites(next: Boolean = false) {
        val after = favorites.lastOrNull().takeIf { next }
        favoriteRequest.run({
            CommunityAccount.get(context).search("", after, mine = false, favorites = true).entries
        }) { page ->
            favorites = if (after == null) page else (favorites + page).distinctBy { it.id }
            favoritesLoaded = true
            hasMoreFavorites = page.size == CommunityApi.PAGE_SIZE
        }
    }

    LaunchedEffect(authorId, revision) { load() }
    LaunchedEffect(authorId, profile?.isSelf, selected, revision) {
        if (selected == 1 && profile?.isSelf == true) loadFavorites()
    }

    val me = profile?.isSelf == true
    val editLabel = stringResource(R.string.community_social_edit_profile)
    CouiPageScaffold(
        title = stringResource(R.string.community_social_profile),
        modifier = modifier,
        onBack = onBack, topBarStyle = CouiTopBarStyle.Small,
        topBarGlowEnabled = false, topBarBlurOnScroll = true,
        wide = isWideWindow(),
        actions = {
            profile?.takeIf { it.viewerIsDev }?.let { current ->
                IconButton(onClick = { onManage(current.author.id.takeUnless { current.isSelf }) },
                    material = false, backgroundColor = Color.Transparent) {
                    Icon(COUIIcons.SettingsIcon, stringResource(R.string.community_admin_title), Modifier.size(22.dp))
                }
            }
        },
        floatingActionButton = {
            if (me) FloatingActionButton(onClick = onEdit, material = true, minWidth = 48.dp, minHeight = 48.dp) {
                Icon(COUIIcons.CommunityPencil, editLabel, Modifier.size(21.dp))
            }
        },
    ) { pageScope ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().couiPageScroll(pageScope),
            contentPadding = pageScope.contentPadding,
        ) {
            val current = profile
            if (current != null) {
                item(key = "public-profile") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(
                                        text = stringResource(R.string.community_handle, current.author.nickname),
                                        modifier = Modifier.weight(1f, fill = false),
                                        color = COUITheme.colorScheme.labelPrimary,
                                        style = COUITheme.textStyles.bodyL.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    CommunityProfileBadge(current.isDev, current.badgeKind, current.badgeKey)
                                }
                                current.prefix?.let { ProfilePrefixTag(it) }
                            }
                            CommunityAuthorAvatar(current.author.avatarKey, Modifier.size(66.dp))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ProfileStat(current.followingCount, stringResource(R.string.community_social_following_title),
                                Modifier.weight(1f)) { onConnections(current.author.id, true) }
                            ProfileStat(current.followers, stringResource(R.string.community_social_followers_title),
                                Modifier.weight(1f)) { onConnections(current.author.id, false) }
                            current.receivedLikes?.let { likes ->
                                ProfileStat(likes, stringResource(R.string.community_social_likes_title), Modifier.weight(1f))
                            }
                        }
                        current.bio?.takeIf(String::isNotBlank)?.let { description ->
                            Text(description, color = COUITheme.colorScheme.labelPrimary, style = COUITheme.textStyles.bodyM)
                        }
                        if (!current.isSelf) {
                            val label = when {
                                current.following -> R.string.community_social_unfollow
                                current.followedBy -> R.string.community_social_follow_back
                                else -> R.string.community_social_follow
                            }
                            CouiAction(
                                text = stringResource(label), primary = !current.following,
                                onClick = {
                                    request.run({ CommunitySocialApi.follow(context, current.author.id, !current.following) }) {
                                        profile = it
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !request.busy,
                            )
                        }
                    }
                }
                item(key = "publications-heading") {
                    ProfileTabs(hasFavorites = me, selected = selected, onSelect = { selected = it })
                }
                if (selected == 0) {
                    if (publications.isEmpty()) {
                        item(key = "posts-empty") { SocialMessage(R.string.community_social_no_publications) }
                    }
                    items(publications.chunked(2), key = { it.first().id }) { group ->
                        ProfileConfigRow(group.map { ProfileConfig(it.id, it.title, it.createdAt, it.pinned, it.description) },
                            onOpenConfig)
                    }
                    if (hasMorePosts) item(key = "posts-more") {
                        SocialButton(R.string.community_more, !request.busy) {
                            request.run({
                                CommunitySocialApi.publications(context, current.author.id, publications.last())
                            }) { next ->
                                publications = (publications + next).distinctBy { it.id }
                                hasMorePosts = next.size == CommunityApi.PAGE_SIZE
                            }
                        }
                    }
                } else {
                    if (favoritesLoaded && favorites.isEmpty()) item(key = "favorites-empty") {
                        SocialMessage(R.string.community_social_no_favorites)
                    }
                    items(favorites.chunked(2), key = { "favorite-" + it.first().id }) { group ->
                        ProfileConfigRow(group.map { ProfileConfig(it.id, it.title, it.createdAt, it.pinned, it.description) },
                            onOpenConfig)
                    }
                    if (favoriteRequest.busy) item(key = "favorites-loading") { CommunityLoading() }
                    favoriteRequest.error?.let { error -> item(key = "favorites-error") {
                        SocialMessage(error)
                        if (error.isSignInError()) SocialButton(R.string.community_social_sign_in, onClick = onSignIn)
                        else SocialButton(R.string.community_social_retry, onClick = { loadFavorites() })
                    } }
                    if (hasMoreFavorites) item(key = "favorites-more") {
                        SocialButton(R.string.community_more, !favoriteRequest.busy) { loadFavorites(next = true) }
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
                            SocialButton(R.string.community_social_retry, onClick = ::load)
                    }
                }
            }
            if (me) item(key = "edit-space") { Spacer(Modifier.height(54.dp)) }
        }
    }
}

@Composable
private fun ProfileTabs(hasFavorites: Boolean, selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(
        stringResource(R.string.community_social_publications),
        stringResource(R.string.community_filter_favorites),
    )
    if (!hasFavorites) {
        Icon(COUIIcons.File, labels.first(), Modifier.padding(horizontal = 20.dp, vertical = 6.dp).size(22.dp),
            tint = COUITheme.colorScheme.labelSecondary)
        return
    }

    val padding = 3.dp
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        SegmentButton(
            items = labels,
            selectedIndex = selected,
            onSelectedIndexChange = onSelect,
            modifier = Modifier.fillMaxWidth(),
            responsiveWidthEnabled = false,
            materialEffect = false,
            height = 44.dp,
            padding = padding,
            colors = SegmentButtonDefaults.segmentButtonColors(
                selectedTextColor = Color.Transparent,
                unselectedTextColor = Color.Transparent,
            ),
        )
        // The segment labels remain available to accessibility services. The row supplies their icons.
        Row(Modifier.matchParentSize().padding(horizontal = padding), verticalAlignment = Alignment.CenterVertically) {
            listOf(COUIIcons.File, COUIIcons.CommunityBookmark).forEachIndexed { index, icon ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(22.dp), tint = if (index == selected) {
                        COUITheme.colorScheme.labelPrimary
                    } else {
                        COUITheme.colorScheme.labelSecondary
                    })
                }
            }
        }
    }
}

@Composable
private fun ProfileStat(value: Long, label: String, modifier: Modifier, onClick: (() -> Unit)? = null) {
    val interaction = if (onClick == null) Modifier else Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)
    Column(modifier.then(interaction).padding(horizontal = 3.dp, vertical = 4.dp)) {
        Text(value.toString(), color = COUITheme.colorScheme.labelPrimary,
            style = COUITheme.textStyles.bodyL.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp))
        Text(label, color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyS,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private data class ProfileConfig(
    val id: String, val title: String, val createdAt: String, val pinned: Boolean, val description: String,
)

@Composable
private fun ProfileConfigRow(entries: List<ProfileConfig>, onOpenConfig: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (entry in entries) {
            Card(Modifier.weight(1f).fillMaxHeight(), insideMargin = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxSize().heightIn(min = 70.dp).clip(RoundedCornerShape(18.dp))
                    .clickable { onOpenConfig(entry.id) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.title, modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyM,
                            color = COUITheme.colorScheme.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (entry.pinned) Icon(COUIIcons.Pin, null, Modifier.size(15.dp),
                            tint = COUITheme.colorScheme.labelTheme)
                    }
                    if (entry.description.isNotBlank()) Text(entry.description,
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Text(rememberSocialDate(entry.createdAt, dateOnly = true), style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (entries.size == 1) Spacer(Modifier.weight(1f))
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
    val prefixes by rememberProfilePrefixes(remember(people) { people.map { it.id } })
    CouiPageScaffold(
        title = stringResource(if (outgoing) R.string.community_social_following_title else R.string.community_social_followers_title),
        onBack = onBack, topBarGlowEnabled = false, topBarBlurOnScroll = true, wide = isWideWindow(),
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
                        endActions = { prefixes[person.id]?.let { ProfilePrefixTag(it) } },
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
        topBarGlowEnabled = false, topBarBlurOnScroll = true,
        wide = isWideWindow(),
        actions = { CommunityAndroidNoticeAction() },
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
                    val title = stringResource(communityNoticeTitle(notice.kind), notice.actor.nickname)
                    val reason = notice.moderationReason
                    val summary = listOfNotNull(
                        notice.configTitle,
                        reason?.let { stringResource(R.string.community_social_moderation_reason, it) },
                        rememberSocialDate(notice.createdAt),
                        stringResource(R.string.community_social_unread).takeIf { notice.readAt == null },
                    ).joinToString("\n")
                    if (reason != null) {
                        BasicComponent(
                            title = title, summary = summary, enabled = !request.busy,
                            onClick = if (notice.readAt != null) null else ({ markRead(notice.id) {} }),
                        )
                    } else ArrowPreference(
                        title = title, summary = summary,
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

@Composable
private fun CommunityAndroidNoticeAction() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) {
            CommunityNotifications.schedule(context)
            scope.launch { runCatching { CommunityNotifications.deliver(context.applicationContext) } }
        }
    }
    IconButton(
        onClick = {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        },
        material = false,
        backgroundColor = Color.Transparent,
    ) {
        Icon(COUIIcons.SettingsIcon, stringResource(R.string.community_notification_settings), Modifier.size(22.dp))
    }
}

internal fun communityNoticeTitle(kind: CommunitySocialApi.NoticeKind): Int = when (kind) {
    CommunitySocialApi.NoticeKind.FOLLOW -> R.string.community_social_notice_follow
    CommunitySocialApi.NoticeKind.COMMENT -> R.string.community_social_notice_comment
    CommunitySocialApi.NoticeKind.REPLY -> R.string.community_social_notice_reply
    CommunitySocialApi.NoticeKind.MENTION -> R.string.community_social_notice_mention
    CommunitySocialApi.NoticeKind.MODERATE_COMMENT -> R.string.community_social_notice_moderate_comment
    CommunitySocialApi.NoticeKind.MODERATE_CONFIG -> R.string.community_social_notice_moderate_config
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
internal fun rememberSocialDate(createdAt: String, dateOnly: Boolean = false): String {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val locale = configuration.locales[0]
    return remember(createdAt, locale, dateOnly) {
        runCatching {
            val date = OffsetDateTime.parse(createdAt).atZoneSameInstant(ZoneId.systemDefault())
            val pattern = if (dateOnly) DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            else DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            pattern.withLocale(locale).format(date)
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
