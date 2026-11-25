"""
A stand-in for the Overlay Auto-Pin plugin's socket, for CI: listens on a Unix-domain socket, reads one JSON
request line per connection, logs it, and answers with a canned JSON line the way the plugin would.

    python3 -I ci/fake_plugin.py <socket path> <request log> [max connections]
"""
import json
import os
import socket
import sys

ANSWERS = {
    "list": {
        "ok": True,
        "overlayOpen": False,
        "appId": 1091500,
        "windows": [
            {"window": "notes", "pinned": True, "pinButton": True},
            {"window": "browser", "pinned": False, "pinButton": True},
        ],
    },
    "status": {
        "ok": True,
        "started": True,
        "stopped": False,
        "overlayOpen": False,
        "appId": 1091500,
        "settings": {"notes": True, "browser": True},
        "clicks": 2,
        "log": ["started; auto-pins: Notes, web browser"],
    },
}


def answer(line: str) -> dict:
    try:
        req = json.loads(line)
    except ValueError as e:
        return {"ok": False, "error": f"bad JSON: {e}"}
    cmd = req.get("cmd")
    if cmd in ANSWERS:
        return ANSWERS[cmd]
    if cmd in ("pin", "unpin", "toggle"):
        if req.get("window") == "timer":
            return {"ok": False, "error": "no timer window is open; open it once in the overlay (Shift+Tab)"}
        pinned = cmd != "unpin"
        out = {
            "ok": True,
            "cmd": cmd,
            "overlayOpen": False,
            "results": [{"window": req.get("window"), "before": not pinned, "pinned": pinned, "changed": True}],
        }
        if req.get("refresh") is False:
            out["refreshed"] = False
        else:
            out["refreshed"] = True
        return out
    return {"ok": False, "error": f"unknown command {json.dumps(cmd)}"}


def main() -> None:
    path, log_path = sys.argv[1], sys.argv[2]
    max_conn = int(sys.argv[3]) if len(sys.argv) > 3 else 100
    if os.path.exists(path):
        os.remove(path)
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(path)
    os.chmod(path, 0o600)
    srv.listen(8)
    srv.settimeout(120)  # never hang a CI job
    with open(log_path, "a", encoding="utf-8") as log:
        for _ in range(max_conn):
            conn, _ = srv.accept()
            with conn:
                data = b""
                while b"\n" not in data:
                    chunk = conn.recv(4096)
                    if not chunk:
                        break
                    data += chunk
                line = data.split(b"\n", 1)[0].decode("utf-8")
                log.write(line + "\n")
                log.flush()
                conn.sendall((json.dumps(answer(line), separators=(",", ":")) + "\n").encode("utf-8"))
    os.remove(path)


if __name__ == "__main__":
    main()
