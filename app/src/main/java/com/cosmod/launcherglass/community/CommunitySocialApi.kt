package com.cosmod.launcherglass.community

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal object CommunitySocialApi {
    const val COMMENT_LIMIT = 2000

    data class Author(val id: String, val nickname: String, val avatarKey: String?)

    data class Profile(
        val author: Author,
        val isSelf: Boolean,
        val following: Boolean,
        val followedBy: Boolean,
        val followers: Long,
        val followingCount: Long,
        val configCount: Long,
        val receivedLikes: Long?,
    )

    data class Publication(
        val id: String,
        val title: String,
        val description: String,
        val pinned: Boolean,
        val createdAt: String,
    )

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
    )

    enum class NoticeKind { FOLLOW, COMMENT, REPLY, MENTION }

    data class Notice(
        val id: String,
        val kind: NoticeKind,
        val actor: Author,
        val configId: String?,
        val configTitle: String?,
        val commentId: String?,
        val createdAt: String,
        val readAt: String?,
    )

    fun profile(context: Context, profileRoute: String): Profile? {
        val byNickname = profileRoute.startsWith('@')
        val args = JSONObject()
            .putNullable("profile_id", profileRoute.takeUnless { byNickname })
            .putNullable("profile_nickname", profileRoute.removePrefix("@").takeIf { byNickname })
        val result = call(context, "cpi_get_public_profile", args)
        return if (result.trim() == "null") null else JSONObject(result).profile()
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

    fun threads(context: Context, configId: String, after: Comment? = null, focusId: String? = null): List<Comment> =
        rows(context, "cpi_find_config_comment_threads", cursor(after?.createdAt, after?.id)
            .put("config_id", configId).putNullable("focus_id", focusId)).map { it.comment() }

    fun replies(context: Context, configId: String, rootId: String, after: Comment? = null,
        focusId: String? = null): List<Comment> =
        rows(context, "cpi_find_config_comment_replies", cursor(after?.createdAt, after?.id)
            .put("config_id", configId).put("root_id", rootId).putNullable("focus_id", focusId)).map { it.comment() }

    private fun JSONObject.comment(): Comment {
        val mentions = optJSONObject("mentions")
        return Comment(getString("id"), author("author_id", "author"), optional("body"),
            optional("parent_id"), optional("reply_to"), optional("reply_to_id"),
            mentions?.let { row -> row.keys().asSequence().associateWith(row::getString) }.orEmpty(),
            getBoolean("can_delete"), getString("created_at"), optLong("reply_count"))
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

    fun notifications(context: Context, after: Notice? = null): List<Notice> =
        rows(context, "cpi_find_notifications", cursor(after?.createdAt, after?.id), true).map {
            Notice(it.getString("id"), NoticeKind.valueOf(it.getString("kind").uppercase()),
                it.author("actor_id", "actor"), it.optional("config_id"), it.optional("config_title"),
                it.optional("comment_id"), it.getString("created_at"), it.optional("read_at"))
        }

    fun unreadCount(context: Context): Int =
        call(context, "cpi_unread_notification_count", JSONObject(), true).trim().toLong()
            .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    fun readNotifications(context: Context, notificationId: String?) {
        call(context, "cpi_read_notifications", JSONObject().putNullable("notification_id", notificationId), true)
    }

    private fun JSONObject.profile() = Profile(author("id", "nickname"), getBoolean("is_self"),
        getBoolean("following"), getBoolean("followed_by"), getLong("followers"),
        getLong("following_count"), getLong("config_count"), optLong("received_likes", -1L).takeIf { it >= 0L })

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
    ): List<JSONObject> = JSONArray(call(context, method, args, authenticated)).let { rows ->
        require(rows.length() <= limit)
        List(rows.length()) { rows.getJSONObject(it) }
    }

    private fun call(context: Context, method: String, args: JSONObject, authenticated: Boolean = false): String =
        CommunityAccount.get(context).socialRpc(method, args, authenticated)
}
