package com.example.mobilescreensharing

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import org.webrtc.IceCandidate
import org.json.JSONObject

class ScreenCaptureService : Service() {

    private val TAG = "ScreenCaptureService"
    private var webRTCManager: WebRTCManager? = null
    private var isServiceStarted = false

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "screen_share", "Screen Sharing",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand received")

        if (intent == null) {
            Log.e(TAG, "Intent is null, stopping service")
            stopSelf()
            return START_NOT_STICKY
        }

        // 1. Mandatory for Android 14+: startForeground MUST be called immediately in onStartCommand
        showNotification()

        val data: Intent? = intent.getParcelableExtra("data")
        val roomId: String = intent.getStringExtra("roomId") ?: "share-room"

        if (!isServiceStarted && data != null) {
            Log.d(TAG, "Initializing screen capture for the first time")
            isServiceStarted = true

            try {
                webRTCManager = WebRTCManager(this)
                webRTCManager?.initialize()
                webRTCManager?.setRoomId(roomId)
                setupSignaling()

                Log.d(TAG, "Requesting WebRTCManager to start screen capture for room: $roomId")
                webRTCManager?.startScreenCapture(data)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start capture: ${e.message}", e)
                stopSelf()
            }
        } else if (isServiceStarted) {
            Log.d(TAG, "Service already started and capturing. Ignoring duplicate intent.")
        } else {
            Log.e(TAG, "No data extra found in intent, cannot start capture")
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun showNotification() {
        Log.d(TAG, "Showing foreground notification")
        val notification = Notification.Builder(this, "screen_share")
            .setContentTitle("Screen Sharing")
            .setContentText("Capturing and streaming your screen live")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    /**
     * Registers this service with [SignalingHub] as the host listener, so
     * browser-originated answer/candidate/join messages coming in through
     * the embedded [LocalWebServer] reach [WebRTCManager] directly - no
     * Socket.IO client or laptop-run server involved anymore.
     */
    private fun setupSignaling() {
        Log.d(TAG, "Registering SignalingHub host listener for 'answer'/'candidate'/'join'")

        SignalingHub.setHostListener(object : SignalingHub.HostListener {
            override fun onBrowserJoined(roomId: String) {
                try {
                    Log.d(TAG, "[SIGNAL] browser joined room: $roomId")
                    webRTCManager?.onViewerJoined(roomId)
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling browser join for room: $roomId", e)
                }
            }

            override fun onAnswer(roomId: String, sdp: String) {
                try {
                    Log.d(TAG, "[SIGNAL] answer received via local server")
                    webRTCManager?.handleAnswer(sdp)
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling 'answer' message", e)
                }
            }

            override fun onIceCandidate(roomId: String, candidate: JSONObject) {
                try {
                    Log.d(TAG, "[SIGNAL] candidate received via local server")
                    val ice = IceCandidate(
                        candidate.getString("sdpMid"),
                        candidate.getInt("sdpMLineIndex"),
                        candidate.getString("candidate")
                    )
                    webRTCManager?.handleIceCandidate(ice)
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling 'candidate' message", e)
                }
            }
        })
    }

    override fun onDestroy() {
        Log.d(TAG, "Service onDestroy")
        SignalingHub.setHostListener(null)
        webRTCManager?.onDestroy()
        isServiceStarted = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        Log.d(TAG, "Service onBind")
        return null
    }
}