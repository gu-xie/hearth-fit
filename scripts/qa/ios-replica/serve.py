"""Loopback-only encrypted test vault. Gate pages with files to force process restarts."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import sys

replies = json.load(sys.stdin)
gates = Path("build/replica-gates")


class Vault(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        if self.path not in replies or self.headers.get("x-pulsebridge-e2ee") != "1":
            self.send_error(503)
            return
        index, envelope = replies[self.path]
        if not (gates / str(index)).exists():
            print("paused before fixture page", index)
            self.send_error(503)
            return
        print("serving fixture page", index)
        data = json.dumps(envelope).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.pulsebridge.e2ee+json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


ThreadingHTTPServer(("127.0.0.1", 18427), Vault).serve_forever()
