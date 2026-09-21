/**
 * Remote Controller & Input Translation
 * Converts browser mouse/keyboard interactions into pixel-perfect normalized coordinates
 * and dispatches them over the WebRTC DataChannel to the Android AccessibilityService.
 */

class RemoteController {
  constructor(touchSurfaceElement, rippleElement, sendCallback) {
    this.surface = touchSurfaceElement;
    this.ripple = rippleElement;
    this.send = sendCallback;

    this.isPointerDown = false;
    this.startPos = { x: 0, y: 0 };
    this.lastPointerPos = { x: 0, y: 0 };
    this.downTimestamp = 0;

    this.initEventListeners();
  }

  /**
   * Calculates exact normalized percentage coordinates (0.0 to 1.0)
   * relative to the actual rendered video content rectangle,
   * accounting for any letterboxing or pillarboxing inside <video object-fit: contain>.
   */
  getNormalizedCoordinates(event) {
    const video = document.getElementById("remoteVideo");
    const surfaceRect = this.surface.getBoundingClientRect();
    const clientX = event.clientX;
    const clientY = event.clientY;

    let renderWidth = surfaceRect.width;
    let renderHeight = surfaceRect.height;
    let offsetX = 0;
    let offsetY = 0;

    if (video && video.videoWidth > 0 && video.videoHeight > 0) {
      const videoAspect = video.videoWidth / video.videoHeight;
      const surfaceAspect = surfaceRect.width / surfaceRect.height;

      if (surfaceAspect > videoAspect) {
        // Pillarboxing (black bars on left and right)
        renderHeight = surfaceRect.height;
        renderWidth = surfaceRect.height * videoAspect;
        offsetX = (surfaceRect.width - renderWidth) / 2;
        offsetY = 0;
      } else {
        // Letterboxing (black bars on top and bottom)
        renderWidth = surfaceRect.width;
        renderHeight = surfaceRect.width / videoAspect;
        offsetX = 0;
        offsetY = (surfaceRect.height - renderHeight) / 2;
      }
    }

    const relX = clientX - surfaceRect.left - offsetX;
    const relY = clientY - surfaceRect.top - offsetY;

    const clampedX = Math.max(0, Math.min(renderWidth, relX));
    const clampedY = Math.max(0, Math.min(renderHeight, relY));

    const normalizedX = Number((clampedX / renderWidth).toFixed(4));
    const normalizedY = Number((clampedY / renderHeight).toFixed(4));

    return {
      x: normalizedX,
      y: normalizedY,
      pixelX: clampedX + offsetX,
      pixelY: clampedY + offsetY
    };
  }

  showTouchRipple(pixelX, pixelY) {
    if (!this.ripple) return;
    this.ripple.style.left = `${pixelX}px`;
    this.ripple.style.top = `${pixelY}px`;
    this.ripple.classList.remove("active");
    void this.ripple.offsetWidth;
    this.ripple.classList.add("active");
    setTimeout(() => {
      this.ripple.classList.remove("active");
    }, 250);
  }

  initEventListeners() {
    this.surface.addEventListener("contextmenu", (e) => e.preventDefault());

    // Pointer Down (Mouse click / touch start)
    this.surface.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      this.surface.setPointerCapture(e.pointerId);
      this.isPointerDown = true;
      this.downTimestamp = Date.now();

      const coords = this.getNormalizedCoordinates(e);
      this.startPos = { x: coords.x, y: coords.y };
      this.lastPointerPos = { x: coords.x, y: coords.y };
      this.showTouchRipple(coords.pixelX, coords.pixelY);
    });

    // Pointer Move
    this.surface.addEventListener("pointermove", (e) => {
      if (!this.isPointerDown) return;
      e.preventDefault();
      const coords = this.getNormalizedCoordinates(e);
      this.lastPointerPos = { x: coords.x, y: coords.y };
    });

    // Pointer Up (Mouse release / gesture end)
    const handlePointerUp = (e) => {
      if (!this.isPointerDown) return;
      this.isPointerDown = false;
      const coords = this.getNormalizedCoordinates(e);
      const duration = Date.now() - this.downTimestamp;
      const dx = coords.x - this.startPos.x;
      const dy = coords.y - this.startPos.y;
      const dist = Math.hypot(dx, dy);

      // Distinguish gestures:
      const absDx = Math.abs(dx);
      const absDy = Math.abs(dy);

      // 1. Pull down from top status bar (top 15% of screen dragged down) -> Quick Settings
      if (this.startPos.y < 0.15 && dy > 0.08) {
        console.log("[Controller] Top edge drag detected -> Opening Quick Settings");
        this.sendKey("QUICK_SETTINGS");
        return;
      }

      // 2. Horizontal Page Flipping (Home screen launcher / horizontal scroll views)
      if (absDx >= 0.04 && absDx > absDy * 1.1) {
        if (dx < 0) {
          console.log("[Controller] Drag left detected -> Flipping to Next Page");
          this.swipeLeft();
        } else {
          console.log("[Controller] Drag right detected -> Flipping to Prev Page");
          this.swipeRight();
        }
        return;
      }

      // 3. Stationary Click / Tap (Movement less than 0.035 screen width)
      if (dist < 0.035) {
        this.send({
          action: "TAP",
          x: this.startPos.x,
          y: this.startPos.y,
          timestamp: Date.now()
        });
        return;
      }

      // 4. Vertical Scroll or Free Drag
      this.send({
        action: "SWIPE",
        startX: this.startPos.x,
        startY: this.startPos.y,
        endX: Number(coords.x.toFixed(4)),
        endY: Number(coords.y.toFixed(4)),
        duration: Math.max(180, Math.min(400, duration)),
        timestamp: Date.now()
      });
    };

    this.surface.addEventListener("pointerup", handlePointerUp);
    this.surface.addEventListener("pointercancel", handlePointerUp);

    // Mouse Wheel (Natural phone scroll emulation)
    this.surface.addEventListener("wheel", (e) => {
      e.preventDefault();
      const isDown = e.deltaY > 0;
      if (isDown) {
        this.scrollDown();
      } else {
        this.scrollUp();
      }
    }, { passive: false });

    // Keyboard Shortcuts when page is focused
    window.addEventListener("keydown", (e) => {
      // Ignore if user is currently typing in quick text input or form inputs
      if (document.activeElement && (document.activeElement.tagName === "INPUT" || document.activeElement.tagName === "TEXTAREA")) return;

      if (e.key === "Escape") {
        this.sendKey("BACK");
      } else if (e.key === "Home") {
        this.sendKey("HOME");
      } else if (e.key === "ArrowRight") {
        // Arrow Right = Next Page
        this.swipeLeft();
      } else if (e.key === "ArrowLeft") {
        // Arrow Left = Previous Page
        this.swipeRight();
      } else if (e.key === "ArrowDown") {
        this.scrollDown();
      } else if (e.key === "ArrowUp") {
        this.scrollUp();
      } else if (e.key === "q" || e.key === "Q") {
        this.sendKey("QUICK_SETTINGS");
      } else if (e.key === "n" || e.key === "N") {
        this.sendKey("NOTIFICATIONS");
      }
    });
  }

  swipeLeft() {
    // Next page gesture (finger drags right-to-left)
    this.send({ action: "SWIPE_LEFT", timestamp: Date.now() });
  }

  swipeRight() {
    // Previous page gesture (finger drags left-to-right)
    this.send({ action: "SWIPE_RIGHT", timestamp: Date.now() });
  }

  scrollDown() {
    // Scroll page down (swipe finger up)
    this.send({ action: "SCROLL_DOWN", x: 0.50, y: 0.65, timestamp: Date.now() });
  }

  scrollUp() {
    // Scroll page up (swipe finger down)
    this.send({ action: "SCROLL_UP", x: 0.50, y: 0.35, timestamp: Date.now() });
  }

  sendKey(keyName) {
    this.send({
      action: "GLOBAL_ACTION",
      key: keyName
    });
  }

  sendText(text) {
    if (!text) return;
    this.send({
      action: "INPUT_TEXT",
      text: text
    });
  }
}
