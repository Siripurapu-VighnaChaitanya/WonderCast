/**
 * WebRTC Connection Manager
 * Establishes peer-to-peer connection with Android device using DTLS-SRTP encryption.
 */

class WebRTCManager {
  constructor(signalingClient, onRemoteTrack, onDataChannelOpen, onDataMessage, onStatsUpdate) {
    this.signaling = signalingClient;
    this.onRemoteTrack = onRemoteTrack;
    this.onDataChannelOpen = onDataChannelOpen;
    this.onDataMessage = onDataMessage;
    this.onStatsUpdate = onStatsUpdate;

    this.peerConnection = null;
    this.dataChannel = null;
    this.statsInterval = null;
    this.iceServers = [];
  }

  setIceServers(servers) {
    this.iceServers = servers;
  }

  createPeerConnection() {
    const config = {
      iceServers: this.iceServers.length > 0 ? this.iceServers : [
        { urls: "stun:stun.l.google.com:19302" }
      ],
      iceTransportPolicy: "all",
      bundlePolicy: "max-bundle"
    };

    this.peerConnection = new RTCPeerConnection(config);

    // Handle incoming video/audio track from Android phone
    this.peerConnection.ontrack = (event) => {
      console.log("[WebRTC] Received remote track:", event.track.kind);
      if (event.receiver && "playoutDelayHint" in event.receiver) {
        event.receiver.playoutDelayHint = 0;
      }
      if (this.onRemoteTrack) {
        this.onRemoteTrack(event.streams[0]);
      }
    };

    // Forward local ICE candidates to phone via WebSocket
    this.peerConnection.onicecandidate = (event) => {
      if (event.candidate) {
        this.signaling.send({
          type: "ice_candidate",
          candidate: event.candidate
        });
      }
    };

    // Connection state logging
    this.peerConnection.onconnectionstatechange = () => {
      console.log("[WebRTC] Connection state:", this.peerConnection.connectionState);
      if (this.peerConnection.connectionState === "connected") {
        this.startStatsPolling();
      } else if (["disconnected", "failed", "closed"].includes(this.peerConnection.connectionState)) {
        this.stopStatsPolling();
      }
    };

    // Create DataChannel for low-latency mouse/touch events
    this.dataChannel = this.peerConnection.createDataChannel("remote-control", {
      ordered: true,
      maxRetransmits: 0 // Prioritize low-latency over guaranteed delivery for touch
    });

    this.dataChannel.onopen = () => {
      console.log("[WebRTC] DataChannel is open and ready for gestures.");
      if (this.onDataChannelOpen) this.onDataChannelOpen();
    };

    this.dataChannel.onmessage = (event) => {
      try {
        const msg = JSON.parse(event.data);
        if (this.onDataMessage) this.onDataMessage(msg);
      } catch (e) {
        console.warn("[WebRTC] Non-JSON data channel message:", event.data);
      }
    };

    return this.peerConnection;
  }

  async createOffer() {
    if (!this.peerConnection) this.createPeerConnection();

    // Ensure transceiver is configured to receive video
    this.peerConnection.addTransceiver("video", { direction: "recvonly" });

    const offer = await this.peerConnection.createOffer();
    await this.peerConnection.setLocalDescription(offer);

    this.signaling.send({
      type: "sdp_offer",
      sdp: offer.sdp
    });
  }

  async handleAnswer(sdp) {
    if (!this.peerConnection) return;
    const answer = new RTCSessionDescription({ type: "answer", sdp: sdp });
    await this.peerConnection.setRemoteDescription(answer);
  }

  async handleCandidate(candidateInit) {
    if (!this.peerConnection) return;
    try {
      await this.peerConnection.addIceCandidate(new RTCIceCandidate(candidateInit));
    } catch (e) {
      console.warn("[WebRTC] Error adding ICE candidate:", e);
    }
  }

  sendControlMessage(payload) {
    if (this.dataChannel && this.dataChannel.readyState === "open") {
      this.dataChannel.send(JSON.stringify(payload));
    }
  }

  startStatsPolling() {
    if (this.statsInterval) clearInterval(this.statsInterval);
    this.statsInterval = setInterval(async () => {
      if (!this.peerConnection) return;
      const stats = await this.peerConnection.getStats();
      let rtt = null;
      stats.forEach((report) => {
        if (report.type === "candidate-pair" && report.currentRoundTripTime !== undefined) {
          rtt = Math.round(report.currentRoundTripTime * 1000);
        }
      });
      if (this.onStatsUpdate && rtt !== null) {
        this.onStatsUpdate({ rtt });
      }
    }, 1500);
  }

  stopStatsPolling() {
    if (this.statsInterval) {
      clearInterval(this.statsInterval);
      this.statsInterval = null;
    }
  }

  close() {
    this.stopStatsPolling();
    if (this.dataChannel) {
      this.dataChannel.close();
      this.dataChannel = null;
    }
    if (this.peerConnection) {
      this.peerConnection.close();
      this.peerConnection = null;
    }
  }
}
