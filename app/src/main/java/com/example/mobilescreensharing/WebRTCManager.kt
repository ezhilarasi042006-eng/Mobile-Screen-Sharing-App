package com.example.mobilescreensharing

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import org.json.JSONObject
import org.webrtc.*

class WebRTCManager(private val context: Context) {

    private val TAG = "WebRTCManager"
    private val eglBase = EglBase.create()
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var roomId: String = "share-room"
    private val statsHandler = Handler(Looper.getMainLooper())
    private var statsRunnable: Runnable? = null

    // Cached so a browser that opens the URL/joins the room *after* capture
    // has already started (and an offer/candidates already went out) still
    // gets a working connection, instead of an offer with no way to reach
    // the host. Candidates are gathered once, right after the offer/local
    // description is created, almost always *before* any viewer has joined
    // the room - so without this cache every one of the host's candidates
    // was being broadcast to zero listeners and permanently lost, which is
    // why negotiation always stalled and the connection was later torn down.
    private var lastOfferSdp: JSONObject? = null
    private val cachedIceCandidates = mutableListOf<JSONObject>()

    /** Must be called with the room ID before [startScreenCapture]. */
    fun setRoomId(id: String) {
        roomId = id
    }

    /**
     * Called when a browser viewer joins [roomId]. If we've already created
     * an offer (capture already running), resend it - and every ICE
     * candidate gathered so far - directly to the room so this newly
     * connected viewer isn't stuck waiting on signaling messages that were
     * broadcast before it existed.
     */
    fun onViewerJoined(joinedRoomId: String) {
        if (joinedRoomId != roomId) return
        lastOfferSdp?.let {
            Log.d(TAG, "[SIGNAL] Resending cached offer to late-joining viewer in room: $roomId")
            SignalingHub.sendOffer(roomId, it)
        }
        if (cachedIceCandidates.isNotEmpty()) {
            Log.d(TAG, "[SIGNAL] Resending ${cachedIceCandidates.size} cached ICE candidate(s) to late-joining viewer in room: $roomId")
            cachedIceCandidates.forEach { SignalingHub.sendCandidate(roomId, it) }
        }
    }

    fun initialize() {
        if (peerConnectionFactory != null) {
            Log.d(TAG, "Already initialized")
            return
        }

        try {
            Log.d(TAG, "Initializing WebRTC components...")
            val initOptions = PeerConnectionFactory.InitializationOptions.builder(context)
                .createInitializationOptions()
            PeerConnectionFactory.initialize(initOptions)

            val encoderFactory = DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)

            peerConnectionFactory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()

            surfaceTextureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
            Log.d(TAG, "WebRTC components initialized successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize WebRTCManager", e)
        }
    }

    fun startScreenCapture(captureIntent: Intent) {
        Log.d("WebRTC", "startScreenCapture called")
        if (videoCapturer != null) {
            Log.w(TAG, "startScreenCapture called but capturer is already running. Ignoring.")
            return
        }

        try {
            Log.d(TAG, "Setting up ScreenCapturerAndroid...")
            videoCapturer = ScreenCapturerAndroid(
                captureIntent,
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        super.onStop()
                        Log.e(TAG, "[MEDIA_PROJECTION] stopped by system/user")
                    }
                }
            )

            videoSource = peerConnectionFactory!!.createVideoSource(true)
            videoCapturer!!.initialize(
                surfaceTextureHelper,
                context,
                videoSource!!.capturerObserver
            )

            val metrics = DisplayMetrics()
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.defaultDisplay.getRealMetrics(metrics)

            Log.d(TAG, "Starting screen capture: 720x1280 @ 30fps")
            videoCapturer!!.startCapture(720, 1280, 30)
            Log.d(TAG, "[VIDEO] capturer started")
            Log.d(TAG, "[MEDIA_PROJECTION] active - screen capture running")

            videoTrack = peerConnectionFactory!!.createVideoTrack("VIDEO_TRACK_ID", videoSource)
            videoTrack?.setEnabled(true)
            Log.d(TAG, "[WEBRTC] Video track created, enabled=${videoTrack?.enabled()}")

            createPeerConnection()

            peerConnection?.addTrack(
                videoTrack,
                listOf("LOCAL_STREAM_ID")
            )
            Log.d(TAG, "[WEBRTC] Video track added to PeerConnection (Unified Plan)")

            Log.d(TAG, "Triggering initial Offer creation")

            createOffer()
            startStatsPolling()

        } catch (e: Exception) {
            Log.e(TAG, "Critical error in startScreenCapture: ${e.message}", e)
        }
    }

    /**
     * Polls RTCStatsReport every 2s. Logs outbound-rtp video stats (framesEncoded,
     * packetsSent, bytesSent) AND every candidate-pair with its resolved
     * candidateType (host/srflx/relay) and state. This is the decisive diagnostic:
     * if NO pair ever reaches "succeeded", and pairs stall at "in-progress"/"failed"
     * regardless of type, that points at a network/firewall block rather than a
     * codec or SDP problem.
     */
    private fun startStatsPolling() {
        statsRunnable?.let { statsHandler.removeCallbacks(it) }
        statsRunnable = object : Runnable {
            override fun run() {
                peerConnection?.getStats { report ->
                    val byId = report.statsMap
                    for (stats in byId.values) {
                        if (stats.type == "outbound-rtp" && stats.members["kind"] == "video") {
                            Log.d(
                                "WebRTCStats",
                                "[RTP] OUTBOUND VIDEO -> framesEncoded=${stats.members["framesEncoded"]} " +
                                        "packetsSent=${stats.members["packetsSent"]} " +
                                        "bytesSent=${stats.members["bytesSent"]} " +
                                        "frameWidth=${stats.members["frameWidth"]} " +
                                        "frameHeight=${stats.members["frameHeight"]} " +
                                        "codecId=${stats.members["codecId"]}"
                            )
                        }
                        if (stats.type == "candidate-pair") {
                            val localId = stats.members["localCandidateId"] as? String
                            val remoteId = stats.members["remoteCandidateId"] as? String
                            val localType = (byId[localId]?.members?.get("candidateType")) ?: "?"
                            val remoteType = (byId[remoteId]?.members?.get("candidateType")) ?: "?"
                            Log.d(
                                "WebRTCStats",
                                "[ICE] CANDIDATE PAIR -> state=${stats.members["state"]} " +
                                        "local=$localType remote=$remoteType " +
                                        "bytesSent=${stats.members["bytesSent"]} " +
                                        "requestsReceived=${stats.members["requestsReceived"]} " +
                                        "responsesReceived=${stats.members["responsesReceived"]}"
                            )
                        }
                    }
                }
                peerConnection?.let {
                    Log.d(
                        "WebRTCStats",
                        "[ICE] PC STATE -> ice=${it.iceConnectionState()} signaling=${it.signalingState()} gathering=${it.iceGatheringState()}"
                    )
                }
                statsHandler.postDelayed(this, 2000)
            }
        }
        statsHandler.postDelayed(statsRunnable!!, 2000)
    }

    private fun stopStatsPolling() {
        statsRunnable?.let { statsHandler.removeCallbacks(it) }
        statsRunnable = null
    }

    private fun createPeerConnection() {
        Log.d(TAG, "Creating PeerConnection...")
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.relay.metered.ca:80")
                .createIceServer(),

            PeerConnection.IceServer.builder("turn:global.relay.metered.ca:80")
                .setUsername("17b7cbdff4f88f7df9f78328")
                .setPassword("em4oSYqh33RtKvOu")
                .createIceServer(),

            PeerConnection.IceServer.builder("turn:global.relay.metered.ca:80?transport=tcp")
                .setUsername("17b7cbdff4f88f7df9f78328")
                .setPassword("em4oSYqh33RtKvOu")
                .createIceServer(),

            PeerConnection.IceServer.builder("turn:global.relay.metered.ca:443")
                .setUsername("17b7cbdff4f88f7df9f78328")
                .setPassword("em4oSYqh33RtKvOu")
                .createIceServer(),

            PeerConnection.IceServer.builder("turns:global.relay.metered.ca:443?transport=tcp")
                .setUsername("17b7cbdff4f88f7df9f78328")
                .setPassword("em4oSYqh33RtKvOu")
                .createIceServer()
        )
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // Keep gathering candidates for the life of the connection so a
            // relay (TURN) pair can still be found/promoted if the initial
            // host-candidate checks stall on this hotspot network.
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate?.let {
                    val type = when {
                        it.sdp.contains(" typ host") -> "host"
                        it.sdp.contains(" typ srflx") -> "srflx"
                        it.sdp.contains(" typ relay") -> "relay"
                        else -> "unknown"
                    }
                    Log.d(TAG, "[ICE] local candidate generated (type=$type): ${it.sdp}")
                    val candidateJson = JSONObject().apply {
                        put("sdpMid", it.sdpMid)
                        put("sdpMLineIndex", it.sdpMLineIndex)
                        put("candidate", it.sdp)
                    }
                    // Cache every candidate we generate, not just the offer,
                    // so a viewer that joins after this point (the common
                    // case, since gathering starts immediately after the
                    // offer is created) can still be sent the full set via
                    // onViewerJoined() instead of only ever seeing whichever
                    // candidates happened to be generated after they joined.
                    cachedIceCandidates.add(candidateJson)
                    SignalingHub.sendCandidate(roomId, candidateJson)
                    Log.d(TAG, "[SIGNAL] ICE candidate sent (type=$type)")
                }
            }

            override fun onRenegotiationNeeded() {
                Log.d(TAG, "onRenegotiationNeeded triggered - ignoring duplicate negotiation")
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "[ICE] state = $newState")
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                Log.d(TAG, "[ICE] PeerConnection (ICE+DTLS) state = $newState")
            }

            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {
                Log.d(TAG, "Signaling State Change: $newState")
            }

            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "ICE Gathering State: $p0")
            }
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
        })
        Log.d(TAG, "PeerConnection created successfully")
    }

    private fun createOffer() {
        Log.d(TAG, "[WEBRTC] createOffer")
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }

        peerConnection?.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp?.let {
                    peerConnection?.setLocalDescription(object : SdpObserver {
                        override fun onSetSuccess() {
                            Log.d(TAG, "[WEBRTC] setLocalDescription success")
                            val sdpJson = JSONObject().apply {
                                put("type", sdp.type.canonicalForm())
                                put("sdp", sdp.description)
                            }
                            lastOfferSdp = sdpJson
                            cachedIceCandidates.clear()
                            SignalingHub.sendOffer(roomId, sdpJson)
                            Log.d(TAG, "[SIGNAL] offer sent to room: $roomId")
                        }
                        override fun onCreateSuccess(p0: SessionDescription?) {}
                        override fun onCreateFailure(p0: String?) {
                            Log.e(TAG, "Failed to set local description: $p0")
                        }
                        override fun onSetFailure(p0: String?) {
                            Log.e(TAG, "Failed to set local description: $p0")
                        }
                    }, it)
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(p0: String?) {
                Log.e(TAG, "Failed to create offer: $p0")
            }
            override fun onSetFailure(p0: String?) {
                Log.e(TAG, "Failed to create offer (onSetFailure): $p0")
            }
        }, constraints)
    }

    fun handleAnswer(answerSdp: String) {
        Log.d(TAG, "[SIGNAL] answer received")
        val sdp = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        peerConnection?.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                Log.d(TAG, "[WEBRTC] setRemoteDescription success - negotiation complete, ICE checks should start")
            }
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {
                Log.e(TAG, "Failed to set remote description: $p0")
            }
            override fun onSetFailure(p0: String?) {
                Log.e(TAG, "Failed to set remote description: $p0")
            }
        }, sdp)
    }

    fun handleIceCandidate(candidate: IceCandidate) {
        Log.d(TAG, "[ICE] remote candidate received: ${candidate.sdp}")
        peerConnection?.addIceCandidate(candidate)
    }

    fun onDestroy() {
        Log.d(TAG, "onDestroy: Cleaning up WebRTC resources...")
        try {
            lastOfferSdp = null
            cachedIceCandidates.clear()
            stopStatsPolling()
            videoCapturer?.stopCapture()
            videoCapturer?.dispose()
            videoCapturer = null

            videoSource?.dispose()
            videoSource = null

            surfaceTextureHelper?.dispose()
            surfaceTextureHelper = null

            peerConnection?.close()
            peerConnection?.dispose()
            peerConnection = null

            peerConnectionFactory?.dispose()
            peerConnectionFactory = null

            eglBase.release()
            Log.d(TAG, "WebRTC resources released successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error during onDestroy cleanup: ${e.message}", e)
        }
    }
}