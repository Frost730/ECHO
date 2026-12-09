package com.echo.offlinecommunications.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.echo.offlinecommunications.R

class EchoApplication : Application() {
    lateinit var container: EchoContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = EchoContainer(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val sessionChannel = NotificationChannel(
            CHANNEL_SESSION,
            getString(R.string.notification_channel_session_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_session_desc)
            setShowBadge(false)
        }

        val sosChannel = NotificationChannel(
            CHANNEL_SOS,
            getString(R.string.notification_channel_sos_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.notification_channel_sos_desc)
            enableVibration(true)
        }

        manager.createNotificationChannel(sessionChannel)
        manager.createNotificationChannel(sosChannel)
    }

    companion object {
        const val CHANNEL_SESSION = "echo_radio_session"
        const val CHANNEL_SOS = "echo_sos_alerts"
    }
}
