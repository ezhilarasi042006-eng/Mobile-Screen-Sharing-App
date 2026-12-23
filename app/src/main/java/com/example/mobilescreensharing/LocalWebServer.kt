package com.example.mobilescreensharing

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.UUID

/**
 * Embedded HTTP + WebSocket server that turns this Android phone itself into
 * the local web server required by the LAN screen-sharing architecture:
 *
 *  - `GET /`, `/style.css`, `/script.js` -> serves the browser viewer page
 *    straight from this app's assets (folder `assets/www`). No laptop or
 *    Node.js process is involved.
 *  - `GET /ws` (Upgrade: websocket) -> the signaling channel used by the
 *    browser viewer: password auth, room join, SDP offer/answer, and ICE
 *    candidates. Bridges to [SignalingHub], which [WebRTCManager] (the
 *    Android host) also talks to in-process.
 *
 * Always binds to 0.0.0.0 (NanoHTTPD's default without a bind address), so
 * any device on the same Wi-Fi/LAN can reach it at
 * `http://<this phone's LAN IP>:<port>` - this class never hands out
 * localhost/127.0.0.1/10.0.2.2, since those addresses only resolve on this
 * device itself and would be meaningless to a second phone.
 */
class LocalWebServer(
    private val context: Context,
    port: Int
) : NanoWSD(port) {

    private val tag = "LocalWebServer"
    private val assetRoot = "www"

    override fun serve(session: IHTTPSession): Response {
        // Let NanoWSD's own serve() (super) fully own the WebSocket path:
        // it both detects a WebSocket upgrade request AND hands the raw
        // socket off into WebSocket-frame-reading mode after the handshake
        // - something that just returning a handshake Response ourselves
        // does not do. (That was the actual bug behind "Checking..." never
        // resolving: the handshake looked valid to the browser, so it never
        // errored/closed, but the server was never actually listening for
        // WebSocket frames afterwards, so 'browser-auth' went nowhere.)
        // We only step in with our own static-asset serving when NanoWSD's
        // serve() falls through to NanoHTTPD's default 404 - i.e. for every
        // ordinary (non-WebSocket) page/asset request.
        val response = super.serve(session)
        return if (response.status == Response.Status.NOT_FOUND) {
            serveAsset(session)
        } else {
            response
        }
    }

    private fun serveAsset(session: IHTTPSession): Response {
        var uri = session.uri ?: "/"
        if (uri == "/") uri = "/index.html"
        val assetPath = "$assetRoot$uri"

        return try {
            val stream = context.assets.open(assetPath)
            newChunkedResponse(Response.Status.OK, mimeTypeFor(uri), stream)
        } catch (e: IOException) {
            Log.w(tag, "Requested asset not found: $assetPath")
            newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found: $uri")
        }
    }

    private fun mimeTypeFor(uri: String): String = when {
        uri.endsWith(".html") -> "text/html"
        uri.endsWith(".css") -> "text/css"
        uri.endsWith(".js") -> "application/javascript"
        uri.endsWith(".json") -> "application/json"
        uri.endsWith(".png") -> "image/png"
        uri.endsWith(".ico") -> "image/x-icon"
        else -> "application/octet-stream"
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket {
        return BrowserWebSocket(handshake)
    }

    /** One instance per connected browser tab/viewer. */
    private inner class BrowserWebSocket(handshake: IHTTPSession) : WebSocket(handshake) {
        private val sessionId = UUID.randomUUID().toString()
        private var passwordAuthed = false
        private var joinedRoomId: String? = null

        override fun onOpen() {
            Log.d(tag, "[$sessionId] Browser WebSocket connected")
        }

        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) {
            Log.d(tag, "[$sessionId] Browser WebSocket closed (reason=$reason)")
            SignalingHub.onBrowserLeft(sessionId)
        }

        override fun onMessage(message: WebSocketFrame) {
            val text = message.textPayload ?: return
            try {
                val data = JSONObject(text)
                when (data.optString("type")) {
                    "browser-auth" -> handleAuth(data)
                    "join-room" -> handleJoinRoom(data)
                    "answer" -> handleAnswer(data)
                    "candidate" -> handleCandidate(data)
                    else -> Log.w(tag, "[$sessionId] Unknown message type: ${data.optString("type")}")
                }
            } catch (e: Exception) {
                Log.e(tag, "[$sessionId] Failed to handle message: $text", e)
            }
        }

        // Browser-only password gate. Checked here, server-side, against the
        // build-time BuildConfig.ROOM_PASSWORD - never sent to or stored in
        // the Android UI, and never echoed back in any message.
        private fun handleAuth(data: JSONObject) {
            val password = data.optString("password")
            if (password.isNotEmpty() && password == BuildConfig.ROOM_PASSWORD) {
                passwordAuthed = true
                Log.d(tag, "[$sessionId] Browser password accepted")
                sendJson(JSONObject().put("type", "browser-auth-success"))
            } else {
                Log.d(tag, "[$sessionId] Browser password rejected")
                sendJson(JSONObject().apply {
                    put("type", "browser-auth-failed")
                    put("message", "Invalid password")
                })
            }
        }

        private fun handleJoinRoom(data: JSONObject) {
            if (!passwordAuthed) {
                Log.w(tag, "[$sessionId] Rejected join-room from unauthenticated browser")
                sendJson(JSONObject().apply {
                    put("type", "room-auth-failed")
                    put("message", "Not authenticated")
                })
                return
            }
            val roomId = data.optString("roomId")
            if (roomId.isEmpty()) {
                sendJson(JSONObject().apply {
                    put("type", "room-auth-failed")
                    put("message", "Missing room ID")
                })
                return
            }
            joinedRoomId = roomId

            // Confirm the join to the browser FIRST, before notifying the
            // rest of the signaling pipeline. Previously this order was
            // reversed, so if anything downstream (e.g. resending a cached
            // WebRTC offer to a late-joining viewer) ever threw, the whole
            // onMessage() try/catch swallowed it silently and the browser
            // never received 'room-auth-success' at all - stuck forever on
            // "Joining room...". The join confirmation must not depend on
            // what happens afterward in the WebRTC signaling chain.
            sendJson(JSONObject().apply {
                put("type", "room-auth-success")
                put("roomId", roomId)
            })

            try {
                SignalingHub.onBrowserJoinedRoom(sessionId, roomId) { json -> trySend(json) }
            } catch (e: Exception) {
                Log.e(tag, "[$sessionId] Error notifying SignalingHub of room join", e)
            }
        }

        private fun handleAnswer(data: JSONObject) {
            val roomId = joinedRoomId ?: data.optString("roomId").ifEmpty { null } ?: return
            val sdp = data.optJSONObject("sdp")?.optString("sdp") ?: return
            SignalingHub.onAnswerFromBrowser(roomId, sdp)
        }

        private fun handleCandidate(data: JSONObject) {
            val roomId = joinedRoomId ?: data.optString("roomId").ifEmpty { null } ?: return
            val candidate = data.optJSONObject("candidate") ?: return
            SignalingHub.onCandidateFromBrowser(roomId, candidate)
        }

        private fun sendJson(json: JSONObject) = trySend(json.toString())

        private fun trySend(text: String) {
            try {
                send(text)
            } catch (e: IOException) {
                Log.e(tag, "[$sessionId] Failed to send message to browser", e)
            }
        }

        override fun onPong(pong: WebSocketFrame?) {
            // No-op: no application-level use for pong replies.
        }

        override fun onException(exception: IOException?) {
            Log.e(tag, "[$sessionId] WebSocket error", exception)
        }
    }

    companion object {
        /**
         * Finds this device's current local IPv4 address (its Wi-Fi/hotspot
         * address) by enumerating network interfaces at runtime - never
         * hardcoded, since it depends on the router/hotspot and can be
         * 192.168.x.x, 10.x.x.x, or 172.16-31.x.x.
         */
        fun findLocalIpAddress(): String? {
            try {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                for (networkInterface in interfaces) {
                    if (!networkInterface.isUp || networkInterface.isLoopback) continue
                    val addresses = Collections.list(networkInterface.inetAddresses)
                    for (address in addresses) {
                        if (address is Inet4Address && !address.isLoopbackAddress) {
                            return address.hostAddress
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("LocalWebServer", "Failed to determine local IP address", e)
            }
            return null
        }
    }
}