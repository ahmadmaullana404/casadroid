package com.pocketserver.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import fi.iki.elonen.NanoHTTPD
import java.util.Locale

class ServerForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.pocketserver.host.START"
        const val ACTION_STOP = "com.pocketserver.host.STOP"
        const val CHANNEL_ID = "pocket_server_channel"
        const val NOTIF_ID = 101
    }

    private var server: LocalHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServerInternal()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                createNotificationChannel()
                val ip = getLocalIpAddress()
                startForeground(NOTIF_ID, buildNotification("Server aktif di http://$ip:8080"))
                startServerInternal()
                return START_STICKY
            }
        }
    }

    private fun startServerInternal() {
        if (server == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketServer:WakeLock").apply {
                acquire(24 * 60 * 60 * 1000L)
            }
            server = LocalHttpServer(this, 8080).apply {
                start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            }
        }
    }

    private fun stopServerInternal() {
        server?.stop()
        server = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun getLocalIpAddress(): String {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ipInt = wm.connectionInfo?.ipAddress ?: 0
        if (ipInt == 0) return "127.0.0.1"
        return String.format(
            Locale.US,
            "%d.%d.%d.%d",
            ipInt and 0xff,
            ipInt shr 8 and 0xff,
            ipInt shr 16 and 0xff,
            ipInt shr 24 and 0xff
        )
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PocketServer Host")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "PocketServer Service", NotificationManager.IMPORTANCE_LOW)
            mgr.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        stopServerInternal()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
