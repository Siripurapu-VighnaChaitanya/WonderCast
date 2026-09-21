"""
FastAPI Signaling Server & Web Client Host
Provides:
- WebSocket matchmaking for 6-digit PINs
- Brute-force protection (3 failed attempts -> 5-minute lockout)
- 3-minute ephemeral PIN expiration
- Two-way connection approval (Phone must explicitly accept)
- WebRTC ICE STUN/TURN server configuration
- Static hosting for the laptop web client
"""

import time
import asyncio
import json
from typing import Dict, Optional
from pathlib import Path
from fastapi import FastAPI, WebSocket, WebSocketDisconnect, Request, HTTPException
from fastapi.staticfiles import StaticFiles
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel

app = FastAPI(title="Remote Mobile Access Portal", version="1.0.0")

BASE_DIR = Path(__file__).resolve().parent
STATIC_DIR = BASE_DIR / "static"

# In-memory storage for pairing sessions
sessions: Dict[str, dict] = {}

# Rate-limiting brute-force guard: client_ip -> {"fails": int, "lockout_until": float}
failed_attempts: Dict[str, dict] = {}

PIN_TTL_SECONDS = 180  # 3 minutes expiration
MAX_FAILED_ATTEMPTS = 3
LOCKOUT_DURATION = 300  # 5 minutes lockout

# Free Public STUN + Optional Free TURN configuration
ICE_SERVERS = [
    {"urls": "stun:stun.l.google.com:19302"},
    {"urls": "stun:stun1.l.google.com:19302"},
    {"urls": "stun:stun2.l.google.com:19302"},
    # Free fallback public TURN (OpenRelay Project)
    {
        "urls": "turn:openrelay.metered.ca:80",
        "username": "openrelayproject",
        "credential": "openrelayproject"
    },
    {
        "urls": "turn:openrelay.metered.ca:443",
        "username": "openrelayproject",
        "credential": "openrelayproject"
    }
]

VALID_ROLES = {"phone", "laptop"}


def cleanup_expired_sessions():
    """Remove sessions that have exceeded the PIN TTL, but only if no active WebSocket is connected."""
    now = time.time()
    expired = [
        pin for pin, s in sessions.items()
        if now - s["created_at"] > PIN_TTL_SECONDS
        and s["phone_ws"] is None
        and s["laptop_ws"] is None
    ]
    for pin in expired:
        del sessions[pin]


def is_ip_locked(ip: str) -> bool:
    record = failed_attempts.get(ip)
    if not record:
        return False
    if time.time() < record.get("lockout_until", 0):
        return True
    # Lockout expired, clear record
    del failed_attempts[ip]
    return False


def record_failed_attempt(ip: str):
    record = failed_attempts.setdefault(ip, {"fails": 0, "lockout_until": 0})
    record["fails"] += 1
    if record["fails"] >= MAX_FAILED_ATTEMPTS:
        record["lockout_until"] = time.time() + LOCKOUT_DURATION


# ---------------------------------------------------------------
# REST API Endpoints
# ---------------------------------------------------------------

@app.get("/")
async def serve_index():
    """Serve the laptop web portal."""
    return FileResponse(STATIC_DIR / "index.html")


@app.get("/api/config/ice")
async def get_ice_servers():
    """Returns free STUN and fallback TURN servers for WebRTC peer connection."""
    return JSONResponse(content={"iceServers": ICE_SERVERS})


@app.post("/api/session/register")
async def register_session(request: Request):
    """Called by Android Phone to register a new 6-digit PIN session."""
    cleanup_expired_sessions()
    data = await request.json()
    pin = str(data.get("pin", "")).strip().replace("-", "")
    device_name = str(data.get("deviceName", "Android Device"))

    if not pin or len(pin) != 6 or not pin.isdigit():
        raise HTTPException(status_code=400, detail="PIN must be exactly 6 digits.")

    sessions[pin] = {
        "phone_ws": None,
        "laptop_ws": None,
        "created_at": time.time(),
        "accepted": False,
        "device_name": device_name
    }
    return {"status": "registered", "pin": pin, "expiresIn": PIN_TTL_SECONDS}


# ---------------------------------------------------------------
# WebSocket Signaling Endpoint
# ---------------------------------------------------------------

@app.websocket("/ws/{pin}/{role}")
async def websocket_signaling(websocket: WebSocket, pin: str, role: str):
    """
    Bidirectional signaling channel for WebRTC handshake.
    role must be 'phone' or 'laptop'.
    """
    pin = pin.replace("-", "").strip()
    client_ip = websocket.client.host if websocket.client else "unknown"

    # Bug 3 Fix: Validate role parameter
    if role not in VALID_ROLES:
        await websocket.accept()
        await websocket.send_json({
            "type": "error",
            "message": f"Invalid role '{role}'. Must be 'phone' or 'laptop'."
        })
        await websocket.close()
        return

    # Brute-force check for laptops
    if role == "laptop" and is_ip_locked(client_ip):
        await websocket.accept()
        await websocket.send_json({
            "type": "error",
            "message": "Too many failed attempts. Your IP is locked out for 5 minutes."
        })
        await websocket.close()
        return

    cleanup_expired_sessions()

    # Session existence check
    if pin not in sessions:
        if role == "laptop":
            record_failed_attempt(client_ip)
            fails = failed_attempts.get(client_ip, {}).get("fails", 0)
            remaining = max(0, MAX_FAILED_ATTEMPTS - fails)
            await websocket.accept()
            await websocket.send_json({
                "type": "error",
                "message": f"Invalid or expired PIN. {remaining} attempt(s) remaining."
            })
            await websocket.close()
            return
        elif role == "phone":
            # Auto-create for phone if not registered via REST
            sessions[pin] = {
                "phone_ws": None,
                "laptop_ws": None,
                "created_at": time.time(),
                "accepted": False,
                "device_name": "Android Device"
            }

    session = sessions[pin]
    await websocket.accept()

    if role == "phone":
        session["phone_ws"] = websocket
        await websocket.send_json({"type": "registered", "pin": pin})
        # If a laptop was already waiting
        if session["laptop_ws"]:
            try:
                await session["laptop_ws"].send_json({"type": "phone_ready"})
            except Exception:
                session["laptop_ws"] = None

    elif role == "laptop":
        session["laptop_ws"] = websocket
        # Notify phone that laptop requested access (Problem 6: Two-way verification)
        if session["phone_ws"]:
            try:
                await session["phone_ws"].send_json({
                    "type": "connection_requested",
                    "clientIp": client_ip,
                    "userAgent": websocket.headers.get("user-agent", "Web Browser")
                })
            except Exception:
                session["phone_ws"] = None
            await websocket.send_json({
                "type": "waiting_for_approval",
                "message": f"Waiting for approval on {session['device_name']}..."
            })
        else:
            await websocket.send_json({
                "type": "waiting_for_phone",
                "message": "Phone is not currently connected to signaling."
            })

    try:
        while True:
            # Bug 4 Fix: Catch malformed JSON gracefully instead of crashing
            try:
                raw_text = await websocket.receive_text()
                data = json.loads(raw_text)
            except json.JSONDecodeError:
                await websocket.send_json({
                    "type": "error",
                    "message": "Malformed message received. Expected valid JSON."
                })
                continue

            msg_type = data.get("type")

            # Handle Phone user consent (Accept / Deny)
            if role == "phone" and msg_type == "connection_response":
                accepted = bool(data.get("accepted", False))
                session["accepted"] = accepted
                if session["laptop_ws"]:
                    try:
                        if accepted:
                            await session["laptop_ws"].send_json({
                                "type": "connection_accepted",
                                "iceServers": ICE_SERVERS
                            })
                            await websocket.send_json({
                                "type": "ready_for_webrtc",
                                "iceServers": ICE_SERVERS
                            })
                        else:
                            await session["laptop_ws"].send_json({
                                "type": "connection_denied",
                                "message": "Connection was declined on the mobile device."
                            })
                    except Exception:
                        session["laptop_ws"] = None
                continue

            # Forward WebRTC signaling (Offer, Answer, ICE Candidates)
            target_ws = session["phone_ws"] if role == "laptop" else session["laptop_ws"]
            if target_ws:
                try:
                    await target_ws.send_json(data)
                except Exception:
                    # Peer's WebSocket died unexpectedly
                    if role == "laptop":
                        session["phone_ws"] = None
                    else:
                        session["laptop_ws"] = None

    except WebSocketDisconnect:
        pass
    except Exception:
        # Catch-all for unexpected errors to prevent unclean disconnects
        pass
    finally:
        # Bug 2 Fix: Always clean up safely in `finally` block, check session still exists
        if pin in sessions:
            s = sessions[pin]
            if role == "phone":
                s["phone_ws"] = None
                if s["laptop_ws"]:
                    try:
                        await s["laptop_ws"].send_json({"type": "peer_disconnected"})
                    except Exception:
                        s["laptop_ws"] = None
            elif role == "laptop":
                s["laptop_ws"] = None
                if s["phone_ws"]:
                    try:
                        await s["phone_ws"].send_json({"type": "peer_disconnected"})
                    except Exception:
                        s["phone_ws"] = None

            # If both peers disconnected, allow cleanup
            if s["phone_ws"] is None and s["laptop_ws"] is None:
                del sessions[pin]


# Bug 1 Fix: Mount static AFTER defining the root route
app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


if __name__ == "__main__":
    import os
    import uvicorn
    port = int(os.environ.get("PORT", 8000))
    uvicorn.run("main:app", host="0.0.0.0", port=port)
