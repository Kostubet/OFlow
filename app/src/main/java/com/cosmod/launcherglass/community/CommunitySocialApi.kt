package com.cosmod.launcherglass.community

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal object CommunitySocialApi {
    const val COMMENT_LIMIT = 2000

    data class Author(val id: String, val nickname: String, val avatarKey: String?)

    data class ProfilePrefix(val text: String, val rgb: Int)

    data class ProfileAdmin(
        val moderateConfigs: Boolean,
        val moderateComments: Boolean,
        val badgeKind: String?,
        val badgeKey: String?,
        val prefix: ProfilePrefix?,
    )

    data class CatalogPermissions(
        val developer: Boolean = false,
        val moderateConfigs: Boolean = false,
        val moderateComments: Boolean = false,
    )

    data class Profile(
        val author: Author,
        val isSelf: Boolean,
        val following: Boolean,
        val followedBy: Boolean,
        val followers: Long,
        val followingCount: Long,
        val configCount: Long,
        val receivedLikes: Long?,
        val bio: String?,
        val isDev: Boolean,
        val viewerIsDev: Boolean,
        val badgeKind: String?,
        val badgeKey: String?,
        val prefix: ProfilePrefix?,
    )

    data class Publication(
        val id: String,
        val title: String,
        val description: String,
        val pinned: Boolean,
        val createdAt: String,
    )

    data class CommentLike(val count: Long, val selected: Boolean)

    data class Comment(
        val id: String,
        val author: Author,
        val body: String?,
        val parentId: String?,
        val replyTo: String?,
        val replyToId: String?,
        val mentions: Map<String, String>,
        val canDelete: Boolean,
        val createdAt: String,
        val replyCount: Long,
        val reaction: CommentLike?,
    )

    enum class NoticeKind { FOLLOW, COMMENT, REPLY, MENTION, MODERATE_COMMENT, MODERATE_CONFIG }

    data class Notice(
        val id: String,
        val kind: NoticeKind,
        val actor: Author,
        val configId: String?,
        val configTitle: String?,
        val commentId: String?,
        val createdAt: String,
        val readAt: String?,
        val moderationReason: String?,
    )

    fun profile(context: Context, profileRoute: String): Profile? {
        val byNickname = profileRoute.startsWith('@')
        val args = JSONObject()
            .putNullable("profile_id", profileRoute.takeUnless { byNickname })
            .putNullable("profile_nickname", profileRoute.removePrefix("@").takeIf { byNickname })
        val result = call(context, "cpi_get_public_profile", args)
        return if (result.trim() == "null") null else JSONObject(result).profile()
    }

    fun permissions(context: Context): CatalogPermissions = try {
        val row = JSONObject(call(context, "cpi_get_catalog_permissions", JSONObject(), true))
        CatalogPermissions(row.getBoolean("developer"), row.getBoolean("moderate_configs"), row.getBoolean("moderate_comments"))
    } catch (failure: CommunityApi.Failure) {
        if (failure.code != "PGRST202") throw failure
        CatalogPermissions(developer = CommunityAccount.get(context).canPin())
    }

    fun administration(context: Context, id: String): ProfileAdmin {
        val row = JSONObject(call(context, "cpi_get_profile_administration", JSONObject().put("profile_id", id), true))
        return ProfileAdmin(row.getBoolean("moderate_configs"), row.getBoolean("moderate_comments"),
            row.optional("badge_kind"), row.optional("badge_key"), row.prefix())
    }

    fun setAdminPermissions(context: Context, id: String, moderateConfigs: Boolean, moderateComments: Boolean) {
        call(context, "cpi_set_profile_admin_permissions", JSONObject().put("profile_id", id)
            .put("moderate_configs", moderateConfigs).put("moderate_comments", moderateComments), true)
    }

    fun setVerification(context: Context, id: String, kind: String?, png: String? = null) {
        call(context, "cpi_set_profile_verification", JSONObject().put("profile_id", id)
            .putNullable("badge_kind", kind).putNullable("badge_png", png), true)
    }

    fun setPrefix(context: Context, id: String, text: String, rgb: Int?) {
        call(context, "cpi_set_profile_prefix", JSONObject().put("profile_id", id)
            .put("prefix", text).putNullable("prefix_color", rgb), true)
    }

    fun badge(context: Context, key: String): String? =
        JSONArray("[${call(context, "cpi_get_profile_badge", JSONObject().put("picture_key", key))}]").let {
            if (it.isNull(0)) null else it.getString(0)
        }

    fun prefixes(context: Context, ids: List<String>): Map<String, ProfilePrefix> = try {
        ids.distinct().chunked(CommunityApi.PAGE_SIZE).flatMap { page ->
            rows(context, "cpi_get_profile_labels", JSONObject().put("profile_ids", JSONArray(page)))
        }.mapNotNull { row -> row.prefix()?.let { row.getString("id") to it } }.toMap()
    } catch (failure: CommunityApi.Failure) {
        if (failure.code != "PGRST202") throw failure
        emptyMap()
    }

    fun follow(context: Context, profileId: String, selected: Boolean): Profile =
        JSONObject(call(context, "cpi_set_profile_follow",
            JSONObject().put("profile_id", profileId).put("selected", selected), true)).profile()

    fun publications(context: Context, profileId: String, after: Publication? = null): List<Publication> =
        rows(context, "cpi_find_profile_configs", cursor(after?.createdAt, after?.id)
            .putNullable("after_pinned", after?.pinned).put("profile_id", profileId)).map {
            Publication(it.getString("id"), it.getString("title"), it.getString("description"),
                it.getBoolean("pinned"), it.getString("created_at"))
        }

    fun connections(context: Context, profileId: String, outgoing: Boolean, after: Author? = null): List<Author> =
        rows(context, "cpi_find_profile_connections", JSONObject()
            .put("profile_id", profileId).put("outgoing", outgoing)
            .putNullable("after_name", after?.nickname).putNullable("after_id", after?.id))
            .map { it.author("id", "nickname") }

    fun threads(
        context: Context,
        configId: String,
        after: Comment? = null,
        focusId: String? = null,
        popular: Boolean = false,
    ): List<Comment> = commentRows(context, "cpi_find_config_comment_threads",
        cursor(after?.createdAt, after?.id).put("config_id", configId).putNullable("focus_id", focusId)
    ) {
        it.put("popular", popular).putNullable("after_likes", after?.reaction?.count)
    }

    fun replies(
        context: Context,
        configId: String,
        rootId: String,
        after: Comment? = null,
        focusId: String? = null,
    ): List<Comment> = commentRows(context, "cpi_find_config_comment_replies",
        cursor(after?.createdAt, after?.id).put("config_id", configId).put("root_id", rootId)
            .putNullable("focus_id", focusId),
    )

    private fun commentRows(
        context: Context,
        rpc: String,
        args: JSONObject,
        withV2: (JSONObject) -> Unit = {},
    ): List<Comment> {
        val page = try {
            rows(context, "${rpc}_v2", JSONObject(args.toString()).also(withV2))
        } catch (failure: CommunityApi.Failure) {
            if (failure.code != "PGRST202") throw failure
            rows(context, rpc, args)
        }
        return page.map { it.comment() }
    }

    fun setCommentLike(context: Context, configId: String, commentId: String, selected: Boolean): CommentLike =
        rows(context, "cpi_set_config_comment_like",
            JSONObject().put("config_id", configId).put("comment_id", commentId).put("selected", selected),
            authenticated = true, limit = 1).single().commentLike()

    private fun JSONObject.commentLike() = CommentLike(getLong("likes"), getBoolean("liked"))

    internal fun JSONObject.comment(): Comment {
        val mentions = optJSONObject("mentions")
        return Comment(getString("id"), author("author_id", "author"), optional("body"),
            optional("parent_id"), optional("reply_to"), optional("reply_to_id"),
            mentions?.let { row -> row.keys().asSequence().associateWith(row::getString) }.orEmpty(),
            getBoolean("can_delete"), getString("created_at"), optLong("reply_count"),
            if (has("likes")) commentLike() else null)
    }

    fun addComment(context: Context, configId: String, parentId: String?, body: String): String {
        val args = JSONObject().put("config_id", configId).putNullable("parent_id", parentId).put("comment_body", body)
        val result = call(context, "cpi_add_config_comment", args, true)
        return JSONArray("[$result]").getString(0)
    }

    fun removeComment(context: Context, commentId: String) {
        val result = call(context, "cpi_remove_config_comment", JSONObject().put("comment_id", commentId), true)
        if (result.trim() != "true") throw CommunityApi.Failure(404, "comment_missing")
    }

    fun mentionProfiles(context: Context, prefix: String): List<Author> =
        rows(context, "cpi_find_mention_profiles", JSONObject().put("nickname_prefix", prefix), limit = 5)
            .map { it.author("id", "nickname") }

    fun commentMentions(context: Context, prefix: String): List<Author> = try {
        rows(context, "cpi_find_comment_mentions", JSONObject().put("nickname_prefix", prefix),
            authenticated = true, limit = 5).map { it.author("id", "nickname") }
    } catch (failure: CommunityApi.Failure) {
        if (failure.code != "PGRST202") throw failure
        if (prefix.isEmpty()) emptyList() else mentionProfiles(context, prefix)
    }

    fun moderate(context: Context, configId: String, commentId: String?, reason: String) {
        val args = JSONObject().put("config_id", configId).put("reason", reason)
        val rpc = if (commentId == null) "cpi_moderate_catalog_config" else {
            args.put("comment_id", commentId)
            "cpi_moderate_config_comment"
        }
        if (call(context, rpc, args, true).trim() != "true") {
            throw CommunityApi.Failure(404, if (commentId == null) "" else "comment_missing")
        }
    }

    fun notifications(context: Context, after: Notice? = null): List<Notice> =
        parseRows(noticeRpc(context, "cpi_find_notifications", cursor(after?.createdAt, after?.id)), CommunityApi.PAGE_SIZE)
            .map { it.notice() }

    internal fun JSONObject.notice() = Notice(
        getString("id"), NoticeKind.valueOf(getString("kind").uppercase()),
        author("actor_id", "actor"), optional("config_id"), optional("config_title"),
        optional("comment_id"), getString("created_at"), optional("read_at"), optional("moderation_reason"),
    )

    fun unreadCount(context: Context): Int =
        noticeRpc(context, "cpi_unread_notification_count", JSONObject()).trim().toLong()
            .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    fun readNotifications(context: Context, notificationId: String?) {
        noticeRpc(context, "cpi_read_notifications", JSONObject().putNullable("notification_id", notificationId))
    }

    private fun noticeRpc(context: Context, method: String, args: JSONObject): String = try {
        call(context, "${method}_v2", args, true)
    } catch (failure: CommunityApi.Failure) {
        if (failure.code != "PGRST202") throw failure
        call(context, method, args, true)
    }

    internal fun JSONObject.profile() = Profile(author("id", "nickname"), getBoolean("is_self"),
        getBoolean("following"), getBoolean("followed_by"), getLong("followers"),
        getLong("following_count"), getLong("config_count"), optLong("received_likes", -1L).takeIf { it >= 0L },
        optional("bio"), optBoolean("is_dev"), optBoolean("viewer_is_dev"), optional("badge_kind"),
        optional("badge_key"), prefix())

    private fun JSONObject.prefix(): ProfilePrefix? =
        optional("prefix")?.let { ProfilePrefix(it, getInt("prefix_color")) }

    private fun JSONObject.author(idField: String, nicknameField: String) =
        Author(getString(idField), getString(nicknameField), optional("avatar_key"))

    private fun JSONObject.optional(field: String): String? = if (isNull(field)) null else getString(field)

    private fun JSONObject.putNullable(field: String, value: Any?): JSONObject = put(field, value ?: JSONObject.NULL)

    private fun cursor(time: String?, id: String?) = JSONObject().putNullable("after_time", time).putNullable("after_id", id)

    private fun rows(
        context: Context,
        method: String,
        args: JSONObject,
        authenticated: Boolean = false,
        limit: Int = CommunityApi.PAGE_SIZE,
    ): List<JSONObject> = parseRows(call(context, method, args, authenticated), limit)

    private fun parseRows(body: String, limit: Int): List<JSONObject> = JSONArray(body).let { rows ->
        require(rows.length() <= limit)
        List(rows.length()) { rows.getJSONObject(it) }
    }

    private fun call(context: Context, method: String, args: JSONObject, authenticated: Boolean = false): String =
        CommunityAccount.get(context).socialRpc(method, args, authenticated)
}
