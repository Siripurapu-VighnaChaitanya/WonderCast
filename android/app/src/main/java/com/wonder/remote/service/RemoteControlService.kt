package com.wonder.remote.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.wonder.remote.MainActivity
import com.wonder.remote.webrtc.WebRTCManager

class RemoteControlService : Service() {

    companion object {
        private const val TAG = "RemoteControlService"
        private const val CHANNEL_ID = "wondercast_streaming_channel"
        private const val NOTIFICATION_ID = 9001

        const val ACTION_START = "ACTION_START_STREAMING"
        const val ACTION_STOP = "ACTION_STOP_STREAMING"
        const val EXTRA_PIN = "EXTRA_PIN"
        const val EXTRA_SERVER_URL = "EXTRA_SERVER_URL"

        // Bug 14 Fix: Only store the permission result Intent (MediaProjection object is unused after refactor)
        var mediaProjectionPermissionResultData: Intent? = null
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var webRTCManager: WebRTCManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val pin = intent.getStringExtra(EXTRA_PIN) ?: ""
                val serverUrl = intent.getStringExtra(EXTRA_SERVER_URL) ?: "ws://10.0.2.2:8000"
                startForegroundStreaming(pin, serverUrl)
            }
            ACTION_STOP -> {
                stopForegroundStreaming()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundStreaming(pin: String, serverUrl: String) {
        val notification = buildNotification(pin)

        // Android 14+ requires specific foreground service type
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultData = mediaProjectionPermissionResultData
        if (resultData != null) {
            try {
                webRTCManager = WebRTCManager(applicationContext, resultData)
                webRTCManager?.startSession(pin, serverUrl)
            } catch (e: Throwable) {
                Log.e(TAG, "Fatal error initializing WebRTC session", e)
                stopForegroundStreaming()
                stopSelf()
            }
        } else {
            Log.e(TAG, "mediaProjectionPermissionResultData is null. Cannot start screen capture.")
            stopForegroundStreaming()
            stopSelf()
        }
    }

    private fun stopForegroundStreaming() {
        webRTCManager?.dispose()
        webRTCManager = null
        mediaProjectionPermissionResultData = null

        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "WonderCast::StreamingWakeLock"
        ).apply {
            acquire(3 * 60 * 1000L) // 3 minutes timeout safety
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WonderCast Active Stream",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifies when your screen is being shared to your laptop"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(pin: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("WonderCast Remote Active")
            .setContentText("Connected to laptop (PIN: $pin) • 720p 30fps")
            .setSmallIcon(android.R.drawable.presence_online)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopForegroundStreaming()
    }
}
