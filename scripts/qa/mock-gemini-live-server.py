#!/usr/bin/env python3
"""Local loopback mock Gemini Live WebSocket server for debug QA (#96).

Binds strictly to 127.0.0.1, validates the incoming `x-goog-api-key` upgrade header
against a SHA-256 digest (never storing, printing, or logging raw keys), responds to
the Gemini Live `setup` JSON frame with `{"setupComplete":{}}`, and appends sanitized
connection records (key_matched, key_last4, setup_received) to a JSONL log file.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import socket
import struct
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def _recv_exact(conn: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            raise EOFError("Client disconnected")
        buf.extend(chunk)
    return bytes(buf)


def _read_ws_frame(conn: socket.socket) -> tuple[int, bytes]:
    hdr = _recv_exact(conn, 2)
    opcode = hdr[0] & 0x0F
    masked = (hdr[1] & 0x80) != 0
    length = hdr[1] & 0x7F
    if length == 126:
        length = struct.unpack("!H", _recv_exact(conn, 2))[0]
    elif length == 127:
        length = struct.unpack("!Q", _recv_exact(conn, 8))[0]
    mask_key = _recv_exact(conn, 4) if masked else b""
    payload = bytearray(_recv_exact(conn, length))
    if masked:
        for i in range(length):
            payload[i] ^= mask_key[i & 3]
    return opcode, bytes(payload)


def _write_ws_text(conn: socket.socket, text: str) -> None:
    payload = text.encode("utf-8")
    n = len(payload)
    if n < 126:
        header = bytes([0x81, n])
    elif n < 65536:
        header = struct.pack("!BBH", 0x81, 126, n)
    else:
        header = struct.pack("!BBQ", 0x81, 127, n)
    conn.sendall(header + payload)


class MockGeminiLiveServer:
    def __init__(
        self,
        *,
        host: str = "127.0.0.1",
        port: int = 18999,
        expected_key_sha256: str | None = None,
        log_file: Path | None = None,
    ) -> None:
        if host not in {"127.0.0.1", "localhost"}:
            raise ValueError("Mock Gemini server must bind strictly to loopback")
        self.host = host
        self.port = port
        self.expected_key_sha256 = expected_key_sha256.lower() if expected_key_sha256 else None
        self.log_file = log_file
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._sock: socket.socket | None = None
        self._thread: threading.Thread | None = None
        self.events: list[dict[str, Any]] = []

    def start(self) -> int:
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind((self.host, self.port))
        sock.listen(16)
        sock.settimeout(0.25)
        self._sock = sock
        self.port = sock.getsockname()[1]
        self._thread = threading.Thread(target=self._serve_loop, daemon=True)
        self._thread.start()
        return self.port

    def stop(self) -> None:
        self._stop.set()
        if self._sock is not None:
            try:
                self._sock.close()
            except OSError:
                pass
        if self._thread is not None:
            self._thread.join(timeout=2.0)

    def _record_event(self, event: dict[str, Any]) -> None:
        with self._lock:
            self.events.append(event)
            if self.log_file is not None:
                self.log_file.parent.mkdir(parents=True, exist_ok=True)
                with self.log_file.open("a", encoding="utf-8") as fh:
                    fh.write(json.dumps(event) + "\n")

    def _serve_loop(self) -> None:
        assert self._sock is not None
        while not self._stop.is_set():
            try:
                conn, addr = self._sock.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            t = threading.Thread(target=self._handle_client, args=(conn, addr), daemon=True)
            t.start()

    def _handle_client(self, conn: socket.socket, addr: tuple[str, int]) -> None:
        conn.settimeout(15.0)
        try:
            raw_req = b""
            while b"\r\n\r\n" not in raw_req and len(raw_req) < 16384:
                chunk = conn.recv(4096)
                if not chunk:
                    return
                raw_req += chunk
            head = raw_req.split(b"\r\n\r\n", 1)[0].decode("iso-8859-1", errors="replace")
            lines = head.split("\r\n")
            headers: dict[str, str] = {}
            for line in lines[1:]:
                if ":" in line:
                    k, v = line.split(":", 1)
                    headers[k.strip().lower()] = v.strip()

            ws_key = headers.get("sec-websocket-key")
            api_key = headers.get("x-goog-api-key", "")
            key_sha256 = hashlib.sha256(api_key.encode("utf-8")).hexdigest() if api_key else ""
            key_last4 = api_key[-4:] if len(api_key) >= 4 else ""
            key_matched = (
                bool(api_key)
                if self.expected_key_sha256 is None
                else (key_sha256 == self.expected_key_sha256)
            )

            if not ws_key or not key_matched:
                conn.sendall(b"HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                self._record_event(
                    {
                        "timestamp": datetime.now(timezone.utc).isoformat(),
                        "peer": addr[0],
                        "key_present": bool(api_key),
                        "key_matched": False,
                        "key_last4": key_last4,
                        "setup_received": False,
                    }
                )
                return

            accept = base64.b64encode(hashlib.sha1((ws_key + WS_GUID).encode("ascii")).digest()).decode("ascii")
            resp = (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n"
                "\r\n"
            )
            conn.sendall(resp.encode("ascii"))

            setup_received = False
            while not self._stop.is_set():
                try:
                    opcode, payload = _read_ws_frame(conn)
                except (EOFError, socket.timeout, OSError):
                    break
                if opcode == 0x8:  # close
                    break
                if opcode == 0x9:  # ping -> pong
                    conn.sendall(bytes([0x8A, len(payload)]) + payload)
                    continue
                if opcode in (0x1, 0x2):
                    try:
                        msg = json.loads(payload.decode("utf-8"))
                    except Exception:
                        msg = {}
                    if isinstance(msg, dict) and "setup" in msg and not setup_received:
                        setup_received = True
                        _write_ws_text(conn, json.dumps({"setupComplete": {}}))
                        self._record_event(
                            {
                                "timestamp": datetime.now(timezone.utc).isoformat(),
                                "peer": addr[0],
                                "key_present": True,
                                "key_matched": True,
                                "key_last4": key_last4,
                                "setup_received": True,
                            }
                        )
        finally:
            try:
                conn.close()
            except OSError:
                pass


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Local loopback mock Gemini Live WebSocket server for QA.")
    parser.add_argument("--port", type=int, default=18999, help="Loopback port (default: 18999)")
    parser.add_argument(
        "--expected-key-sha256",
        default=None,
        help="Expected SHA-256 hex digest of synthetic x-goog-api-key header (or set HEARTH_MOCK_GEMINI_KEY_SHA256)",
    )
    parser.add_argument("--log-file", type=Path, required=True, help="JSONL output log for sanitized connection records")
    args = parser.parse_args(argv)

    expected_sha = args.expected_key_sha256 or os.environ.get("HEARTH_MOCK_GEMINI_KEY_SHA256")
    if not expected_sha and os.environ.get("HEARTH_MOCK_GEMINI_KEY"):
        expected_sha = hashlib.sha256(os.environ["HEARTH_MOCK_GEMINI_KEY"].encode("utf-8")).hexdigest()

    server = MockGeminiLiveServer(
        port=args.port,
        expected_key_sha256=expected_sha,
        log_file=args.log_file.expanduser().resolve(),
    )
    bound_port = server.start()
    print(f"Mock Gemini Live server listening on ws://127.0.0.1:{bound_port}/ws", flush=True)
    try:
        while True:
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    finally:
        server.stop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
