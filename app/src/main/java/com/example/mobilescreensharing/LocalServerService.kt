package com.example.mobilescreensharing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * Foreground service that owns the lifetime of [LocalWebServer].
 *
 * Started as soon as MainActivity launches - independent of screen capture -
 * so the phone starts serving the browser UI (and other LAN devices can
 * already open the URL) before the user taps "Start Screen Sharing". Running
 * it as a foreground service also keeps the embedded server alive if the
 * screen turns off or the app goes to the background, instead of being
 * killed like an ordinary background process.
 */
class LocalServerService : Service() {

    private val tag = "LocalServerService"
    private var server: LocalWebServer? = null

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "local_server"
        private const val NOTIFICATION_ID = 2

        // NanoHTTPD.SOCKET_READ_TIMEOUT (5s) is meant for ordinary HTTP
        // request parsing, but the same value also governs the raw socket
        // AFTER it's upgraded to a WebSocket. The signaling channel often
        // goes quiet for a few seconds while WebRTC negotiates ICE in the
        // background, and a 5s idle timeout was closing that WebSocket
        // mid-negotiation - which is what showed up client-side as
        // "Disconnected" a few seconds after "Receiving stream". Use a long
        // timeout instead so idle signaling connections stay open for the
        // life of a normal viewing session.
        private const val SOCKET_READ_TIMEOUT_MS = 24 * 60 * 60 * 1000 // 24 hours
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        showForegroundNotification()
        startServerIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // START_STICKY: if the system kills this service under memory
        // pressure, it's restarted and the local server comes back up.
        startServerIfNeeded()
        return START_STICKY
    }

    private fun startServerIfNeeded() {
        if (server != null) return
        val port = BuildConfig.SERVER_PORT
        try {
            val instance = LocalWebServer(applicationContext, port)
            instance.start(SOCKET_READ_TIMEOUT_MS, false)
            server = instance
            ServerState.isRunning = true
            ServerState.port = port
            ServerState.lastError = null
            Log.d(tag, "Local web server started on port $port")
        } catch (e: Exception) {
            Log.e(tag, "Failed to start local web server on port $port", e)
            ServerState.isRunning = false
            ServerState.lastError = e.message ?: "Failed to start server"
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Local Web Server",
                NotificationManager.IMPORTANCE_MIN
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun showForegroundNotification() {
        val notification: Notification = Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("Mobile Screen Sharing")
            .setContentText("Local web server running on port ${BuildConfig.SERVER_PORT}")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        Log.d(tag, "Stopping local web server")
        try {
            server?.stop()
        } catch (e: Exception) {
            Log.e(tag, "Error stopping local web server", e)
        }
        server = null
        SignalingHub.clear()
        ServerState.isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}