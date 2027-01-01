#!/usr/bin/env python3
"""#137: upgrade a disposable 0.2.1 store, connect via the local Worker, then try both manual routes."""
import argparse
import json
import re
import runpy
import secrets
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from contextlib import contextmanager
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
upgrade = runpy.run_path(str(ROOT / "scripts/qa/verify-mac-vault-upgrade.py"))
api = upgrade["_api"]
INIT = "/api/v1/devices/pair/init"
COMPLETE = "/api/v1/devices/pair/complete"


class ConnectForm(HTMLParser):
    def __init__(self):
        super().__init__()
        self.fields = {}

    def handle_starttag(self, tag, attrs):
        if tag == "input":
            field = dict(attrs)
            if field.get("type") != "hidden":
                raise RuntimeError("Unexpected manual input in Mac handoff")
            self.fields[field["name"]] = field["value"]


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


@contextmanager
def local_worker():
    with subprocess.Popen(
        ["node_modules/.bin/vite-node", "src/__tests__/handoffFixture.ts"],
        cwd=ROOT / "cloud", stdin=subprocess.PIPE, stdout=subprocess.PIPE,
    ) as worker:
        try:
            fixture = json.loads(worker.stdout.readline())
            if not re.fullmatch(r"http://127\.0\.0\.1:\d+", fixture["origin"]):
                raise RuntimeError("Expected a loopback Worker")
            yield fixture["origin"], fixture["cookie"]
        finally:
            worker.stdin.close()
            try:
                worker.wait(timeout=10)
            except subprocess.TimeoutExpired:
                worker.kill()


def connect(base, owner, origin, cookie):
    _, start = api(base, "POST", "/api/v1/account/google/start", owner, {"replace": False})
    if not start["url"].startswith(origin + "/api/v1/auth/mobile/start?"):
        raise RuntimeError("Unexpected sign-in destination")
    web = urllib.request.build_opener(NoRedirect())
    headers = {"Cookie": cookie, "Origin": "http://127.0.0.1"}
    with web.open(urllib.request.Request(start["url"], headers=headers), timeout=10) as page:
        html = page.read().decode()
    form = ConnectForm()
    form.feed(html)
    if ">Connect</button>" not in html or set(form.fields) != {"redirect_uri", "code_challenge", "state"}:
        raise RuntimeError("Expected the one-click Mac Connect form")
    redirect = form.fields["redirect_uri"]
    if not re.fullmatch(r"http://127\.0\.0\.1:\d+/callback", redirect):
        raise RuntimeError("Expected a loopback callback")
    request = urllib.request.Request(origin + "/api/v1/auth/mac/connect",
                                     urllib.parse.urlencode(form.fields).encode(), headers)
    try:
        web.open(request, timeout=10)
    except urllib.error.HTTPError as response:
        location = response.headers.get("Location", "")
        if response.code != 303 or not location.startswith(redirect + "?"):
            raise RuntimeError(f"Invalid Connect response (HTTP {response.code})") from None
    else:
        raise RuntimeError("Missing Mac callback")
    with web.open(location, timeout=10):
        pass
    for _ in range(50):
        _, account = api(base, "GET", "/api/v1/account/status", owner)
        if account["phase"] == "active":
            with web.open(urllib.request.Request(origin + "/api/v1/vaults/hub", headers=headers), timeout=10) as hub:
                vault = json.load(hub)["vault"]
            if vault and vault["id"] == account["linked_account"]["vault_id"] and vault["online"]:
                print("Web handoff active, hub sees upgraded vault", vault["version"])
                return
        time.sleep(0.2)
    raise RuntimeError("Upgraded vault did not become active and online")


def refused(base, path, auth, body):
    try:
        status, data = api(base, "POST", path, auth, body)
    except urllib.error.HTTPError as response:
        status, data = response.code, json.load(response)
    print(path, "HTTP", status)
    return (status == 410 and data.get("code") == "manual_pairing_retired"
            and set(data) == {"error", "code"} and bool(data["error"]))


def check(old, candidate):
    with tempfile.TemporaryDirectory() as tmp, local_worker() as (origin, cookie):
        owner = secrets.token_hex(32)
        port = upgrade["_pick_free_port"]()
        base = f"http://127.0.0.1:{port}"
        phone = {"device_id": "qa-existing", "ecosystem": "ios", "display_name": "Existing phone",
                 "device_pubkey_x25519": secrets.token_hex(32)}
        proc = upgrade["_start_vault"](old, Path(tmp), port, owner, origin, demo=False)
        try:
            _, first = api(base, "POST", INIT, owner, {})
            _, existing = api(base, "POST", COMPLETE, None, {**phone, "code": first["code"]})
            _, pending = api(base, "POST", INIT, owner, {})
        finally:
            upgrade["_stop_vault"](proc)

        for launch in range(2):
            proc = upgrade["_start_vault"](candidate, Path(tmp), port, owner, origin, demo=False)
            try:
                if launch == 0:
                    connect(base, owner, origin, cookie)
                _, account = api(base, "GET", "/api/v1/account/status", owner)
                if account["phase"] != "active":
                    raise RuntimeError("Account link did not survive restart")
                _, before = api(base, "GET", "/api/v1/devices", owner)
                init_ok = refused(base, INIT, owner, {"device_name_hint": "Synthetic phone"})
                complete_ok = refused(base, COMPLETE, None, {
                    **phone, "code": pending["code"], "device_id": "qa-new",
                    "device_pubkey_x25519": secrets.token_hex(32),
                })
                _, after = api(base, "GET", "/api/v1/devices", owner)
                if not init_ok or not complete_ok or before != after:
                    raise RuntimeError("Manual pairing still available or device list changed")
                if not upgrade["_check_paired_tokens"](base, [existing["device_token"]]):
                    raise RuntimeError("Pre-upgrade credential stopped syncing")
                print("Launch", launch + 1, "preserved existing sync and refused manual pairing")
            finally:
                upgrade["_stop_vault"](proc)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--old-bin", type=Path)
    parser.add_argument("--new-bin", type=Path)
    args = parser.parse_args()
    baseline = args.old_bin or upgrade["_build_old_ref_binary"](
        ROOT, "vault-m5-3", Path.home() / "Library/Caches/HearthFitQA/bins/pulsebridge-vault-vault-m5-3")
    check(baseline, args.new_bin or upgrade["_resolve_cargo_bin"](ROOT / "vault"))
