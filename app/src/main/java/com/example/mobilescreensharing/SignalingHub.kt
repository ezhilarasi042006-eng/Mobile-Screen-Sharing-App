package com.example.mobilescreensharing

import android.util.Log
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process signaling bridge between the embedded [LocalWebServer] (which
 * speaks WebSocket to browser viewers on the LAN) and [WebRTCManager] (the
 * Android host, running in [ScreenCaptureService]).
 *
 * This replaces the old design where the Android app was itself a Socket.IO
 * *client* talking to a laptop-run Node.js signaling server. Now the phone
 * IS the server, so host <-> browser signaling messages never need to leave
 * the process - they're just method calls routed through this singleton.
 */
object SignalingHub {
    private const val TAG = "SignalingHub"

    fun interface Sender {
        fun send(json: String)
    }

    /** Implemented by the Android host (see ScreenCaptureService) to react to browser messages. */
    interface HostListener {
        /** A browser viewer joined [roomId] (passed the password gate first). */
        fun onBrowserJoined(roomId: String)

        /** A browser viewer sent back an SDP answer for [roomId]. */
        fun onAnswer(roomId: String, sdp: String)

        /** A browser viewer sent an ICE candidate for [roomId]. */
        fun onIceCandidate(roomId: String, candidate: JSONObject)
    }

    private data class BrowserSession(val roomId: String, val sender: Sender)

    // WebSocket session id -> the room it joined + a callback to push JSON to it.
    private val sessions = ConcurrentHashMap<String, BrowserSession>()

    @Volatile
    private var hostListener: HostListener? = null

    fun setHostListener(listener: HostListener?) {
        hostListener = listener
    }

    // --- Called by LocalWebServer on behalf of a connected browser socket ---

    fun onBrowserJoinedRoom(sessionId: String, roomId: String, sender: Sender) {
        sessions[sessionId] = BrowserSession(roomId, sender)
        Log.d(TAG, "Browser session $sessionId joined room '$roomId' (${sessions.size} total)")
        hostListener?.onBrowserJoined(roomId)
    }

    fun onBrowserLeft(sessionId: String) {
        sessions.remove(sessionId)?.let {
            Log.d(TAG, "Browser session $sessionId left room '${it.roomId}'")
        }
    }

    fun onAnswerFromBrowser(roomId: String, sdp: String) {
        Log.d(TAG, "[SIGNAL] answer received for room '$roomId'")
        hostListener?.onAnswer(roomId, sdp)
    }

    fun onCandidateFromBrowser(roomId: String, candidate: JSONObject) {
        Log.d(TAG, "[SIGNAL] candidate received for room '$roomId'")
        hostListener?.onIceCandidate(roomId, candidate)
    }

    // --- Called by WebRTCManager (the host) to reach connected browsers ---

    fun sendOffer(roomId: String, sdp: JSONObject) {
        broadcastToRoom(roomId, JSONObject().apply {
            put("type", "offer")
            put("sdp", sdp)
        })
    }

    fun sendCandidate(roomId: String, candidate: JSONObject) {
        broadcastToRoom(roomId, JSONObject().apply {
            put("type", "candidate")
            put("candidate", candidate)
        })
    }

    /** True if at least one browser is currently connected to this room. */
    fun hasViewers(roomId: String): Boolean = sessions.values.any { it.roomId == roomId }

    private fun broadcastToRoom(roomId: String, message: JSONObject) {
        val payload = message.toString()
        var delivered = 0
        for (session in sessions.values) {
            if (session.roomId == roomId) {
                try {
                    session.sender.send(payload)
                    delivered++
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to deliver '${message.optString("type")}' to a browser session", e)
                }
            }
        }
        Log.d(TAG, "[SIGNAL] broadcast '${message.optString("type")}' to $delivered viewer(s) in room '$roomId'")
    }

    /** Clears all viewer sessions - call when the local server stops. */
    fun clear() {
        sessions.clear()
    }
}
