package com.cosmod.launcherglass.community

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunitySocialApiTest {
    private val author = """{"id":"profile","nickname":"Dev","is_self":true,"following":false,
        "followed_by":false,"followers":0,"following_count":0,"config_count":1}"""

    @Test
    fun legacyProfileDoesNotImplyDeveloperAccess() {
        val profile = with(CommunitySocialApi) { JSONObject(author).profile() }
        assertFalse(profile.isDev)
        assertFalse(profile.viewerIsDev)
        assertNull(profile.bio)
        assertNull(profile.prefix)
        assertNull(profile.badgeKey)
    }

    @Test
    fun visibleBadgesAndBlackTagAreIndependentOfManagementRights() {
        val row = JSONObject(author)
            .put("bio", "Line one\nLine two")
            .put("prefix", "Author").put("prefix_color", 0)
            .put("is_dev", false).put("viewer_is_dev", true)
            .put("badge_kind", "custom").put("badge_key", "picture")
        val profile = with(CommunitySocialApi) { row.profile() }
        assertTrue(profile.viewerIsDev)
        assertFalse(profile.isDev)
        assertEquals(CommunitySocialApi.ProfilePrefix("Author", 0), profile.prefix)
        assertEquals("Line one\nLine two", profile.bio)
        assertEquals("picture", profile.badgeKey)
        assertEquals("custom", profile.badgeKind)
    }

    @Test
    fun removedPublicationHasAReasonAndTitleWithoutADeepLink() {
        val row = JSONObject("""{"id":"notice","kind":"moderate_config","actor_id":"profile",
            "actor":"Moderator","config_id":null,"config_title":"My theme","comment_id":null,
            "created_at":"2026-12-13T00:00:00Z","moderation_reason":"Duplicate"}""")
        val notice = with(CommunitySocialApi) { row.notice() }
        assertEquals(CommunitySocialApi.NoticeKind.MODERATE_CONFIG, notice.kind)
        assertEquals("Duplicate", notice.moderationReason)
        assertEquals("My theme", notice.configTitle)
        assertNull(notice.configId)
        assertNull(notice.commentId)
    }

    @Test
    fun commentLikesAreOptionalOnOlderCatalogs() {
        val row = JSONObject("""{"id":"comment","author_id":"profile","author":"Author","body":"Hi",
            "created_at":"2026-12-13T00:00:00Z","can_delete":false,"reply_count":3}""")
        with(CommunitySocialApi) {
            assertNull(row.comment().reaction)
            val comment = row.put("likes", 1).put("liked", true).comment()
            assertEquals(3L, comment.replyCount)
            assertFalse(comment.canDelete)
            assertEquals(CommunitySocialApi.CommentLike(1L, true), comment.reaction)
        }
    }
}
