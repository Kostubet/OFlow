package com.cosmod.launcherglass.community

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.MainActivity
import com.cosmod.launcherglass.ui.UiLanguage
import com.cosmod.launcherglass.ui.communityNoticeTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime

internal object CommunityNotifications {
    const val OPEN = BuildConfig.APPLICATION_ID + ".OPEN_COMMUNITY_NOTIFICATIONS"
    private const val CHANNEL_ID = "oflow_community_notifications"
    private const val NOTIFICATION_ID = 42100
    private const val JOB_ID = 42101
    private const val FOREGROUND_INTERVAL_MS = 20_000L
    private const val SUMMARY_LIMIT = 4
    private const val TAG = "OFlowCatalogNotices"
    private val mutex = Mutex()

    fun schedule(context: Context) {
        if (!CommunityAccount.configured) return
        registerChannel(context)
        if (!allowed(context)) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val result = scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, CommunityNoticeJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setPeriodic(15 * 60 * 1000L)
            .build())
        if (result != JobScheduler.RESULT_SUCCESS) Log.w(TAG, "Could not schedule background notification checks")
    }

    fun dismiss(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun signOut(context: Context) {
        context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        dismiss(context)
        context.getSharedPreferences(CHANNEL_ID, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private fun registerChannel(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        val labels = UiLanguage.wrap(context)
        val name = labels.getString(R.string.community_notification_channel)
        val description = labels.getString(R.string.community_notification_channel_description)
        val current = manager.getNotificationChannel(CHANNEL_ID)
        if (current == null || current.name != name || current.description != description) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_HIGH)
                .apply { this.description = description })
        }
        return manager
    }

    fun settingsIntent(context: Context): Intent {
        registerChannel(context)
        return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
    }

    suspend fun monitorForeground(context: Context) {
        if (!CommunityAccount.configured) return
        while (currentCoroutineContext().isActive) {
            refresh(context)
            delay(FOREGROUND_INTERVAL_MS)
        }
    }

    suspend fun refresh(context: Context) {
        try {
            deliver(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.d(TAG, "Foreground notification check failed: " + failure.javaClass.simpleName)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun deliver(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!CommunityAccount.configured || !allowed(context)) return@withLock
            val manager = registerChannel(context)
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
                return@withLock
            }
            val account = CommunityAccount.get(context)
            val identity = account.identity ?: return@withLock
            val unread = CommunitySocialApi.unreadCount(context)
            if (account.identity != identity) return@withLock
            if (unread == 0) {
                dismiss(context)
                return@withLock
            }
            val notices = unreadNotices(minOf(unread, SUMMARY_LIMIT)) { after ->
                currentCoroutineContext().ensureActive()
                CommunitySocialApi.notifications(context, after)
            }
            val latest = notices.firstOrNull() ?: return@withLock
            val seen = context.getSharedPreferences(CHANNEL_ID, Context.MODE_PRIVATE)
            if (!isNewNotice(latest, seen.getString("last_notice", null), seen.getString("last_notice_at", null))) {
                return@withLock
            }
            val avatar = try {
                latest.actor.avatarKey?.let { CommunityAvatar.load(account, it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (account.identity != identity || !allowed(context)) return@withLock
            currentCoroutineContext().ensureActive()
            post(UiLanguage.wrap(context), manager, notices, unread, avatar)
            seen.edit().putString("last_notice", latest.id).putString("last_notice_at", latest.createdAt).apply()
        }
    }

    @SuppressLint("MissingPermission") // The delivery path checks the app permission immediately before posting.
    private fun post(
        context: Context,
        manager: NotificationManager,
        notices: List<CommunitySocialApi.Notice>,
        unread: Int,
        avatar: Bitmap?,
    ) {
        val latest = notices.first()
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = context.getString(communityNoticeTitle(latest.kind), latest.actor.nickname)
        val reason = latest.moderationReason?.let { context.getString(R.string.community_social_moderation_reason, it) }
        val text = listOfNotNull(latest.configTitle, reason).joinToString("\n").ifBlank {
            context.getString(R.string.community_notification_more)
        }
        val count = context.resources.getQuantityString(R.plurals.community_android_unread_count, unread, unread)
        val lockscreen = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_catalog_bell)
            .setContentTitle(context.getString(R.string.community_notification_channel))
            .setContentText(count)
            .build()
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_catalog_bell)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .setNumber(unread)
            .setShowWhen(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(lockscreen)
        parseNoticeTime(latest.createdAt)?.let { builder.setWhen(it.toEpochMilli()) }
        avatar?.let { builder.setLargeIcon(Icon.createWithBitmap(it)) }
        if (reason != null) {
            builder.setStyle(Notification.BigTextStyle().bigText(text))
            if (unread > 1) builder.setSubText(count)
        } else if (notices.size > 1) {
            val inbox = Notification.InboxStyle().setBigContentTitle(count)
            for (notice in notices) {
                val event = context.getString(communityNoticeTitle(notice.kind), notice.actor.nickname)
                inbox.addLine(listOfNotNull(event, notice.configTitle).joinToString(" · "))
            }
            builder.setStyle(inbox)
        } else if (unread > 1) {
            builder.setSubText(count)
        }
        manager.notify(NOTIFICATION_ID, builder.build())
    }
}

internal fun isNewNotice(notice: CommunitySocialApi.Notice, lastId: String?, lastTime: String?): Boolean {
    if (notice.id == lastId) return false
    val current = parseNoticeTime(notice.createdAt) ?: return true
    val previous = lastTime?.let(::parseNoticeTime) ?: return true
    return current > previous || (current == previous && notice.id > lastId.orEmpty())
}

private fun parseNoticeTime(value: String) = runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()

internal suspend fun unreadNotices(
    limit: Int,
    page: suspend (after: CommunitySocialApi.Notice?) -> List<CommunitySocialApi.Notice>,
): List<CommunitySocialApi.Notice> {
    val unread = ArrayList<CommunitySocialApi.Notice>(limit)
    var after: CommunitySocialApi.Notice? = null
    while (unread.size < limit) {
        val rows = page(after)
        for (row in rows) {
            if (row.readAt == null) unread.add(row)
            if (unread.size == limit) return unread
        }
        if (rows.size < CommunityApi.PAGE_SIZE || rows.last().id == after?.id) break
        after = rows.last()
    }
    return unread
}

class CommunityNoticeJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main.immediate).launch {
            val retry = try {
                CommunityNotifications.deliver(applicationContext)
                false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: CommunityApi.Failure) {
                failure.status == 429 || failure.status >= 500
            } catch (_: java.io.IOException) {
                true
            } catch (failure: Exception) {
                Log.w("OFlowCatalogNotices", "Background notification check failed: " + failure.javaClass.simpleName)
                false
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return true
    }
}
