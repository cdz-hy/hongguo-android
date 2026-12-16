package com.hongguo.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.hongguo.android.MainActivity
import com.hongguo.android.R

internal object DownloadServiceBridge {
    interface Listener {
        fun onPauseAll()
        fun onResumeAll()
        fun onCancelAll()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var listener: Listener? = null

    fun attach(next: Listener?) {
        listener = next
    }

    fun dispatchPauseAll() { mainHandler.post { listener?.onPauseAll() } }
    fun dispatchResumeAll() { mainHandler.post { listener?.onResumeAll() } }
    fun dispatchCancelAll() { mainHandler.post { listener?.onCancelAll() } }
}

class DownloadService : Service() {
    @Volatile private var published: NotificationSnapshot? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                DownloadServiceBridge.dispatchPauseAll()
                return START_NOT_STICKY
            }
            ACTION_RESUME_ALL -> {
                DownloadServiceBridge.dispatchResumeAll()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ALL -> {
                DownloadServiceBridge.dispatchCancelAll()
                stopSelfSafely()
                return START_NOT_STICKY
            }
            ACTION_SYNC -> {
                val (initial, desired) = synchronized(stateLock) {
                    val init = pendingStart
                    pendingStart = null
                    init to requestedNotification
                }
                val status = desired ?: initial ?: NotificationSnapshot(
                    title = "准备缓存短剧",
                    subtitle = "正在初始化下载队列…",
                    progressPercent = -1,
                    activeCount = 0,
                )
                val publishedOk = publish(status, starting = true)
                val latestDesired = synchronized(stateLock) {
                    val current = requestedNotification
                    if (publishedOk && current != null) {
                        running = this
                    }
                    current
                }
                if (!publishedOk || latestDesired == null) {
                    stopSelfSafely()
                } else if (latestDesired != status) {
                    publish(latestDesired)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun publish(status: NotificationSnapshot, starting: Boolean = false): Boolean {
        if (!starting && published == status) return true
        val notification = buildNotification(status)
        return try {
            if (starting) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
            }
            published = status
            true
        } catch (_: RuntimeException) {
            if (running === this) running = null
            stopSelf()
            false
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ 对 dataSync 前台服务时长有限制，超时前暂停队列避免崩溃。
        DownloadServiceBridge.dispatchPauseAll()
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        if (running === this) running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running === this) running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(status: NotificationSnapshot): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_DOWNLOADS, true)
        }
        val contentPending = PendingIntent.getActivity(
            this,
            100,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setColor(0xFFE8463F.toInt())
            .setContentTitle(status.title)
            .setContentText(status.subtitle)
            .setContentIntent(contentPending)
            .setOngoing(status.activeCount > 0)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)

        if (status.progressPercent in 0..100) {
            builder.setProgress(100, status.progressPercent, false)
        } else {
            builder.setProgress(100, 0, true)
        }

        if (status.activeCount > 0) {
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    "全部暂停",
                    serviceAction(ACTION_PAUSE_ALL, 11),
                ).build(),
            )
        } else {
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    "继续缓存",
                    serviceAction(ACTION_RESUME_ALL, 12),
                ).build(),
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                null,
                "打开队列",
                contentPending,
            ).build(),
        )
        return builder.build()
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "离线剧集缓存",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "展示短剧批量缓存进度与后台下载状态"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    internal data class NotificationSnapshot(
        val title: String,
        val subtitle: String,
        val progressPercent: Int,
        val activeCount: Int,
    )

    companion object {
        const val EXTRA_OPEN_DOWNLOADS = "com.hongguo.android.extra.OPEN_DOWNLOADS"
        private const val CHANNEL_ID = "hongguo_offline_downloads"
        private const val NOTIFICATION_ID = 4901
        private const val ACTION_SYNC = "com.hongguo.android.action.DL_SYNC"
        private const val ACTION_PAUSE_ALL = "com.hongguo.android.action.DL_PAUSE_ALL"
        private const val ACTION_RESUME_ALL = "com.hongguo.android.action.DL_RESUME_ALL"
        private const val ACTION_CANCEL_ALL = "com.hongguo.android.action.DL_CANCEL_ALL"

        private val stateLock = Any()
        @Volatile private var requestedNotification: NotificationSnapshot? = null
        @Volatile private var pendingStart: NotificationSnapshot? = null
        @Volatile private var running: DownloadService? = null

        fun sync(
            context: Context,
            title: String,
            subtitle: String,
            progressPercent: Int,
            activeCount: Int,
            canStart: Boolean,
        ) {
            val snapshot = NotificationSnapshot(title, subtitle, progressPercent, activeCount)
            val existingService: DownloadService?
            val shouldStart: Boolean
            synchronized(stateLock) {
                requestedNotification = snapshot
                existingService = running
                if (existingService != null) {
                    shouldStart = false
                } else if (canStart && pendingStart == null) {
                    pendingStart = snapshot
                    shouldStart = true
                } else {
                    shouldStart = false
                }
            }
            if (existingService != null) {
                existingService.publish(snapshot)
                return
            }
            if (!shouldStart) return
            val app = context.applicationContext
            val intent = Intent(app, DownloadService::class.java).setAction(ACTION_SYNC)
            // minSdk is 26, so the foreground entry point is always available.
            runCatching { app.startForegroundService(intent) }.onFailure {
                synchronized(stateLock) {
                    if (pendingStart == snapshot) pendingStart = null
                }
            }
        }

        fun stop() {
            val service = synchronized(stateLock) {
                requestedNotification = null
                pendingStart = null
                val s = running
                running = null
                s
            } ?: return
            service.stopSelfSafely()
        }

        fun notifyCompletedSummary(context: Context, title: String, text: String) {
            val app = context.applicationContext
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "离线剧集缓存",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) }
                manager.createNotificationChannel(channel)
            }
            val launchIntent = Intent(app, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
            }
            val pending = PendingIntent.getActivity(
                app,
                101,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_logo)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            runCatching { manager.notify(NOTIFICATION_ID + 1, notification) }
        }
    }
}
