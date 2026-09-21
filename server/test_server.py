import sys
import json
from fastapi.testclient import TestClient
from main import app, sessions, failed_attempts

client = TestClient(app)

def run_tests():
    print("Running Server Tests...")

    # Test 1: HTML Index
    res = client.get("/")
    assert res.status_code == 200, f"Expected 200, got {res.status_code}"
    assert "WonderCast" in res.text
    print("[PASS] Test 1: Index Page loads successfully")

    # Test 2: ICE Configuration
    res = client.get("/api/config/ice")
    assert res.status_code == 200
    data = res.json()
    assert "iceServers" in data
    assert len(data["iceServers"]) > 0
    print(f"[PASS] Test 2: ICE STUN/TURN servers endpoint active ({len(data['iceServers'])} servers configured)")

    # Test 3: Session Registration
    res = client.post("/api/session/register", json={"pin": "123456", "deviceName": "Pixel 8"})
    assert res.status_code == 200
    assert res.json()["status"] == "registered"
    assert res.json()["pin"] == "123456"
    print("[PASS] Test 3: Phone session registration successful")

    # Test 4: WebSocket Matchmaking & Handshake
    with client.websocket_connect("/ws/999888/phone") as ws_phone:
        reg_msg = ws_phone.receive_json()
        assert reg_msg["type"] == "registered"

        with client.websocket_connect("/ws/999888/laptop") as ws_laptop:
            phone_notification = ws_phone.receive_json()
            assert phone_notification["type"] == "connection_requested"

            laptop_waiting = ws_laptop.receive_json()
            assert laptop_waiting["type"] == "waiting_for_approval"

            ws_phone.send_json({"type": "connection_response", "accepted": True})

            accepted_msg = ws_laptop.receive_json()
            assert accepted_msg["type"] == "connection_accepted"
            assert "iceServers" in accepted_msg

    print("[PASS] Test 4: WebSocket PIN handshake & two-way consent verified")

    # Test 5 (Bug 3): Invalid role rejection
    with client.websocket_connect("/ws/111222/invalid_role") as ws_bad:
        error_msg = ws_bad.receive_json()
        assert error_msg["type"] == "error"
        assert "Invalid role" in error_msg["message"]
    print("[PASS] Test 5: Invalid role rejected correctly (Bug 3 fix)")

    # Test 6 (Bug 4): Malformed JSON handling
    with client.websocket_connect("/ws/777666/phone") as ws_phone:
        reg_msg = ws_phone.receive_json()
        assert reg_msg["type"] == "registered"
        # Send malformed text
        ws_phone.send_text("this is not json {{{")
        error_msg = ws_phone.receive_json()
        assert error_msg["type"] == "error"
        assert "Malformed" in error_msg["message"]
    print("[PASS] Test 6: Malformed JSON handled gracefully (Bug 4 fix)")

    # Test 7 (Bug 2): Session cleanup safety
    sessions.clear()
    with client.websocket_connect("/ws/555444/phone") as ws_phone:
        reg_msg = ws_phone.receive_json()
        assert reg_msg["type"] == "registered"
        assert "555444" in sessions
    # After disconnect, session should be cleaned up
    assert "555444" not in sessions
    print("[PASS] Test 7: Session cleanup on disconnect (Bug 2 fix)")

    print("\nALL 7 TESTS PASSED SUCCESSFULLY!")

if __name__ == "__main__":
    try:
        run_tests()
    except Exception as e:
        print(f"Test failed: {e}")
        import traceback
        traceback.print_exc()
        sys.exit(1)
