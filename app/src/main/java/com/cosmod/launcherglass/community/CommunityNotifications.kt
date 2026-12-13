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
import android.os.Build
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.MainActivity
import com.cosmod.launcherglass.ui.communityNoticeTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object CommunityNotifications {
    const val OPEN = BuildConfig.APPLICATION_ID + ".OPEN_COMMUNITY_NOTIFICATIONS"
    private const val CHANNEL_ID = "oflow_community_notifications"
    private const val NOTIFICATION_ID = 42100
    private const val JOB_ID = 42101
    private val mutex = Mutex()

    fun schedule(context: Context) {
        if (!CommunityAccount.configured || !allowed(context)) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, CommunityNoticeJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setPeriodic(15 * 60 * 1000L)
            .build())
    }

    fun dismiss(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun clear(context: Context) {
        dismiss(context)
        context.getSharedPreferences(CHANNEL_ID, Context.MODE_PRIVATE).edit().remove("last_notice").apply()
    }

    fun signOut(context: Context) {
        context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        clear(context)
    }

    fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    @SuppressLint("MissingPermission")
    suspend fun deliver(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!CommunityAccount.configured || !allowed(context)) return@withLock
            val account = CommunityAccount.get(context)
            val identity = account.identity ?: return@withLock
            val unread = CommunitySocialApi.unreadCount(context)
            if (account.identity != identity) return@withLock
            val manager = context.getSystemService(NotificationManager::class.java)
            if (unread == 0) {
                dismiss(context)
                return@withLock
            }
            val latest = CommunitySocialApi.notifications(context).firstOrNull { it.readAt == null } ?: return@withLock
            val seen = context.getSharedPreferences(CHANNEL_ID, Context.MODE_PRIVATE)
            if (seen.getString("last_notice", null) == latest.id || account.identity != identity) {
                return@withLock
            }
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, context.getString(R.string.community_notification_channel), NotificationManager.IMPORTANCE_DEFAULT,
            ))
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return@withLock
            val open = PendingIntent.getActivity(context, NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).setAction(OPEN)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val moderationBody = latest.moderationReason?.let {
                listOfNotNull(latest.configTitle, context.getString(R.string.community_social_moderation_reason, it))
                    .joinToString("\n")
            }
            manager.notify(NOTIFICATION_ID, Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_catalog_bell)
                .setContentTitle(context.getString(communityNoticeTitle(latest.kind), latest.actor.nickname))
                .setContentText(moderationBody ?: latest.configTitle ?: context.getString(R.string.community_notification_more))
                .apply { if (moderationBody != null) setStyle(Notification.BigTextStyle().bigText(moderationBody)) }
                .setNumber(unread)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build())
            seen.edit().putString("last_notice", latest.id).apply()
        }
    }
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
                failure.status >= 500
            } catch (_: java.io.IOException) {
                true
            } catch (_: Exception) {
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
