/**
 * Main Web Application Logic
 * Coordinates PIN input, signaling WebSocket, UI state transitions, and device controls.
 */

document.addEventListener("DOMContentLoaded", () => {
  // DOM Elements
  const pinInputs = document.querySelectorAll(".pin-digit");
  const pinForm = document.getElementById("pinForm");
  const connectBtn = document.getElementById("connectBtn");
  const pinError = document.getElementById("pinErrorMessage");
  
  const statusBadge = document.getElementById("connectionStatusBadge");
  const statusText = document.getElementById("statusText");

  const pinEntryView = document.getElementById("pinEntryView");
  const remoteControlView = document.getElementById("remoteControlView");
  const remoteVideo = document.getElementById("remoteVideo");
  const touchSurface = document.getElementById("touchSurface");
  const touchRipple = document.getElementById("touchRipple");
  const flagSecureOverlay = document.getElementById("flagSecureOverlay");
  const toastContainer = document.getElementById("toastContainer");

  const metricLatency = document.getElementById("metricLatency");
  const metricFps = document.getElementById("metricFps");

  // Nav buttons & Quick Settings
  const btnBack = document.getElementById("btnBack");
  const btnHome = document.getElementById("btnHome");
  const btnRecents = document.getElementById("btnRecents");
  const btnPrevPage = document.getElementById("btnPrevPage");
  const btnNextPage = document.getElementById("btnNextPage");
  const btnScrollUp = document.getElementById("btnScrollUp");
  const btnScrollDown = document.getElementById("btnScrollDown");
  const btnQuickSettings = document.getElementById("btnQuickSettings");
  const btnNotifications = document.getElementById("btnNotifications");
  const btnVolUp = document.getElementById("btnVolUp");
  const btnVolDown = document.getElementById("btnVolDown");
  const btnPower = document.getElementById("btnPower");

  // Top Floating Bar Buttons
  const btnQuickSettingsTop = document.getElementById("btnQuickSettingsTop");
  const btnNotificationsTop = document.getElementById("btnNotificationsTop");
  const btnPowerTop = document.getElementById("btnPowerTop");

  // Floating Dock Buttons (Direct under phone)
  const btnPrevPageDock = document.getElementById("btnPrevPageDock");
  const btnNextPageDock = document.getElementById("btnNextPageDock");
  const btnRecentsBottom = document.getElementById("btnRecentsBottom");
  const btnHomeBottom = document.getElementById("btnHomeBottom");
  const btnBackBottom = document.getElementById("btnBackBottom");

  const quickTextInput = document.getElementById("quickTextInput");
  const btnSendText = document.getElementById("btnSendText");
  const btnDisconnect = document.getElementById("btnDisconnect");

  let ws = null;
  let webrtc = null;
  let controller = null;
  let currentPin = "";
  let isConnecting = false; // Bug 7 Fix: Guard against double-connect

  // -----------------------------------------------------------
  // 1. PIN Input Handling (Auto-focus & Paste support)
  // -----------------------------------------------------------
  pinInputs.forEach((input, index) => {
    input.addEventListener("input", (e) => {
      // Bug 6 Fix: Renamed from `val` (reserved word) to `digit`
      const digit = e.target.value.replace(/[^0-9]/g, "");
      e.target.value = digit;

      if (digit && index < pinInputs.length - 1) {
        pinInputs[index + 1].focus();
      }
      checkAutoSubmit();
    });

    input.addEventListener("keydown", (e) => {
      if (e.key === "Backspace" && !e.target.value && index > 0) {
        pinInputs[index - 1].focus();
      }
    });

    input.addEventListener("paste", (e) => {
      e.preventDefault();
      const pasted = (e.clipboardData || window.clipboardData).getData("text").replace(/[^0-9]/g, "");
      if (pasted.length >= 6) {
        pinInputs.forEach((inp, idx) => {
          inp.value = pasted[idx] || "";
        });
        pinInputs[pinInputs.length - 1].focus();
        checkAutoSubmit();
      }
    });
  });

  function getEnteredPin() {
    let pin = "";
    pinInputs.forEach((inp) => { pin += inp.value; });
    return pin.trim();
  }

  function checkAutoSubmit() {
    const pin = getEnteredPin();
    // Bug 7 Fix: Don't auto-submit if already connecting
    if (pin.length === 6 && !isConnecting) {
      startConnection(pin);
    }
  }

  pinForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const pin = getEnteredPin();
    if (pin.length === 6 && !isConnecting) {
      startConnection(pin);
    } else if (pin.length !== 6) {
      showError("Please enter all 6 digits of the code.");
    }
  });

  // -----------------------------------------------------------
  // 2. UI Status and Notification Helpers
  // -----------------------------------------------------------
  function setStatus(state, label) {
    statusBadge.className = `status-badge status-${state}`;
    statusText.textContent = label;
  }

  function showError(msg) {
    pinError.textContent = msg;
    pinError.classList.remove("hidden");
    connectBtn.disabled = false;
    isConnecting = false;
    connectBtn.querySelector(".btn-text").textContent = "Connect Device";
  }

  function clearError() {
    pinError.classList.add("hidden");
    pinError.textContent = "";
  }

  function showToast(text, duration = 3000) {
    const toast = document.createElement("div");
    toast.className = "toast";
    toast.textContent = text;
    toastContainer.appendChild(toast);
    setTimeout(() => {
      toast.remove();
    }, duration);
  }

  // -----------------------------------------------------------
  // 3. Signaling & Handshake
  // -----------------------------------------------------------
  function startConnection(pin) {
    // Bug 7 Fix: Prevent double-connect
    if (isConnecting) return;
    isConnecting = true;

    clearError();
    currentPin = pin;
    connectBtn.disabled = true;
    connectBtn.querySelector(".btn-text").textContent = "Connecting...";
    setStatus("connecting", "Connecting to Hub...");

    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    const wsUrl = `${protocol}//${window.location.host}/ws/${pin}/laptop`;

    // Close any previous WebSocket cleanly
    if (ws) {
      try { ws.close(); } catch (e) { /* ignore */ }
      ws = null;
    }

    try {
      ws = new WebSocket(wsUrl);
    } catch (err) {
      showError("Failed to open WebSocket connection.");
      return;
    }

    ws.onopen = () => {
      console.log("[Signaling] Connected to server.");
      setStatus("connecting", "Matching with Phone...");
    };

    ws.onmessage = async (event) => {
      try {
        const msg = JSON.parse(event.data);
        handleSignalingMessage(msg);
      } catch (err) {
        console.error("[Signaling] Error parsing message:", err);
      }
    };

    ws.onerror = () => {
      showError("Signaling error. Check your network connection.");
      setStatus("error", "Network Error");
    };

    ws.onclose = () => {
      console.log("[Signaling] Disconnected.");
    };
  }

  async function handleSignalingMessage(msg) {
    console.log("[Signaling] Incoming:", msg.type);

    switch (msg.type) {
      case "error":
        showError(msg.message || "Connection failed.");
        setStatus("error", "Rejected");
        if (ws) ws.close();
        break;

      case "waiting_for_phone":
        setStatus("connecting", "Waiting for Phone to Join...");
        break;

      case "phone_ready":
        setStatus("connecting", "Requesting Approval...");
        break;

      case "waiting_for_approval":
        setStatus("connecting", msg.message || "Waiting for Phone Approval...");
        break;

      case "connection_denied":
        showError("The phone declined the connection request.");
        setStatus("error", "Access Denied");
        if (ws) ws.close();
        break;

      case "connection_accepted":
        setStatus("connecting", "Establishing Encrypted P2P...");
        showToast("Phone accepted connection! Negotiating stream...");
        setupWebRTC(msg.iceServers);
        break;

      case "sdp_answer":
        if (webrtc) {
          await webrtc.handleAnswer(msg.sdp);
        }
        break;

      case "ice_candidate":
        if (webrtc) {
          await webrtc.handleCandidate(msg.candidate);
        }
        break;

      case "peer_disconnected":
        showToast("Phone disconnected.");
        teardownSession();
        break;
    }
  }

  // -----------------------------------------------------------
  // 4. WebRTC Stream & Control Setup
  // -----------------------------------------------------------
  function setupWebRTC(iceServers) {
    const signalingSender = {
      send: (data) => {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify(data));
        }
      }
    };

    webrtc = new WebRTCManager(
      signalingSender,
      // onRemoteTrack
      (stream) => {
        console.log("[App] Attaching stream to video element.");
        remoteVideo.srcObject = stream;
        if ("playoutDelayHint" in remoteVideo) {
          remoteVideo.playoutDelayHint = 0;
        }
        remoteVideo.onloadedmetadata = () => {
          const vw = remoteVideo.videoWidth;
          const vh = remoteVideo.videoHeight;
          if (vw && vh) {
            console.log(`[Stream] Video stream resolution: ${vw}x${vh}`);
            updatePhoneDimensions(vw, vh);
          }
        };
        switchToRemoteView();
        setStatus("connected", "Connected & Streaming");
      },
      // onDataChannelOpen
      () => {
        console.log("[App] Data channel active.");
        showToast("Touch control ready!");
      },
      // onDataMessage from Phone (FLAG_SECURE alerts, resolution, etc.)
      (payload) => {
        handleMobileDataMessage(payload);
      },
      // onStatsUpdate
      (stats) => {
        if (stats.rtt !== undefined) {
          metricLatency.textContent = `${stats.rtt} ms`;
        }
      }
    );

    // Bug 5 Fix: Set ICE servers BEFORE creating the peer connection/offer
    if (iceServers) {
      webrtc.setIceServers(iceServers);
    }

    // Initialize the touch controller
    controller = new RemoteController(
      touchSurface,
      touchRipple,
      (payload) => webrtc.sendControlMessage(payload)
    );

    // Create and send WebRTC offer (will use the ICE servers we just set)
    webrtc.createOffer();
  }

  function updatePhoneDimensions(vw, vh) {
    if (!vw || !vh) return;
    const phoneFrame = document.getElementById("phoneFrame");
    if (!phoneFrame) return;

    // Available height: window height minus header (70px), top bar (40px), dock (44px), margins (46px)
    const availHeight = window.innerHeight - 200;
    const maxHeight = Math.max(460, Math.min(640, availHeight));
    const calcWidth = Math.round(maxHeight * (vw / vh));

    phoneFrame.style.width = `${calcWidth}px`;
    phoneFrame.style.height = `${maxHeight}px`;

    const bottomDock = document.querySelector(".bottom-control-dock");
    if (bottomDock) {
      bottomDock.style.width = `${calcWidth}px`;
    }

    console.log(`[Layout] Sized phone frame to ${calcWidth}x${maxHeight}px (video ${vw}x${vh})`);
  }

  window.addEventListener("resize", () => {
    if (remoteVideo && remoteVideo.videoWidth && remoteVideo.videoHeight) {
      updatePhoneDimensions(remoteVideo.videoWidth, remoteVideo.videoHeight);
    }
  });

  function handleMobileDataMessage(payload) {
    // Problem 1: Handle FLAG_SECURE detection from Android
    if (payload.action === "FLAG_SECURE_STATE") {
      if (payload.isSecure) {
        flagSecureOverlay.classList.remove("hidden");
      } else {
        flagSecureOverlay.classList.add("hidden");
      }
    }
    // Problem 5: Display metrics / orientation updates from phone
    if (payload.action === "DISPLAY_ORIENTATION") {
      console.log(`[Display] Orientation changed: ${payload.orientation} (${payload.width}x${payload.height})`);
      metricFps.textContent = `${payload.width}x${payload.height}`;
      if (payload.width && payload.height) {
        updatePhoneDimensions(payload.width, payload.height);
      }
    }
  }

  function switchToRemoteView() {
    pinEntryView.classList.remove("active-view");
    pinEntryView.classList.add("hidden-view");
    remoteControlView.classList.remove("hidden-view");
    remoteControlView.classList.add("active-view");
  }

  function teardownSession() {
    if (webrtc) {
      webrtc.close();
      webrtc = null;
    }
    if (ws) {
      try { ws.close(); } catch (e) { /* ignore */ }
      ws = null;
    }
    controller = null;
    remoteVideo.srcObject = null;

    remoteControlView.classList.remove("active-view");
    remoteControlView.classList.add("hidden-view");
    pinEntryView.classList.remove("hidden-view");
    pinEntryView.classList.add("active-view");

    setStatus("idle", "Ready to Connect");
    connectBtn.disabled = false;
    isConnecting = false;
    connectBtn.querySelector(".btn-text").textContent = "Connect Device";
    pinInputs.forEach((i) => i.value = "");
    pinInputs[0].focus();
  }

  // Sidebar Navigation & Page Controls
  btnBack?.addEventListener("click", () => controller && controller.sendKey("BACK"));
  btnHome?.addEventListener("click", () => controller && controller.sendKey("HOME"));
  btnRecents?.addEventListener("click", () => controller && controller.sendKey("RECENTS"));
  btnPrevPage?.addEventListener("click", () => controller && controller.swipeRight());
  btnNextPage?.addEventListener("click", () => controller && controller.swipeLeft());
  btnScrollUp?.addEventListener("click", () => controller && controller.scrollUp());
  btnScrollDown?.addEventListener("click", () => controller && controller.scrollDown());

  // Sidebar Device Controls & Quick Panels
  btnQuickSettings?.addEventListener("click", () => {
    if (controller) {
      controller.sendKey("QUICK_SETTINGS");
      showToast("Opened Quick Settings");
    }
  });
  btnNotifications?.addEventListener("click", () => {
    if (controller) {
      controller.sendKey("NOTIFICATIONS");
      showToast("Opened Notifications");
    }
  });
  btnPower?.addEventListener("click", () => controller && controller.sendKey("POWER"));
  btnVolUp?.addEventListener("click", () => controller && controller.sendKey("VOLUME_UP"));
  btnVolDown?.addEventListener("click", () => controller && controller.sendKey("VOLUME_DOWN"));

  // Top Floating Bar (Direct above phone frame)
  btnQuickSettingsTop?.addEventListener("click", () => {
    if (controller) {
      controller.sendKey("QUICK_SETTINGS");
      showToast("Opened Quick Settings");
    }
  });
  btnNotificationsTop?.addEventListener("click", () => {
    if (controller) {
      controller.sendKey("NOTIFICATIONS");
      showToast("Opened Notifications");
    }
  });
  btnPowerTop?.addEventListener("click", () => controller && controller.sendKey("POWER"));

  // Unified Bottom Dock Controls
  btnPrevPageDock?.addEventListener("click", () => {
    if (controller) {
      controller.swipeRight();
      showToast("Flipped to Previous Page");
    }
  });
  btnNextPageDock?.addEventListener("click", () => {
    if (controller) {
      controller.swipeLeft();
      showToast("Flipped to Next Page");
    }
  });

  // Bottom Android Navigation Bar (Direct under phone frame)
  btnRecentsBottom?.addEventListener("click", () => controller && controller.sendKey("RECENTS"));
  btnHomeBottom?.addEventListener("click", () => controller && controller.sendKey("HOME"));
  btnBackBottom?.addEventListener("click", () => controller && controller.sendKey("BACK"));

  btnSendText.addEventListener("click", () => {
    const text = quickTextInput.value;
    if (text && controller) {
      controller.sendText(text);
      quickTextInput.value = "";
      showToast("Text sent to phone clipboard!");
    }
  });

  quickTextInput.addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      btnSendText.click();
    }
  });

  btnDisconnect.addEventListener("click", () => {
    teardownSession();
    showToast("Session ended.");
  });
});
