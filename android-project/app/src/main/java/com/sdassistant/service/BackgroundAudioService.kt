package com.sdassistant.service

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
import androidx.core.app.NotificationCompat
import com.sdassistant.SDAssistantApp
import com.sdassistant.audio.WakeWordDetector
import com.sdassistant.domain.session.SessionState
import com.sdassistant.presentation.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Foreground Service with FOREGROUND_SERVICE_TYPE_MICROPHONE.
 * Keeps local "Hey SD" / "SD" wake-word detection active in a battery-conscious loop,
 * hands off microphone cleanly to LiveSessionManager on wake word, and recovers automatically.
 */
class BackgroundAudioService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeWordDetector: WakeWordDetector? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        val container = (application as SDAssistantApp).container

        wakeWordDetector = WakeWordDetector(applicationContext) {
            // Wake word matched — activate Gemini Live session immediately
            container.liveSessionManager.startSession()
            updateNotification("SD Assistant active — listening to Boss")
        }

        // Observe session state to resume wake-word standby whenever a voice call ends
        serviceScope.launch {
            container.liveSessionManager.sessionState.collect { state ->
                val wakeEnabled = container.settingsRepository.settings.value.wakeWordEnabled
                when (state) {
                    SessionState.IDLE, SessionState.ERROR -> {
                        if (wakeEnabled && container.permissionManager.hasMicrophonePermission()) {
                            wakeWordDetector?.start()
                            updateNotification("Listening for \"Hey SD\" or \"SD\"")
                        } else {
                            wakeWordDetector?.stop()
                            updateNotification("SD Assistant ready")
                        }
                    }
                    SessionState.CONNECTING, SessionState.RECONNECTING -> {
                        wakeWordDetector?.stop()
                        updateNotification("Connecting to Gemini Live…")
                    }
                    SessionState.ACTIVE -> {
                        wakeWordDetector?.stop()
                        updateNotification("SD Assistant call active")
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as SDAssistantApp).container
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                wakeWordDetector?.stop()
                container.liveSessionManager.stopSession()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ACTIVATE_NOW -> {
                if (!container.permissionManager.hasMicrophonePermission()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                wakeWordDetector?.stop()
                container.liveSessionManager.startSession()
            }
            ACTION_TOGGLE_MUTE -> {
                container.liveSessionManager.toggleMute()
            }
        }

        // Strict Android privacy & foreground-service compliance:
        // Never start FOREGROUND_SERVICE_TYPE_MICROPHONE or monitor audio without granted permission.
        if (!container.permissionManager.hasMicrophonePermission()) {
            wakeWordDetector?.stop()
            stopSelf()
            return START_NOT_STICKY
        }

        val wakeEnabled = container.settingsRepository.settings.value.wakeWordEnabled
        val activeSession = container.liveSessionManager.sessionState.value != SessionState.IDLE
        val statusLabel = when {
            activeSession -> "SD Assistant active • Background Voice ID protecting private data"
            wakeEnabled -> "Listening for \"Hey SD\" or \"SD\""
            else -> "SD Assistant ready (mic idle)"
        }

        val notification = buildNotification(statusLabel)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (wakeEnabled && !activeSession) {
            wakeWordDetector?.start()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        wakeWordDetector?.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BackgroundAudioService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val activateIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, BackgroundAudioService::class.java).setAction(ACTION_ACTIVATE_NOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SD Assistant")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_btn_speak_now, "Talk", activateIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SD Assistant Background Audio",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps SD Assistant wake-word and live voice sessions active."
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "sd_assistant_foreground_audio"
        const val NOTIFICATION_ID = 7001
        const val ACTION_STOP_SERVICE = "com.sdassistant.action.STOP_SERVICE"
        const val ACTION_ACTIVATE_NOW = "com.sdassistant.action.ACTIVATE_NOW"
        const val ACTION_TOGGLE_MUTE = "com.sdassistant.action.TOGGLE_MUTE"

        fun start(context: Context) {
            val intent = Intent(context, BackgroundAudioService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
