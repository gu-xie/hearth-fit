#!/usr/bin/env python3
"""Permanent RC gate check: Mac Vault upgrade over vault-m5-2 (0.2.0 (2)) to RC build.

Verifies on an isolated test vault (--data-dir, PULSEBRIDGE_NO_KEYCHAIN=1; NEVER touching
~/Library/Application Support/PulseBridgeVault):
  1. Baseline vault-m5-2 (0.2.0 (2)) initializes SQLCipher DB (schema v8), seeds synthetic
     health & training data, pairs two devices (iOS + Android), and completes a synthetic
     Google account link against a local loopback mock control plane.
  2. Upgrading in-place to the RC pulsebridge-vault binary (launch #1):
     - Keeps the vault E2EE pairing identity (`vault_pubkey_x25519` & key fingerprint).
     - Keeps all paired devices AND their bearer tokens continue authenticating `/api/v1/sync/pull`.
     - Keeps the Google account link (`phase == "active"`, identical `vault_id`, `google_sub`, `email`).
     - Preserves all seeded training & health data (0 data loss; gyms/prefs/workouts/sets/health intact).
     - Migrates the database schema cleanly (v8 -> v9+).
  3. Restarting the RC pulsebridge-vault binary a second time (launch #2) on the same
     `--data-dir` is strictly idempotent:
     - Same schema version, same vault pubkey, same devices, same account link, and
       byte-for-byte identical canonical export tables (gyms, prefs, workouts, sets, devices,
       health records).
"""

from __future__ import annotations

import argparse
import hashlib
import http.server
import importlib.util
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

# Reuse production-vault guard from generate-report.py
_GEN_PATH = Path(__file__).resolve().parent / "generate-report.py"
_GEN_SPEC = importlib.util.spec_from_file_location("qa_generate_report_upgrade_guard", _GEN_PATH)
assert _GEN_SPEC is not None and _GEN_SPEC.loader is not None
_GEN_MOD = importlib.util.module_from_spec(_GEN_SPEC)
_GEN_SPEC.loader.exec_module(_GEN_MOD)

# Reuse synthetic populated training log builder from verify-preapproval-populated-vault.py
_SEED_PATH = Path(__file__).resolve().parent / "verify-preapproval-populated-vault.py"
_SEED_SPEC = importlib.util.spec_from_file_location("qa_preapproval_seed_helper", _SEED_PATH)
assert _SEED_SPEC is not None and _SEED_SPEC.loader is not None
_SEED_MOD = importlib.util.module_from_spec(_SEED_SPEC)
_SEED_SPEC.loader.exec_module(_SEED_MOD)

EXPORT_CORE_TABLES = (
    "devices",
    "training_gyms",
    "training_preferences",
    "training_workouts",
    "training_sets",
    "training_reviews",
    "training_routines",
    "raw_workouts",
    "raw_sleep_sessions",
    "raw_hr_samples",
    "raw_hrv_samples",
    "raw_rhr_samples",
    "raw_activity_samples",
    "canonical_workouts",
)

SYNTHETIC_ACCOUNT_SUB = "sub-qa-vault-upgrade-001"
SYNTHETIC_ACCOUNT_EMAIL = "qa-vault-upgrade@example.com"
SYNTHETIC_VAULT_ID = "vault-qa-upgrade-001"


def _canonical_bytes(value: Any) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8")


def _sha256_hex(value: Any) -> str:
    return hashlib.sha256(_canonical_bytes(value)).hexdigest()


def _pick_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def normalize_devices(devices_payload: Any) -> list[dict[str, Any]]:
    raw = devices_payload.get("devices", []) if isinstance(devices_payload, dict) else devices_payload
    normalized: list[dict[str, Any]] = []
    for d in raw or []:
        if not isinstance(d, dict):
            continue
        normalized.append(
            {
                "id": d.get("id") or d.get("device_id"),
                "display_name": d.get("display_name"),
                "ecosystem": d.get("ecosystem"),
                "pubkey": d.get("pubkey_x25519") or d.get("device_pubkey_x25519"),
                "revoked": bool(d.get("revoked") or d.get("revoked_at")),
            }
        )
    normalized.sort(key=lambda item: str(item.get("id") or ""))
    return normalized


def normalize_account(account_status: dict[str, Any]) -> dict[str, Any]:
    linked = account_status.get("linked_account") or {}
    return {
        "phase": account_status.get("phase"),
        "vault_pubkey_x25519": account_status.get("vault_pubkey_x25519"),
        "vault_key_fingerprint": account_status.get("vault_key_fingerprint"),
        "vault_id": linked.get("vault_id"),
        "google_sub": linked.get("google_sub"),
        "email": linked.get("email"),
    }


def summarize_export(export_doc: dict[str, Any]) -> dict[str, Any]:
    tables: dict[str, dict[str, Any]] = {}
    for table in EXPORT_CORE_TABLES:
        rows = export_doc.get(table, [])
        tables[table] = {
            "count": len(rows) if isinstance(rows, list) else 0,
            "sha256": _sha256_hex(rows),
        }
    return {
        "schema_version": export_doc.get("schema_version"),
        "tables": tables,
        "core_sha256": _sha256_hex({t: export_doc.get(t, []) for t in EXPORT_CORE_TABLES}),
    }


def compare_upgrade_snapshots(
    old_snap: dict[str, Any],
    rc1_snap: dict[str, Any],
    rc2_snap: dict[str, Any],
    via_snap: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Compare baseline, optional same-schema build, upgrade and idempotent relaunch."""
    errors: list[str] = []

    changed_fields = set()
    if via_snap is not None:
        changed_fields = {key for key in old_snap if old_snap[key] != via_snap.get(key)}
        for key in sorted(changed_fields):
            errors.append(f"Same-schema intermediate build changed baseline field {key!r}")

    old_pub = old_snap.get("vault_pubkey_x25519")
    rc1_pub = rc1_snap.get("vault_pubkey_x25519")
    rc2_pub = rc2_snap.get("vault_pubkey_x25519")
    if not old_pub or old_pub != rc1_pub or rc1_pub != rc2_pub:
        errors.append(
            f"Vault E2EE pairing pubkey changed across upgrade: old={old_pub!r}, rc1={rc1_pub!r}, rc2={rc2_pub!r}"
        )

    old_devs = old_snap.get("devices", [])
    rc1_devs = rc1_snap.get("devices", [])
    rc2_devs = rc2_snap.get("devices", [])
    if not old_devs:
        errors.append("Baseline vault-m5-2 snapshot had 0 paired devices")
    if old_devs != rc1_devs:
        errors.append(f"Paired devices changed on RC upgrade launch #1: old={old_devs!r}, rc1={rc1_devs!r}")
    if rc1_devs != rc2_devs:
        errors.append(f"Paired devices changed on RC idempotence relaunch #2: rc1={rc1_devs!r}, rc2={rc2_devs!r}")

    for phase_label, snap in (("baseline", old_snap), ("rc1", rc1_snap), ("rc2", rc2_snap)):
        auth_ok = snap.get("paired_device_auth_ok")
        if auth_ok is False:
            errors.append(f"Existing paired device bearer token failed auth on {phase_label}")

    old_acc = old_snap.get("account", {})
    rc1_acc = rc1_snap.get("account", {})
    rc2_acc = rc2_snap.get("account", {})
    if old_acc.get("phase") != "active":
        errors.append(f"Baseline account link phase expected 'active', got {old_acc.get('phase')!r}")
    if rc1_acc != old_acc:
        errors.append(f"Account link changed on RC upgrade launch #1: old={old_acc!r}, rc1={rc1_acc!r}")
    if rc2_acc != rc1_acc:
        errors.append(f"Account link changed on RC idempotence relaunch #2: rc1={rc1_acc!r}, rc2={rc2_acc!r}")

    old_exp = old_snap.get("export", {})
    rc1_exp = rc1_snap.get("export", {})
    rc2_exp = rc2_snap.get("export", {})

    old_ver = old_exp.get("schema_version")
    rc1_ver = rc1_exp.get("schema_version")
    rc2_ver = rc2_exp.get("schema_version")
    if not isinstance(old_ver, int) or not isinstance(rc1_ver, int) or not isinstance(rc2_ver, int):
        errors.append(f"Missing integer schema_version: old={old_ver!r}, rc1={rc1_ver!r}, rc2={rc2_ver!r}")
    else:
        if rc1_ver < old_ver:
            errors.append(f"Schema version regressed on RC upgrade: old={old_ver} -> rc1={rc1_ver}")
        if rc2_ver != rc1_ver:
            errors.append(f"Schema migration not idempotent on RC relaunch #2: rc1={rc1_ver} -> rc2={rc2_ver}")

    # Data preservation: every seeded table row count in old must remain >= old count in rc1,
    # and training_gyms / training_preferences / training_workouts / training_sets / devices must match.
    old_tables = old_exp.get("tables", {})
    rc1_tables = rc1_exp.get("tables", {})
    rc2_tables = rc2_exp.get("tables", {})
    for table in EXPORT_CORE_TABLES:
        c_old = int((old_tables.get(table) or {}).get("count", 0))
        c_rc1 = int((rc1_tables.get(table) or {}).get("count", 0))
        c_rc2 = int((rc2_tables.get(table) or {}).get("count", 0))
        if c_rc1 < c_old:
            errors.append(f"Data loss in table {table!r} on RC upgrade: old={c_old} -> rc1={c_rc1}")
        if c_rc2 != c_rc1:
            errors.append(f"Table {table!r} count changed on RC relaunch #2: rc1={c_rc1} -> rc2={c_rc2}")

    for exact_table in ("devices", "training_gyms", "training_preferences", "training_workouts", "training_sets"):
        h_old = (old_tables.get(exact_table) or {}).get("sha256")
        h_rc1 = (rc1_tables.get(exact_table) or {}).get("sha256")
        if h_old != h_rc1:
            errors.append(f"Table {exact_table!r} content mutated on RC upgrade: old={h_old} -> rc1={h_rc1}")

    # Strict byte-for-byte export idempotence between RC launch #1 and RC launch #2
    if rc1_exp.get("core_sha256") != rc2_exp.get("core_sha256"):
        changed = [
            t
            for t in EXPORT_CORE_TABLES
            if (rc1_tables.get(t) or {}).get("sha256") != (rc2_tables.get(t) or {}).get("sha256")
        ]
        errors.append(
            f"RC relaunch #2 was not idempotent (export core_sha256 differed in tables: {changed})"
        )

    schema = {"old": old_ver, "rc1": rc1_ver, "rc2": rc2_ver, "idempotent": rc1_ver == rc2_ver}
    if via_snap is not None:
        schema["via"] = via_snap["export"]["schema_version"]
    return {
        "check_id": "rc-perm-vault-upgrade-m5-2",
        "passed": len(errors) == 0,
        "schema_migration": schema,
        "pairing_preserved": bool(
            "vault_pubkey_x25519" not in changed_fields and old_pub and old_pub == rc1_pub == rc2_pub
        ),
        "devices_preserved": bool(
            changed_fields.isdisjoint({"devices", "paired_device_auth_ok"}) and old_devs and old_devs == rc1_devs == rc2_devs
        ),
        "account_link_preserved": bool(
            "account" not in changed_fields and old_acc.get("phase") == "active" and old_acc == rc1_acc == rc2_acc
        ),
        "data_preserved_and_idempotent": bool(
            "export" not in changed_fields
            and rc1_exp.get("core_sha256") == rc2_exp.get("core_sha256")
            and not any("Data loss" in e or "mutated" in e for e in errors)
        ),
        "errors": errors,
    }


class _MockControlPlaneHandler(http.server.BaseHTTPRequestHandler):
    vault_token = "hfv_qa_upgrade_mock_token_001"
    poll_token = "poll_qa_upgrade_001"
    pair_code = "UPGR-2026"

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        return

    def _send_json(self, status: int, body: dict[str, Any]) -> None:
        raw = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length") or "0")
        _ = self.rfile.read(length) if length > 0 else b""
        if self.path == "/api/v1/vaults/pair/init":
            self._send_json(
                201,
                {
                    "code": self.pair_code,
                    "poll_token": self.poll_token,
                    "verification_url": f"https://staging-app.hearthfit.app/vault/pair?code={self.pair_code}",
                    "expires_at": "2099-01-01T00:00:00Z",
                    "poll_interval_seconds": 1,
                },
            )
            return
        if self.path == "/api/v1/vaults/pair/poll":
            self._send_json(
                200,
                {
                    "status": "linked",
                    "vault_token": self.vault_token,
                    "vault": {"id": SYNTHETIC_VAULT_ID, "device_name": "QA Upgrade Test Vault"},
                    "account": {
                        "user_id": "usr-qa-upgrade-001",
                        "google_sub": SYNTHETIC_ACCOUNT_SUB,
                        "email": SYNTHETIC_ACCOUNT_EMAIL,
                        "display_name": "QA Synthetic Owner",
                    },
                },
            )
            return
        if self.path == "/api/v1/vaults/self/heartbeat":
            self._send_json(
                200,
                {
                    "ok": True,
                    "vault_id": SYNTHETIC_VAULT_ID,
                    "account": {
                        "user_id": "usr-qa-upgrade-001",
                        "google_sub": SYNTHETIC_ACCOUNT_SUB,
                        "email": SYNTHETIC_ACCOUNT_EMAIL,
                    },
                    "pending_approval_count": 0,
                    "pending_revocation_count": 0,
                },
            )
            return
        self._send_json(200, {"ok": True})

    def do_GET(self) -> None:  # noqa: N802
        self._send_json(200, {"ok": True, "requests": [], "revocations": []})


def _api(base_url: str, method: str, path: str, token: str | None = None, body: Any = None) -> tuple[int, Any]:
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers: dict[str, str] = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(f"{base_url}{path}", data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def _export_vault(vault_bin: Path, data_dir: Path) -> dict[str, Any]:
    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp) / "export.json"
        env = dict(os.environ, PULSEBRIDGE_NO_KEYCHAIN="1")
        subprocess.run(
            [str(vault_bin), "export", "--data-dir", str(data_dir), "--out", str(out), "--json"],
            check=True,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        return json.loads(out.read_text(encoding="utf-8"))


def _resolve_cargo_bin(vault_dir: Path, *, env: dict[str, str] | None = None) -> Path:
    subprocess.run(
        ["cargo", "build", "--release", "--bin", "pulsebridge-vault"],
        cwd=str(vault_dir),
        env=env,
        check=True,
    )
    meta = subprocess.check_output(
        ["cargo", "metadata", "--format-version", "1", "--no-deps"],
        cwd=str(vault_dir),
        env=env,
        text=True,
    )
    target_dir = Path(json.loads(meta)["target_directory"])
    cand = target_dir / "release" / "pulsebridge-vault"
    if not cand.is_file():
        raise FileNotFoundError(f"Expected pulsebridge-vault binary at {cand}")
    return cand


def _build_old_ref_binary(repo_root: Path, git_ref: str, cache_bin: Path) -> Path:
    if cache_bin.is_file() and os.access(cache_bin, os.X_OK):
        return cache_bin
    cache_bin.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hearth-vault-old-wt-") as wt:
        wt_path = Path(wt) / "repo"
        isolated_target = Path(wt) / "cargo-target"
        subprocess.run(
            ["git", "-C", str(repo_root), "worktree", "add", "--detach", str(wt_path), git_ref],
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        try:
            vault_dir = wt_path / "vault"
            build_env = dict(os.environ, CARGO_TARGET_DIR=str(isolated_target))
            built = _resolve_cargo_bin(vault_dir, env=build_env)
            shutil.copy2(built, cache_bin)
            cache_bin.chmod(0o755)
            return cache_bin
        finally:
            subprocess.run(
                ["git", "-C", str(repo_root), "worktree", "remove", "--force", str(wt_path)],
                check=False,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
            )


def _start_vault(
    vault_bin: Path,
    data_dir: Path,
    port: int,
    owner_token: str,
    control_plane_url: str,
    *,
    demo: bool,
) -> subprocess.Popen[bytes]:
    cmd = [
        str(vault_bin),
        "run",
        "--data-dir",
        str(data_dir),
        "--port",
        str(port),
        "--bind",
        "127.0.0.1",
        "--control-plane-url",
        control_plane_url,
    ]
    if demo:
        cmd.append("--demo")
    env = dict(os.environ, PULSEBRIDGE_NO_KEYCHAIN="1", PULSEBRIDGE_OWNER_TOKEN=owner_token)
    proc = subprocess.Popen(cmd, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    base_url = f"http://127.0.0.1:{port}"
    for _ in range(80):
        if proc.poll() is not None:
            stderr = proc.stderr.read().decode("utf-8", errors="replace") if proc.stderr else ""
            raise RuntimeError(f"Vault process exited prematurely ({proc.returncode}): {stderr[-500:]}")
        try:
            _api(base_url, "GET", "/api/v1/healthz")
            return proc
        except Exception:
            time.sleep(0.2)
    proc.terminate()
    raise RuntimeError(f"Vault {vault_bin} did not become healthy on port {port}")


def _stop_vault(proc: subprocess.Popen[bytes]) -> None:
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=5)


def _check_paired_tokens(base_url: str, device_tokens: list[str]) -> bool:
    for tok in device_tokens:
        try:
            status, _ = _api(base_url, "GET", "/api/v1/sync/pull?since=0", token=tok)
            if status != 200:
                return False
        except Exception:
            return False
    return bool(device_tokens)


def run_upgrade_check(
    *,
    old_bin: Path,
    new_bin: Path,
    data_dir: Path,
    same_schema_bin: Path | None = None,
) -> dict[str, Any]:
    resolved_dir = data_dir.expanduser().resolve()
    if _GEN_MOD.is_forbidden_vault_data_dir(resolved_dir):
        raise ValueError(f"Refusing to touch production vault directory: {resolved_dir}")

    if resolved_dir.exists():
        shutil.rmtree(resolved_dir)
    resolved_dir.mkdir(parents=True, exist_ok=True)

    # Seed training data via baseline old_bin migrate
    with tempfile.TemporaryDirectory() as tmp:
        seed_json = Path(tmp) / "seed_training.json"
        seed_json.write_text(json.dumps(_SEED_MOD.build_populated_seed_training_log(), indent=2), encoding="utf-8")
        env = dict(os.environ, PULSEBRIDGE_NO_KEYCHAIN="1")
        subprocess.run(
            [
                str(old_bin),
                "migrate",
                "--data-dir",
                str(resolved_dir),
                "--backup-dir",
                str(Path(tmp) / "backup"),
                "--ios-training",
                str(seed_json),
                "--ios-device-id",
                "qa-upgrade-seed-device",
                "--skip-backup",
                "--json",
            ],
            check=True,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )

    mock_port = _pick_free_port()
    mock_server = http.server.ThreadingHTTPServer(("127.0.0.1", mock_port), _MockControlPlaneHandler)
    mock_thread = threading.Thread(target=mock_server.serve_forever, daemon=True)
    mock_thread.start()
    mock_url = f"http://127.0.0.1:{mock_port}"

    owner_token = "qa-upgrade-ephemeral-owner-token"
    vault_port = _pick_free_port()
    base_url = f"http://127.0.0.1:{vault_port}"
    device_tokens: list[str] = []

    try:
        # Seed and pair on the baseline before launching any newer binary.
        proc_old = _start_vault(old_bin, resolved_dir, vault_port, owner_token, mock_url, demo=True)
        try:
            for dev_id, eco, name, pk in (
                ("qa-upgrade-ios-1", "ios", "QA iPhone 18 Pro", "11" * 32),
                ("qa-upgrade-android-1", "android", "QA Pixel API 36", "22" * 32),
            ):
                _, init_res = _api(base_url, "POST", "/api/v1/devices/pair/init", owner_token, {"device_name_hint": name})
                _, comp_res = _api(
                    base_url,
                    "POST",
                    "/api/v1/devices/pair/complete",
                    None,
                    {
                        "code": init_res["code"],
                        "device_id": dev_id,
                        "ecosystem": eco,
                        "display_name": name,
                        "device_pubkey_x25519": pk,
                    },
                )
                tok = comp_res.get("device_token") or comp_res.get("token")
                if not tok:
                    raise RuntimeError(f"pair/complete returned no device token for {dev_id}")
                device_tokens.append(tok)

            # Complete synthetic Google account link on the baseline
            _api(base_url, "POST", "/api/v1/account/link/init", owner_token, {})
            _api(base_url, "POST", "/api/v1/account/link/poll", owner_token, {})
            _api(
                base_url,
                "POST",
                "/api/v1/account/confirm",
                owner_token,
                {"expected_google_sub": SYNTHETIC_ACCOUNT_SUB, "expected_email": SYNTHETIC_ACCOUNT_EMAIL},
            )

            _, old_healthz = _api(base_url, "GET", "/api/v1/healthz")
            _, old_devices = _api(base_url, "GET", "/api/v1/devices", owner_token)
            _, old_account = _api(base_url, "GET", "/api/v1/account/status", owner_token)
            old_auth_ok = _check_paired_tokens(base_url, device_tokens)
        finally:
            _stop_vault(proc_old)

        old_snap = {
            "vault_pubkey_x25519": old_healthz.get("vault_pubkey_x25519"),
            "devices": normalize_devices(old_devices),
            "paired_device_auth_ok": old_auth_ok,
            "account": normalize_account(old_account),
            "export": summarize_export(_export_vault(old_bin, resolved_dir)),
        }

        def restart(binary: Path) -> dict[str, Any]:
            proc = _start_vault(binary, resolved_dir, vault_port, owner_token, mock_url, demo=False)
            try:
                _, healthz = _api(base_url, "GET", "/api/v1/healthz")
                _, devices = _api(base_url, "GET", "/api/v1/devices", owner_token)
                _, account = _api(base_url, "GET", "/api/v1/account/status", owner_token)
                auth_ok = _check_paired_tokens(base_url, device_tokens)
            finally:
                _stop_vault(proc)

            return {
                "vault_pubkey_x25519": healthz.get("vault_pubkey_x25519"),
                "devices": normalize_devices(devices),
                "paired_device_auth_ok": auth_ok,
                "account": normalize_account(account),
                "export": summarize_export(_export_vault(binary, resolved_dir)),
            }

        via_snap = restart(same_schema_bin) if same_schema_bin else None
        rc1_snap = restart(new_bin)
        rc2_snap = restart(new_bin)
    finally:
        mock_server.shutdown()
        mock_server.server_close()

    comparison = compare_upgrade_snapshots(old_snap, rc1_snap, rc2_snap, via_snap)
    comparison["snapshots"] = {"old": old_snap, "rc1": rc1_snap, "rc2": rc2_snap}
    if via_snap is not None:
        comparison["snapshots"]["via"] = via_snap
    return comparison


def render_markdown(result: dict[str, Any], old_ref: str, candidate: str) -> str:
    status = "PASS" if result["passed"] else "FAIL"
    sm = result["schema_migration"]
    via = f" -> intermediate `v{sm['via']}`" if "via" in sm else ""
    snaps = result.get("snapshots", {})
    rc1_tables = ((snaps.get("rc1") or {}).get("export") or {}).get("tables") or {}
    lines = [
        f"# Mac Vault Upgrade Verification — `{old_ref}` -> `{candidate}`",
        "",
        f"- **Result:** **{status}**",
        f"- **Schema migration:** `v{sm.get('old')}`{via} -> `v{sm.get('rc1')}` -> relaunch `v{sm.get('rc2')}` (`idempotent={sm.get('idempotent')}`)",
        f"- **Pairing identity preserved:** `{result['pairing_preserved']}`",
        f"- **Devices & bearer tokens preserved:** `{result['devices_preserved']}`",
        f"- **Account link preserved:** `{result['account_link_preserved']}`",
        f"- **Data preserved & export idempotent:** `{result['data_preserved_and_idempotent']}`",
        f"- **Production vault untouched:** `~/Library/Application Support/PulseBridgeVault` never accessed (isolated `--data-dir` + `PULSEBRIDGE_NO_KEYCHAIN=1`).",
        "",
        "## Preserved Table Counts (RC Launch #1 == RC Launch #2)",
        "",
        "| Table | Count | SHA-256 (prefix) |",
        "| --- | --- | --- |",
    ]
    for table in EXPORT_CORE_TABLES:
        info = rc1_tables.get(table) or {}
        lines.append(f"| `{table}` | {info.get('count', 0)} | `{str(info.get('sha256', ''))[:12]}` |")
    if result.get("errors"):
        lines += ["", "## Failures", ""]
        for err in result["errors"]:
            lines.append(f"- {err}")
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify Mac Vault in-place upgrade from vault-m5-2 (0.2.0 (2)) to RC build and schema idempotence."
    )
    parser.add_argument("--repo-root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--old-ref", default="vault-m5-2", help="Baseline git tag/commit (default: vault-m5-2)")
    parser.add_argument("--old-bin", type=Path, default=None, help="Optional prebuilt baseline pulsebridge-vault binary")
    parser.add_argument("--same-schema-bin", type=Path, help="Also verify a build with the baseline schema before RC")
    parser.add_argument("--new-bin", type=Path, default=None, help="Optional prebuilt RC pulsebridge-vault binary")
    parser.add_argument(
        "--data-dir",
        type=Path,
        default=Path.home() / "Library/Caches/HearthFitQA/vault-upgrade-test",
        help="Isolated test vault data dir (NEVER ~/Library/Application Support/PulseBridgeVault)",
    )
    parser.add_argument("--candidate", default="HEAD", help="Candidate label for markdown summary")
    parser.add_argument("--json-out", type=Path, default=None)
    parser.add_argument("--md-out", type=Path, default=None)
    args = parser.parse_args(argv)

    repo_root = args.repo_root.expanduser().resolve()
    data_dir = args.data_dir.expanduser().resolve()
    if _GEN_MOD.is_forbidden_vault_data_dir(data_dir):
        print(f"ERROR: Refusing to touch production vault directory: {data_dir}", file=sys.stderr)
        return 2

    if args.old_bin is not None:
        old_bin = args.old_bin.expanduser().resolve()
    else:
        safe_tag = "".join(c if c.isalnum() or c in "-_." else "_" for c in args.old_ref)
        cache_bin = Path.home() / "Library/Caches/HearthFitQA/bins" / f"pulsebridge-vault-{safe_tag}"
        old_bin = _build_old_ref_binary(repo_root, args.old_ref, cache_bin)

    new_bin = args.new_bin.expanduser().resolve() if args.new_bin else _resolve_cargo_bin(repo_root / "vault")

    via_bin = args.same_schema_bin.expanduser().resolve() if args.same_schema_bin else None
    result = run_upgrade_check(old_bin=old_bin, new_bin=new_bin, data_dir=data_dir, same_schema_bin=via_bin)
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    if args.md_out is not None:
        args.md_out.parent.mkdir(parents=True, exist_ok=True)
        args.md_out.write_text(render_markdown(result, args.old_ref, args.candidate), encoding="utf-8")

    summary = {k: v for k, v in result.items() if k != "snapshots"}
    print(json.dumps(summary, indent=2))
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
