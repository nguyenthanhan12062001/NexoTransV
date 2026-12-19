package com.nexo.transvideo.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nexo.transvideo.MainActivity
import com.nexo.transvideo.R
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier

class DubbingPipelineService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_STOP -> {
                releaseWakeLock()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE -> {
                acquireWakeLock()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { getString(R.string.app_name) }
                val message = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().ifBlank { "Đang xử lý video offline..." }
                val percent = intent.getIntExtra(EXTRA_PERCENT, -1)
                val notification = buildProgressNotification(this, title, message, percent)
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, notification, fgsType)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexoTransV:DubbingPipeline").apply {
            setReferenceCounted(false)
            acquire(60L * 60L * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { wl ->
            runCatching {
                if (wl.isHeld) wl.release()
            }
        }
        wakeLock = null
    }

    companion object {
        const val CHANNEL_PROGRESS = "nexo_pipeline_progress"
        const val CHANNEL_RESULT = "nexo_pipeline_result"
        const val FOREGROUND_NOTIFICATION_ID = 4101
        private const val RESULT_NOTIFICATION_BASE_ID = 4200

        const val ACTION_START = "com.nexo.transvideo.service.ACTION_START"
        const val ACTION_UPDATE = "com.nexo.transvideo.service.ACTION_UPDATE"
        const val ACTION_STOP = "com.nexo.transvideo.service.ACTION_STOP"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_PERCENT = "extra_percent"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                val progressChannel = NotificationChannel(
                    CHANNEL_PROGRESS,
                    "Tiến trình xử lý video",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Hiển thị tiến trình phân tích, dịch và lồng tiếng khi chạy nền."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(progressChannel)
            }

            if (nm.getNotificationChannel(CHANNEL_RESULT) == null) {
                val resultChannel = NotificationChannel(
                    CHANNEL_RESULT,
                    "Kết quả hoàn thành / lỗi",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Thông báo khi video dịch hoặc lồng tiếng hoàn tất hoặc gặp lỗi."
                }
                nm.createNotificationChannel(resultChannel)
            }
        }

        fun buildProgressNotification(
            context: Context,
            title: String,
            message: String,
            percent: Int,
        ): Notification {
            val contentIntent = launchAppPendingIntent(context)
            val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat_nexotransv)
                .setContentTitle("NexoTransV • $title")
                .setContentText(message)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .setPriority(NotificationCompat.PRIORITY_LOW)

            if (percent in 0..100) {
                builder.setProgress(100, percent, false)
            } else {
                builder.setProgress(0, 0, true)
            }
            return builder.build()
        }

        fun postResultNotification(
            context: Context,
            projectId: String,
            title: String,
            message: String,
            isSuccess: Boolean,
        ) {
            ensureChannels(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }

            val prefix = if (isSuccess) "Hoàn tất" else "Thất bại"
            val notification = NotificationCompat.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_stat_nexotransv)
                .setContentTitle("$prefix • $title")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setContentIntent(launchAppPendingIntent(context))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()

            val id = RESULT_NOTIFICATION_BASE_ID + (projectId.hashCode() and 0x0FFF)
            runCatching {
                NotificationManagerCompat.from(context).notify(id, notification)
            }
        }

        private fun launchAppPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

class AndroidPipelineLifecycleNotifier(
    private val context: Context,
) : PipelineLifecycleNotifier {

    @Volatile
    private var lastUpdateMs: Long = 0L

    override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) {
        val intent = Intent(context, DubbingPipelineService::class.java).apply {
            action = DubbingPipelineService.ACTION_START
            putExtra(DubbingPipelineService.EXTRA_TITLE, title)
            putExtra(DubbingPipelineService.EXTRA_MESSAGE, stageLabel)
            putExtra(DubbingPipelineService.EXTRA_PERCENT, -1)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) {
        val now = System.currentTimeMillis()
        if (now - lastUpdateMs < 350L) return
        lastUpdateMs = now

        val pct = (progress.fraction.coerceIn(0f, 1f) * 100f).toInt()
        val liveSnippet = progress.currentTargetSnippet
            .ifBlank { progress.currentSourceSnippet }
            .trim()
        val displayMessage = if (liveSnippet.isNotBlank()) {
            "${progress.message} · ${liveSnippet.take(56)}"
        } else {
            progress.message
        }
        val intent = Intent(context, DubbingPipelineService::class.java).apply {
            action = DubbingPipelineService.ACTION_UPDATE
            putExtra(DubbingPipelineService.EXTRA_TITLE, title)
            putExtra(DubbingPipelineService.EXTRA_MESSAGE, displayMessage)
            putExtra(DubbingPipelineService.EXTRA_PERCENT, pct)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    override fun onPipelineSucceeded(projectId: String, title: String, summary: String) {
        stopService()
        DubbingPipelineService.postResultNotification(
            context = context,
            projectId = projectId,
            title = title,
            message = summary,
            isSuccess = true,
        )
    }

    override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) {
        stopService()
        DubbingPipelineService.postResultNotification(
            context = context,
            projectId = projectId,
            title = title,
            message = errorMessage,
            isSuccess = false,
        )
    }

    override fun onPipelineCancelled(projectId: String, title: String) {
        stopService()
    }

    private fun stopService() {
        val intent = Intent(context, DubbingPipelineService::class.java).apply {
            action = DubbingPipelineService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
    }
}
