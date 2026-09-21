package com.wonder.remote.webrtc

import android.content.Context
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.google.gson.Gson
import com.wonder.remote.model.ControlMessage
import com.wonder.remote.model.DeviceStateNotification
import com.wonder.remote.service.TouchAccessibilityService
import org.json.JSONObject
import org.webrtc.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class WebRTCManager( 
    private val context: Context,
    private val mediaProjectionPermissionResultData: android.content.Intent
) : SignalingClient.SignalingListener {

    companion object {
        private const val TAG = "WebRTCManager"
        private const val VIDEO_WIDTH = 720
        private const val VIDEO_HEIGHT = 1280
        private const val VIDEO_FPS = 30
    }

    private val gson = Gson()
    // Bug 9 Fix: All WebRTC and UI operations must run on the main thread
    private val mainHandler = Handler(Looper.getMainLooper())
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: ScreenCapturerAndroid? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var signalingClient: SignalingClient? = null
    private var controlDataChannel: DataChannel? = null
    private var eglBase: EglBase? = null

    init {
        mainHandler.post {
            initPeerConnectionFactory()
        }
        observeSecurityState()
    }

    private fun initPeerConnectionFactory() {
        val options = PeerConnectionFactory.InitializationOptions.builder(context)
            .setEnableInternalTracer(false)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(options)

        // Hardware-accelerated H.264 encoder (Problem 4: Low latency, keeps phone cool)
        eglBase = EglBase.create()
        val encoderFactory = DefaultVideoEncoderFactory(
            eglBase!!.eglBaseContext,
            true, // enableIntelVp8Encoder
            true  // enableH264HighProfile
        )
        val decoderFactory = DefaultVideoDecoderFactory(eglBase!!.eglBaseContext)

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    fun startSession(pin: String, serverUrl: String) {
        signalingClient = SignalingClient(serverUrl, pin, this)
        signalingClient?.connect()
    }

    private fun setupVideoTrack() {
        val factory = peerConnectionFactory ?: return
        val egl = eglBase ?: EglBase.create().also { eglBase = it }

        videoCapturer = ScreenCapturerAndroid(mediaProjectionPermissionResultData, object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "MediaProjection stopped by OS.")
            }
        })

        val surfaceTextureHelper = SurfaceTextureHelper.create("ScreenCaptureThread", egl.eglBaseContext)
        videoSource = factory.createVideoSource(videoCapturer!!.isScreencast)
        videoCapturer!!.initialize(surfaceTextureHelper, context, videoSource!!.capturerObserver)
        
        // Calculate dynamic capture dimensions matching the device screen aspect ratio
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val (realWidth, realHeight) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }

        val targetWidth = 720
        val targetHeight = (((realHeight.toFloat() / realWidth.toFloat()) * targetWidth).toInt() / 2) * 2

        Log.i(TAG, "Device display: ${realWidth}x${realHeight} -> Proportional Capture: ${targetWidth}x${targetHeight} @ $VIDEO_FPS FPS")
        videoCapturer!!.startCapture(targetWidth, targetHeight, VIDEO_FPS)

        localVideoTrack = factory.createVideoTrack("ScreenVideoTrack", videoSource)
        localVideoTrack?.setEnabled(true)
    }

    private fun observeSecurityState() {
        // Problem 1: Send notification when FLAG_SECURE / protected window is opened
        TouchAccessibilityService.onSecureWindowStateChanged = { isSecure ->
            val payload = DeviceStateNotification(action = "FLAG_SECURE_STATE", isSecure = isSecure)
            sendDataChannelMessage(gson.toJson(payload))
        }
    }

    private fun sendDataChannelMessage(json: String) {
        controlDataChannel?.let { channel ->
            if (channel.state() == DataChannel.State.OPEN) {
                val buffer = DataChannel.Buffer(
                    ByteBuffer.wrap(json.toByteArray(StandardCharsets.UTF_8)),
                    false
                )
                channel.send(buffer)
            }
        }
    }

    // Signaling Callbacks — these arrive on OkHttp background threads

    override fun onRegistered(pin: String) {
        Log.i(TAG, "Phone registered with PIN: $pin")
    }

    override fun onConnectionRequested(clientIp: String, userAgent: String) {
        // Auto-accept if initiated from trusted UI flow
        signalingClient?.sendConnectionApproval(true)
    }

    override fun onReadyForWebRTC(iceServersJson: String) {
        // Bug 9 Fix: WebRTC peer connection setup must run on main thread
        mainHandler.post {
            setupPeerConnection()
        }
    }

    private fun setupPeerConnection() {
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                val json = JSONObject().apply {
                    put("sdpMid", candidate.sdpMid)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                    put("candidate", candidate.sdp)
                }
                signalingClient?.sendIceCandidate(json)
            }

            override fun onDataChannel(dataChannel: DataChannel) {
                controlDataChannel = dataChannel
                dataChannel.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) {}
                    override fun onStateChange() {
                        Log.i(TAG, "DataChannel state: ${dataChannel.state()}")
                        if (dataChannel.state() == DataChannel.State.OPEN) {
                            try {
                                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                                val (realWidth, realHeight) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    val b = wm.currentWindowMetrics.bounds
                                    Pair(b.width(), b.height())
                                } else {
                                    val dm = DisplayMetrics()
                                    @Suppress("DEPRECATION")
                                    wm.defaultDisplay.getRealMetrics(dm)
                                    Pair(dm.widthPixels, dm.heightPixels)
                                }
                                val payload = DeviceStateNotification(
                                    action = "DISPLAY_ORIENTATION",
                                    orientation = "PORTRAIT",
                                    width = realWidth,
                                    height = realHeight
                                )
                                sendDataChannelMessage(gson.toJson(payload))
                            } catch (e: Exception) {
                                Log.w(TAG, "Could not send DISPLAY_ORIENTATION: ${e.message}")
                            }
                        }
                    }

                    override fun onMessage(buffer: DataChannel.Buffer) {
                        val bytes = ByteArray(buffer.data.remaining())
                        buffer.data.get(bytes)
                        val messageStr = String(bytes, StandardCharsets.UTF_8)
                        // Bug 10 Fix: Dispatch touch commands to main thread for AccessibilityService
                        mainHandler.post {
                            handleIncomingControlMessage(messageStr)
                        }
                    }
                })
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        })

        setupVideoTrack()
        localVideoTrack?.let {
            val sender = peerConnection?.addTrack(it, listOf("ARDAMS"))
            sender?.let { s ->
                try {
                    val params = s.parameters
                    params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                    s.parameters = params
                } catch (e: Exception) {
                    Log.w(TAG, "Could not set MAINTAIN_FRAMERATE on video sender: ${e.message}")
                }
            }
        }
    }

    override fun onOfferReceived(sdp: String) {
        // Bug 9 Fix: SDP handling must run on main thread
        mainHandler.post {
            peerConnection?.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription?) {}
                override fun onSetSuccess() {
                    // Create Answer
                    val constraints = MediaConstraints()
                    peerConnection?.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(answerDesc: SessionDescription?) {
                            answerDesc?.let {
                                peerConnection?.setLocalDescription(object : SdpObserver {
                                    override fun onCreateSuccess(p0: SessionDescription?) {}
                                    override fun onSetSuccess() {
                                        signalingClient?.sendAnswer(it.description)
                                    }
                                    override fun onCreateFailure(p0: String?) {
                                        Log.e(TAG, "setLocalDescription create failure: $p0")
                                    }
                                    override fun onSetFailure(p0: String?) {
                                        Log.e(TAG, "setLocalDescription set failure: $p0")
                                    }
                                }, it)
                            }
                        }
                        override fun onSetSuccess() {}
                        override fun onCreateFailure(p0: String?) {
                            Log.e(TAG, "createAnswer failure: $p0")
                        }
                        override fun onSetFailure(p0: String?) {
                            Log.e(TAG, "createAnswer setFailure: $p0")
                        }
                    }, constraints)
                }
                override fun onCreateFailure(p0: String?) {
                    Log.e(TAG, "setRemoteDescription createFailure: $p0")
                }
                override fun onSetFailure(p0: String?) {
                    Log.e(TAG, "setRemoteDescription setFailure: $p0")
                }
            }, SessionDescription(SessionDescription.Type.OFFER, sdp))
        }
    }

    override fun onIceCandidateReceived(candidate: JSONObject) {
        // Bug 9 Fix: ICE candidate addition on main thread
        mainHandler.post {
            val iceCandidate = IceCandidate(
                candidate.optString("sdpMid"),
                candidate.optInt("sdpMLineIndex"),
                candidate.optString("candidate")
            )
            peerConnection?.addIceCandidate(iceCandidate)
        }
    }

    /**
     * Executes incoming touch, drag, and key commands from laptop.
     * Bug 10 Fix: Always called on main thread via mainHandler.post in onMessage.
     */
    private fun handleIncomingControlMessage(jsonStr: String) {
        try {
            val cmd = gson.fromJson(jsonStr, ControlMessage::class.java)
            val service = TouchAccessibilityService.instance

            if (service == null) {
                Log.w(TAG, "TouchAccessibilityService not active, ignoring control: ${cmd.action}")
                return
            }

            when (cmd.action) {
                "TAP", "TOUCH_UP" -> {
                    val tapX = cmd.x ?: cmd.startX
                    val tapY = cmd.y ?: cmd.startY
                    if (tapX != null && tapY != null) {
                        service.performTap(tapX, tapY)
                    }
                }
                "SWIPE" -> {
                    if (cmd.startX != null && cmd.startY != null && cmd.endX != null && cmd.endY != null) {
                        service.performSwipe(cmd.startX, cmd.startY, cmd.endX, cmd.endY, cmd.duration ?: 240L)
                    }
                }
                "SWIPE_LEFT" -> {
                    // Page turn to NEXT screen (finger moves right to left across safe empty wallpaper space)
                    val swipeY = cmd.y ?: 0.72f
                    service.performSwipe(0.86f, swipeY, 0.14f, swipeY, 280L)
                }
                "SWIPE_RIGHT" -> {
                    // Page turn to PREVIOUS screen (finger moves left to right across safe empty wallpaper space)
                    val swipeY = cmd.y ?: 0.72f
                    service.performSwipe(0.14f, swipeY, 0.86f, swipeY, 280L)
                }
                "GLOBAL_ACTION" -> {
                    cmd.key?.let { service.performGlobalKeyAction(it) }
                }
                "INPUT_TEXT" -> {
                    cmd.text?.let { service.injectText(it) }
                }
                "SCROLL_UP" -> {
                    val x = cmd.x ?: 0.50f
                    val y = cmd.y ?: 0.50f
                    service.performSwipe(x, y, x, (y + 0.25f).coerceAtMost(0.95f), 200L)
                }
                "SCROLL_DOWN" -> {
                    val x = cmd.x ?: 0.50f
                    val y = cmd.y ?: 0.50f
                    service.performSwipe(x, y, x, (y - 0.25f).coerceAtLeast(0.05f), 200L)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling control message", e)
        }
    }

    override fun onPeerDisconnected() {
        Log.i(TAG, "Laptop peer disconnected.")
    }

    override fun onError(message: String) {
        Log.e(TAG, "WebRTC error: $message")
    }

    fun dispose() {
        try {
            videoCapturer?.stopCapture()
            videoCapturer?.dispose()
            videoSource?.dispose()
            localVideoTrack?.dispose()
            controlDataChannel?.close()
            peerConnection?.close()
            peerConnectionFactory?.dispose()
            eglBase?.release()
            signalingClient?.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "Error during WebRTC dispose", e)
        }
    }
}
