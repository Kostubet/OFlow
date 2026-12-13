package com.cosmod.launcherglass.community

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityNotificationsTest {
    @Test
    fun findsUnreadNoticesPastAFullPageOfReadNotices() = runBlocking {
        val firstPage = List(CommunityApi.PAGE_SIZE) { index -> notice(index.toString(), read = true) }
        val wanted = notice("older-unread")
        val cursors = mutableListOf<String?>()
        val actual = unreadNotices(2) { after ->
            cursors.add(after?.id)
            if (after == null) firstPage else listOf(wanted)
        }
        assertEquals(listOf(null, "23"), cursors)
        assertEquals(listOf(wanted), actual)
    }

    @Test
    fun summaryStopsAfterTheRequestedNumberOfUnreadNotices() = runBlocking {
        var requests = 0
        val actual = unreadNotices(2) {
            requests++
            listOf(notice("03"), notice("02", read = true), notice("01"), notice("00"))
        }
        assertEquals(1, requests)
        assertEquals(listOf("03", "01"), actual.map { it.id })
    }

    @Test
    fun aPreviouslyPostedOrOlderEventDoesNotAlertAgain() {
        val previous = "2026-12-14T03:00:00+03:00"
        assertFalse(isNewNotice(notice("02"), "02", previous))
        assertFalse(isNewNotice(notice("01"), "02", previous))
        assertTrue(isNewNotice(notice("03"), "02", previous))
        assertFalse(isNewNotice(notice("04", createdAt = "2026-12-13T23:59:59Z"), "02", previous))
        assertTrue(isNewNotice(notice("01", createdAt = "2026-12-14T00:00:01Z"), "02", previous))
        assertTrue(isNewNotice(notice("01"), null, null))
    }

    private fun notice(id: String, read: Boolean = false, createdAt: String = "2026-12-14T00:00:00Z") =
        CommunitySocialApi.Notice(id = id, kind = CommunitySocialApi.NoticeKind.COMMENT,
            actor = CommunitySocialApi.Author("author", "User", null), configId = "config",
            configTitle = "Theme", commentId = id, createdAt = createdAt,
            readAt = createdAt.takeIf { read }, moderationReason = null)
}
