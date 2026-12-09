package com.echo.offlinecommunications.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.echo.offlinecommunications.R
import com.echo.offlinecommunications.app.EchoApplication
import com.echo.offlinecommunications.app.MainActivity
import com.echo.offlinecommunications.domain.PeerAuthState
import com.echo.offlinecommunications.domain.PttRadioState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android Foreground Service maintaining an explicitly started offline ECHO radio session
 * when the app is minimized, screen is locked, or user switches apps.
 */
class EchoSessionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            val coordinator = (application as EchoApplication).container.sessionCoordinator
            serviceScope.launch {
                coordinator.stopSession()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        promoteToForeground(
            channelTitle = "CH-01 OPEN",
            statusText = "Offline session starting...",
            peerCount = 0,
            speakerName = null,
            includeMicType = false
        )
        acquirePartialWakeLock()
        observeSessionState()
        return START_NOT_STICKY
    }

    private fun observeSessionState() {
        observerJob?.cancel()
        val coordinator = (application as EchoApplication).container.sessionCoordinator
        observerJob = serviceScope.launch {
            combine(
                coordinator.sessionActive,
                coordinator.radioState,
                coordinator.channels,
                coordinator.activeChannelId,
                coordinator.peers
            ) { active, radioState, channels, activeChId, peers ->
                val ch = channels.firstOrNull { it.channelId == activeChId }
                val authPeers = peers.count { it.authState == PeerAuthState.AUTHENTICATED }
                Triple(active, radioState, Triple(ch, authPeers, ch?.activeSpeakerAlias))
            }.collect { (active, radioState, triple) ->
                if (!active) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                val (ch, peerCount, speakerAlias) = triple
                val chTitle = ch?.let { "CH-${it.number} ${it.name}" } ?: "ECHO Radio"
                val status = when (radioState) {
                    PttRadioState.TRANSMITTING -> "Transmitting live voice"
                    PttRadioState.RECEIVING -> "Receiving voice"
                    PttRadioState.READY -> "Connected & listening"
                    PttRadioState.DISCOVERING -> "Scanning offline peers"
                    PttRadioState.RECONNECTING -> "Reconnecting..."
                    else -> radioState.label
                }
                val notif = buildNotification(chTitle, status, peerCount, speakerAlias)
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, notif)

                if (radioState == PttRadioState.TRANSMITTING || radioState == PttRadioState.REQUESTING_TX) {
                    promoteToForeground(chTitle, status, peerCount, speakerAlias, includeMicType = true)
                }
            }
        }
    }

    private fun promoteToForeground(
        channelTitle: String,
        statusText: String,
        peerCount: Int,
        speakerName: String?,
        includeMicType: Boolean
    ) {
        val notification = buildNotification(channelTitle, statusText, peerCount, speakerName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val type = if (includeMicType) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        channelTitle: String,
        statusText: String,
        peerCount: Int,
        speakerName: String?
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, EchoSessionService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            101,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val speakerLine = speakerName?.let { " | Speaker: $it" } ?: ""
        val body = "$statusText | Peers: $peerCount$speakerLine"

        return NotificationCompat.Builder(this, EchoApplication.CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("ECHO • $channelTitle")
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Open", openPending)
            .addAction(0, "Disconnect", disconnectPending)
            .build()
    }

    private fun acquirePartialWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ECHO::OfflineRadioWakeLock").apply {
            setReferenceCounted(false)
            acquire(60 * 60 * 1000L)
        }
    }

    override fun onDestroy() {
        observerJob?.cancel()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 4101
        const val ACTION_START = "com.echo.offlinecommunications.action.START_SESSION"
        const val ACTION_DISCONNECT = "com.echo.offlinecommunications.action.DISCONNECT_SESSION"

        fun start(context: Context) {
            val intent = Intent(context, EchoSessionService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, EchoSessionService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }
}
