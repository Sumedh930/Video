package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.example.MainActivity
import com.example.R

/**
 * Lightweight Play-Policy compliant `dataSync` foreground service that keeps on-device
 * video generation alive safely if the user minimizes Bideo or locks their screen,
 * and posts a completion notification when the video is ready.
 */
class VideoGenerationService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_UPDATE_PROGRESS, null -> {
                val percent = intent?.getIntExtra(EXTRA_PERCENT, 0)?.coerceIn(0, 100) ?: 0
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.creating_video_title)
                val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: getString(R.string.generating_video_cta)
                ensureChannels(this)
                val notification = buildProgressNotification(this, title, detail, percent)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID_PROGRESS,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                        )
                    } else {
                        startForeground(NOTIFICATION_ID_PROGRESS, notification)
                    }
                } catch (_: Exception) {
                    // Gracefully degrade if OS restricts background FGS launch
                    runCatching {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm?.notify(NOTIFICATION_ID_PROGRESS, notification)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    companion object {
        private const val CHANNEL_PROGRESS = "bideo_video_generation"
        private const val CHANNEL_READY = "bideo_video_ready"
        private const val NOTIFICATION_ID_PROGRESS = 4101
        private const val NOTIFICATION_ID_READY = 4102

        private const val ACTION_UPDATE_PROGRESS = "com.example.action.UPDATE_PROGRESS"
        private const val ACTION_STOP = "com.example.action.STOP_GENERATION"
        private const val EXTRA_PERCENT = "extra_percent"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_DETAIL = "extra_detail"

        /** Square brand emblem used as the large icon on the "video ready" notification. */
        private const val EMBLEM_PX = 144

        private fun emberAccent(context: Context): Int =
            runCatching { ContextCompat.getColor(context, R.color.bideo_ember) }
                .getOrDefault(0xFFFF8A3D.toInt())

        private fun brandEmblem(context: Context): Bitmap? = runCatching {
            ContextCompat.getDrawable(context, R.drawable.img_app_icon_reel_1797237189245)
                ?.toBitmap(EMBLEM_PX, EMBLEM_PX)
        }.getOrNull()

        fun startOrUpdateProgress(
            context: Context,
            percent: Int,
            title: String = "Creating Video",
            detail: String = "Working in background…",
        ) {
            runCatching {
                ensureChannels(context)
                val intent = Intent(context, VideoGenerationService::class.java).apply {
                    action = ACTION_UPDATE_PROGRESS
                    putExtra(EXTRA_PERCENT, percent.coerceIn(0, 100))
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_DETAIL, detail)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun notifyVideoReady(context: Context, videoTitle: String) {
            stop(context)
            runCatching {
                if (!canPostNotifications(context)) return
                ensureChannels(context)
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val contentIntent = PendingIntent.getActivity(context, 102, openIntent, piFlags)
                val body = if (videoTitle.isNotBlank()) {
                    "\"${videoTitle.take(48)}\" is ready to watch and save."
                } else {
                    "Your video is ready to watch and save."
                }
                val notification = NotificationCompat.Builder(context, CHANNEL_READY)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setColor(emberAccent(context))
                    .setLargeIcon(brandEmblem(context))
                    .setContentTitle("Your video is ready")
                    .setContentText(body)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(contentIntent)
                    .build()
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID_READY, notification)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, VideoGenerationService::class.java).apply {
                    action = ACTION_STOP
                }
                context.stopService(intent)
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.cancel(NOTIFICATION_ID_PROGRESS)
            }
        }

        private fun canPostNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val accent = emberAccent(context)
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Video Creation Progress",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows live progress while your video is created in the background."
                setShowBadge(false)
                setLightColor(accent)
            }
            val readyChannel = NotificationChannel(
                CHANNEL_READY,
                "Completed Videos",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Notifies you as soon as your video is ready to preview."
                setLightColor(accent)
            }
            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(readyChannel)
        }

        private fun buildProgressNotification(
            context: Context,
            title: String,
            detail: String,
            percent: Int,
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val contentIntent = PendingIntent.getActivity(context, 101, openIntent, piFlags)
            return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(emberAccent(context))
                .setContentTitle("$title · $percent%")
                .setContentText(detail)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(100, percent, percent <= 0)
                .setContentIntent(contentIntent)
                .build()
        }
    }
}
