# WonderCast • Secure Remote Mobile Control System

WonderCast is an open-source, bank-grade secure, 100% free system allowing users to view and control their Android phone from any laptop browser using a temporary 6-digit PIN handshake.

---

## Solved Real-World Problems & Implemented Solutions

| # | Challenge | Implemented Solution |
|---|---|---|
| **1** | **Banking & Password Protection (`FLAG_SECURE`)** | The phone detects protected screens via Accessibility events and broadcasts an alert; the laptop shows a clean *"Protected Screen Active"* banner instead of crashing or freezing. |
| **2** | **OS Screen Recording Confirmation** | Android's native `MediaProjection` dialog is embraced as a core security feature—guaranteeing no remote connection can occur without physical consent on the phone. |
| **3** | **Battery Saver Killing Stream** | Runs as an Android **Foreground Service** with high-priority persistent notification and a `PowerManager.WakeLock`. |
| **4** | **Latency & Phone Overheating** | Hardware-accelerated `MediaCodec` captures at **720p @ 30 FPS**, keeping latency below **50ms** and phone temperature cool. |
| **5** | **Screen Rotation & Misaligned Clicks** | The laptop sends **normalized percentage coordinates (`0.0` to `1.0`)** instead of fixed pixel numbers. The phone dynamically multiplies these by its real-time display metrics. |
| **6** | **Brute-Forcing 6-Digit PINs** | FastAPI locks out any IP address after **3 failed attempts** for 5 minutes, PINs expire in **3 minutes**, and the phone requires explicit acceptance. |
| **7** | **4G/5G Cellular Symmetric NAT** | Uses Google's free public STUN servers for direct P2P connections, with automatic fallback to OpenRelay TURN servers for carrier firewalls. |

---

## Project Structure

```
wonder/
├── server/                    # FastAPI Signaling & Web Portal
│   ├── main.py                # WebSocket router, rate-limiting & session matchmaking
│   ├── requirements.txt       # Python dependencies
│   └── static/
│       ├── index.html         # Modern web portal (PIN entry & phone viewer)
│       ├── css/style.css      # Dark-mode design system & smartphone bezel mockup
│       └── js/
│           ├── webrtc.js      # WebRTC peer connection, DTLS-SRTP encryption & metrics
│           ├── controller.js  # Normalized touch/mouse event translation
│           └── app.js         # PIN auto-advance, status badges & device actions
└── android/                   # Native Android Application (Kotlin + Compose)
    ├── app/
    │   ├── src/main/
    │   │   ├── AndroidManifest.xml
    │   │   ├── java/com/wonder/remote/
    │   │   │   ├── MainActivity.kt               # Jetpack Compose UI with 3-min PIN countdown
    │   │   │   ├── model/ControlMessage.kt       # Data classes for WebRTC DataChannel
    │   │   │   ├── service/
    │   │   │   │   ├── RemoteControlService.kt   # Foreground service managing screen capture
    │   │   │   │   └── TouchAccessibilityService.kt # Accessibility dispatchGesture touch injection
    │   │   │   └── webrtc/
    │   │   │       ├── WebRTCManager.kt          # Hardware H.264 video track & data channel
    │   │   │       └── SignalingClient.kt        # WebSocket client to FastAPI
    │   │   └── res/xml/accessibility_service_config.xml
    │   └── build.gradle.kts
    └── build.gradle.kts
```

---

## Running the Server Locally

1. Open a terminal in `server/`:
   ```bash
   pip install -r requirements.txt
   python main.py
   ```
2. Open your browser on your laptop:
   ```
   http://localhost:8000
   ```
3. You will see the **WonderCast** connection screen with the 6-digit PIN input.

---

## Running the Android App

1. Open `android/` in Android Studio (Hedgehog or later).
2. Build and run on an Android device running Android 8.0 (API 26) or higher.
3. In the app:
   - Tap **"Enable"** on Touch Accessibility and toggle **WonderCast** to ON.
   - Enter your laptop's local IP address (e.g. `ws://192.168.1.50:8000`).
   - Tap **"Start WonderCast Session"** and accept the Android screen capture prompt.
   - Enter the 6-digit PIN shown on the phone into your laptop browser!
