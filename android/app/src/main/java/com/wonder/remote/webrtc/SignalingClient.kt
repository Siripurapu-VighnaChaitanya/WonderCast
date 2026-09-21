package com.wonder.remote.webrtc

import android.util.Log
import okhttp3.*
import org.json.JSONObject

class SignalingClient(
    private val serverBaseUrl: String,
    private val pin: String,
    private val listener: SignalingListener
) {
    companion object {
        private const val TAG = "SignalingClient"
    }

    interface SignalingListener {
        fun onRegistered(pin: String)
        fun onConnectionRequested(clientIp: String, userAgent: String)
        fun onReadyForWebRTC(iceServersJson: String)
        fun onOfferReceived(sdp: String)
        fun onIceCandidateReceived(candidate: JSONObject)
        fun onPeerDisconnected()
        fun onError(message: String)
    }

    private val client = OkHttpClient.Builder().build()
    private var webSocket: WebSocket? = null

    fun connect() {
        try {
            val cleanPin = pin.replace("-", "").trim()
            var cleanBase = serverBaseUrl.trim().replace("\r", "").replace("\n", "").trimEnd('/')
            if (!cleanBase.startsWith("ws://") && !cleanBase.startsWith("wss://")) {
                if (cleanBase.startsWith("http://")) {
                    cleanBase = "ws://" + cleanBase.removePrefix("http://")
                } else if (cleanBase.startsWith("https://")) {
                    cleanBase = "wss://" + cleanBase.removePrefix("https://")
                } else {
                    cleanBase = "ws://$cleanBase"
                }
            }
            val wsUrl = "$cleanBase/ws/$cleanPin/phone"

            val request = Request.Builder().url(wsUrl).build()
            webSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "Connected to FastAPI signaling server.")
                }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "registered" -> listener.onRegistered(json.optString("pin"))
                        "connection_requested" -> {
                            listener.onConnectionRequested(
                                json.optString("clientIp", "Laptop"),
                                json.optString("userAgent", "Web Browser")
                            )
                        }
                        "ready_for_webrtc" -> {
                            listener.onReadyForWebRTC(json.optString("iceServers"))
                        }
                        "sdp_offer" -> {
                            listener.onOfferReceived(json.optString("sdp"))
                        }
                        "ice_candidate" -> {
                            listener.onIceCandidateReceived(json.optJSONObject("candidate") ?: JSONObject())
                        }
                        "peer_disconnected" -> listener.onPeerDisconnected()
                        "error" -> listener.onError(json.optString("message"))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing signaling JSON", e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "Signaling failure: ${t.message}")
                listener.onError("Connection failed: ${t.message}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "Signaling closed: $reason")
            }
        })
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to connect to signaling server: ${e.message}", e)
            listener.onError("Connection error: ${e.message}")
        }
    }

    fun sendConnectionApproval(accepted: Boolean) {
        val payload = JSONObject().apply {
            put("type", "connection_response")
            put("accepted", accepted)
        }
        webSocket?.send(payload.toString())
    }

    fun sendAnswer(sdp: String) {
        val payload = JSONObject().apply {
            put("type", "sdp_answer")
            put("sdp", sdp)
        }
        webSocket?.send(payload.toString())
    }

    fun sendIceCandidate(candidate: JSONObject) {
        val payload = JSONObject().apply {
            put("type", "ice_candidate")
            put("candidate", candidate)
        }
        webSocket?.send(payload.toString())
    }

    fun disconnect() {
        webSocket?.close(1000, "User disconnect")
        webSocket = null
    }
}
