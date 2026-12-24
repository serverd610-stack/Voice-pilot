package com.example.audio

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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.accessibility.AccessibilityBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "VoiceAssistantService"
private const val CHANNEL_ID = "skydive_voice_assistant"
private const val NOTIFICATION_ID = 4301

/**
 * Foreground service keeping the microphone legally active while the user talks to
 * Skydive2.0 across other apps or with the screen temporarily dimmed.
 * Shows an always-visible ongoing notification with a one-tap Stop action.
 */
class VoiceAssistantService : Service() {

    companion object {
        const val ACTION_START = "com.example.audio.ACTION_START_VOICE_SERVICE"
        const val ACTION_UPDATE = "com.example.audio.ACTION_UPDATE_VOICE_SERVICE"
        const val ACTION_STOP = "com.example.audio.ACTION_STOP_VOICE_SERVICE"
        const val EXTRA_STATUS_TEXT = "extra_status_text"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

        fun startIntent(context: Context, statusText: String = "Listening"): Intent =
            Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }

        fun updateIntent(context: Context, statusText: String): Intent =
            Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_STOP
            }

        fun clearError() {
            _lastError.value = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                AccessibilityBridge.triggerStopFromOverlay()
                _isRunning.value = false
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_UPDATE -> {
                if (_isRunning.value) {
                    val status = intent.getStringExtra(EXTRA_STATUS_TEXT)
                        ?: getString(R.string.status_listening)
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, buildNotification(status))
                }
            }

            ACTION_START -> {
                val status = intent.getStringExtra(EXTRA_STATUS_TEXT)
                    ?: getString(R.string.status_listening)
                startForegroundSafely(status)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        _isRunning.value = false
        super.onDestroy()
    }

    private fun startForegroundSafely(statusText: String) {
        createNotificationChannel()
        val notification = buildNotification(statusText)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            _lastError.value = null
            _isRunning.value = true
            Log.d(TAG, "VoiceAssistantService running in foreground ($statusText)")
        } catch (e: SecurityException) {
            Log.e(TAG, "Microphone foreground service denied", e)
            _lastError.value = "Microphone foreground service permission denied. Grant Microphone access and retry."
            _isRunning.value = false
            stopSelf()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start VoiceAssistantService foreground notification", e)
            _lastError.value = e.localizedMessage ?: "Unable to start background voice service."
            _isRunning.value = false
            stopSelf()
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            11,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_screen_share_notif)
            .setContentTitle(getString(R.string.voice_service_notif_title))
            .setContentText("$statusText • Tap Stop to release microphone")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.action_stop), stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.voice_service_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.voice_service_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }
}
