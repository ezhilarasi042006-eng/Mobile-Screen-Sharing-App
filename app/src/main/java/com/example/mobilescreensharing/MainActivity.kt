package com.example.mobilescreensharing

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val TAG = "MainActivity"
    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var roomIdInput: EditText
    private lateinit var localIpValue: TextView
    private lateinit var portValue: TextView
    private lateinit var urlValue: TextView
    private lateinit var serverStatusValue: TextView
    private var isSharingActive = false
    private var currentServerUrl: String? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val serverStatusPoller = object : Runnable {
        override fun run() {
            updateServerStatusDisplay()
            // Local server usually finishes starting within a few hundred ms
            // of the foreground service launching; keep checking briefly so
            // the UI flips from "Starting..." to "Running" on its own.
            if (!ServerState.isRunning) {
                uiHandler.postDelayed(this, 500)
            }
        }
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            if (!isGranted) {
                Log.e(TAG, "Notification permission denied")
                Toast.makeText(this, "Notification permission is required for screen sharing", Toast.LENGTH_SHORT).show()
            } else {
                Log.d(TAG, "Notification permission granted")
            }
        }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                Log.d(TAG, "Screen capture permission granted by user")
                startCaptureService(result.resultCode, result.data!!)
            } else {
                Log.e(TAG, "Screen capture permission denied or canceled by user")
                isSharingActive = false
                updateButtonUI()
                Toast.makeText(this, "Screen capture permission is required", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Log.d(TAG, "onCreate")

        checkPermissions()

        projectionManager = getSystemService(MediaProjectionManager::class.java)
        roomIdInput = findViewById(R.id.roomIdInput)
        localIpValue = findViewById(R.id.localIpValue)
        portValue = findViewById(R.id.portValue)
        urlValue = findViewById(R.id.urlValue)
        serverStatusValue = findViewById(R.id.serverStatusValue)

        updateIpAndUrlDisplay()
        startLocalServer()

        findViewById<Button>(R.id.btnCopyUrl).setOnClickListener {
            val url = currentServerUrl
            if (url == null) {
                Toast.makeText(this, "No local IP detected yet", Toast.LENGTH_SHORT).show()
            } else {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Screen Share URL", url))
                Toast.makeText(this, "URL copied", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnShare).setOnClickListener {
            if (!isSharingActive) {
                val roomId = roomIdInput.text.toString().trim()

                if (roomId.isEmpty()) {
                    Toast.makeText(this, "Enter a Room ID", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                Log.d(TAG, "Share button clicked - starting capture for room: $roomId")
                // No network round trip needed here: this phone IS the
                // signaling/web server now, so the Android host is
                // implicitly trusted/authorized for any room it names. Only
                // browser *viewers* go through the password gate.
                isSharingActive = true
                updateButtonUI()
                screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
            } else {
                Log.d(TAG, "Stop button clicked - Stopping screen share")
                stopCaptureService()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-check in case Wi-Fi/hotspot changed while the app was
        // backgrounded (a new network can mean a new local IP).
        updateIpAndUrlDisplay()
        uiHandler.removeCallbacks(serverStatusPoller)
        uiHandler.post(serverStatusPoller)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(serverStatusPoller)
    }

    /**
     * Starts the local web server (browser UI + WebSocket signaling) as a
     * foreground service. Runs independently of screen capture so the URL is
     * already reachable before the user taps "Start Screen Sharing".
     */
    private fun startLocalServer() {
        val intent = Intent(this, LocalServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun updateServerStatusDisplay() {
        serverStatusValue.text = when {
            ServerState.isRunning -> "\u25CF Server Running"
            ServerState.lastError != null -> "\u25CF Server Error: ${ServerState.lastError}"
            else -> "\u25CB Starting..."
        }
    }

    /**
     * Finds this device's current local IPv4 address (e.g. its Wi-Fi/hotspot
     * address) by enumerating network interfaces at runtime - never
     * hardcoded, since it changes between networks/hotspots.
     */
    private fun getLocalIpAddress(): String? = LocalWebServer.findLocalIpAddress()

    private fun updateIpAndUrlDisplay() {
        val ip = getLocalIpAddress()
        val port = BuildConfig.SERVER_PORT
        portValue.text = port.toString()

        if (ip != null) {
            localIpValue.text = ip
            val url = "http://$ip:$port"
            currentServerUrl = url
            urlValue.text = url
        } else {
            localIpValue.text = "Not available - check Wi-Fi/hotspot connection"
            urlValue.text = "Not available"
            currentServerUrl = null
        }
    }

    private fun startCaptureService(resultCode: Int, data: Intent) {
        Log.d(TAG, "Starting ScreenCaptureService")
        val roomId = roomIdInput.text.toString().trim().ifEmpty { "share-room" }
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra("resultCode", resultCode)
            putExtra("data", data)
            putExtra("roomId", roomId)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateButtonUI()
    }

    private fun stopCaptureService() {
        Log.d(TAG, "Stopping ScreenCaptureService")
        stopService(Intent(this, ScreenCaptureService::class.java))
        isSharingActive = false
        updateButtonUI()
    }

    private fun updateButtonUI() {
        val button = findViewById<Button>(R.id.btnShare)
        button.text = if (isSharingActive) "Stop Sharing" else "Start Screen Sharing"
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "Requesting POST_NOTIFICATIONS permission")
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
