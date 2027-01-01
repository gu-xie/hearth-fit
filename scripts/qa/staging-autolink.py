#!/usr/bin/env python3
"""Loopback-only QA fixture. Substitute Google identity only, never a phone or vault token."""
import hashlib
import json
import os
import re
import secrets
import signal
import subprocess
import threading
import urllib.request
import urllib.parse as url
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
STAGING = "https://staging-app.hearthfit.app"
RUN = "qa-" + secrets.token_hex(12)
TARGET = Path(os.environ.get("CARGO_TARGET_DIR", ROOT / "vault/target"))
VAULT = TARGET / "debug/examples/staging_vault"
WEB_EMAIL = os.environ.get("HEARTH_QA_SYNTHETIC_EMAIL")
if WEB_EMAIL and not re.fullmatch(r"qa-[a-z0-9-]+@example\.invalid", WEB_EMAIL):
    raise ValueError("Only an allowlisted synthetic staging identity is permitted")
lock = threading.Lock()
vault = None


def execute(sql):
    result = subprocess.run(
        ["node_modules/.bin/wrangler", "d1", "execute", "hearth-fit-account-staging-db",
         "--env", "staging", "--remote", "--command", sql, "--json"],
        cwd=ROOT / "cloud", capture_output=True, timeout=30)
    if result.returncode:
        raise RuntimeError("staging D1 fixture operation failed")


def setup():
    execute(f"""INSERT INTO users(id,google_sub,email,display_name,created_at,updated_at)
       VALUES('{RUN}','{RUN}','{WEB_EMAIL or RUN + "@example.invalid"}','Synthetic QA',datetime('now'),datetime('now'))""")


def check_hub(linked):
    if not WEB_EMAIL:
        return
    # Exercise the normal cookie/session and allowlist checks on the staging host.
    # A new browser session after registration must also see the primary.
    cookie = secrets.token_urlsafe(32)
    digest = hashlib.sha256(cookie.encode()).hexdigest()
    execute(f"""INSERT INTO sessions(id,user_id,kind,token_hash,platform,expires_at,created_at)
       VALUES('qa-{secrets.token_hex(12)}','{RUN}','web','{digest}','web',
       strftime('%Y-%m-%dT%H:%M:%fZ','now','+60 seconds'),datetime('now'))""")
    request = urllib.request.Request(STAGING + "/api/v1/vaults/hub")
    request.add_header("User-Agent", "HearthFitQA/1.0")
    request.add_unredirected_header("Cookie", "__Host-hearthfit_session=" + cookie)
    version = os.environ.get("HEARTH_QA_STAGING_WEB_VERSION")
    if version:
        if not re.fullmatch(r"[0-9a-f-]{36}", version):
            raise ValueError("Expected staging Worker version")
        request.add_unredirected_header("Cloudflare-Workers-Version-Overrides",
                                        f'hearth-fit-account-staging="{version}"')
    with urllib.request.urlopen(request, timeout=10) as response:
        data = json.load(response)
    if (data["vault"] is not None) != linked or not isinstance(data["devices"], list):
        raise RuntimeError("Incorrect web hub state")
    print("D: hub after vault" if linked else "D: hub before vault", flush=True)


def callback(start):
    parts = url.urlsplit(start)
    if (parts.scheme, parts.netloc, parts.path) != ("https", "staging-app.hearthfit.app", "/api/v1/auth/mobile/start"):
        raise ValueError("non-staging URL")
    fields = dict(url.parse_qsl(parts.query))
    challenge = fields["code_challenge"]
    redirect = fields["redirect_uri"]
    if not re.fullmatch(r"[A-Za-z0-9_-]{43}", challenge) or fields["code_challenge_method"] != "S256":
        raise ValueError("invalid PKCE")
    if redirect not in ("hearthfit://auth/callback", "app.hearthfit.android://auth/callback", "app.hearthfit.ios://auth/callback"):
        if not re.fullmatch(r"http://127\.0\.0\.1:[1-9][0-9]{3,4}/callback", redirect):
            raise ValueError("unexpected callback")
    code = secrets.token_urlsafe(32)
    digest = hashlib.sha256(code.encode()).hexdigest()
    execute(f"""INSERT INTO mobile_auth_codes(id,code_hash,user_id,code_challenge,redirect_uri,expires_at,created_at)
       VALUES('qa-{secrets.token_hex(12)}','{digest}','{RUN}','{challenge}','{redirect}',
         strftime('%Y-%m-%dT%H:%M:%fZ','now','+120 seconds'),strftime('%Y-%m-%dT%H:%M:%fZ','now'))""")
    return {"callback_url": redirect + "?" + url.urlencode({"code": code, "state": fields["state"]})}


def register():
    global vault
    with lock:
        if vault is not None:
            raise RuntimeError("vault already started")
        vault = subprocess.Popen([VAULT], cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                 text=True, start_new_session=True)
        for line in vault.stdout:
            if "Staging vault registered" in line:
                check_hub(True)
                print("Vault registered", flush=True)
                return {"registered": True}
        raise RuntimeError("synthetic vault failed to register")


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.headers.get("Origin") or self.headers.get("Host") != "127.0.0.1:8766":
            return self.send_error(403)
        try:
            if self.path == "/register-vault":
                result = register()
            elif self.path == "/callback":
                size = int(self.headers.get("Content-Length", "0"))
                if not 1 <= size <= 8192:
                    raise ValueError("body size")
                result = callback(json.loads(self.rfile.read(size))["start_url"])
                print("Synthetic PKCE callback issued", flush=True)
            else:
                return self.send_error(404)
            body = json.dumps(result).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except Exception as exc:
            print("Fixture error", type(exc).__name__, flush=True)
            self.send_error(500)


def run():
    with ThreadingHTTPServer(("127.0.0.1", 8766), Handler) as server:
        setup()
        try:
            check_hub(False)
            print("Ready for phone before vault", flush=True)
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            if vault and vault.poll() is None:
                vault.send_signal(signal.SIGINT)
                try:
                    vault.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    vault.kill()
                    vault.wait()
            execute(f"DELETE FROM users WHERE id='{RUN}' AND google_sub='{RUN}'")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    run()
