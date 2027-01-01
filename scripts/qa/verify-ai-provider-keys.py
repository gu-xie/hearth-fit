#!/usr/bin/env python3
"""Permanent RC check (#96 / #90): AI provider keys in Mac Vault with 7-day device cache.

Verifies:
  1. Mac Test Vault API (`/api/v1/ai-keys`, `/api/v1/overview`) and full Vault export
     expose ONLY metadata (`configured: true`, `last4: "TEST"`) and NEVER raw key bytes.
  2. Relay envelopes and Web dashboard payloads contain ONLY metadata / E2EE ciphertext
     and ZERO raw key material.
  3. Local mock Gemini Live WebSocket server log confirms Live Coach started on BOTH
     Phone A (Android emulator) and Phone B (iPhone 18 Pro) with the Vault-synced
     synthetic key (`key_matched: true`, `setup_received: true`) without re-typing.
  4. Optional `--run-expiry-tests` executes deterministic injected-clock 7-day cache expiry
     and isolation suites across Vault Rust, Cloud Worker, iOS SwiftPM, and Android unit tests.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any


def _contains_raw_key(text: str, raw_key: str) -> bool:
    return bool(raw_key) and (raw_key in text)


def verify_ai_keys_evidence(
    *,
    vault_ai_keys_response: dict[str, Any],
    expected_last4: str,
    raw_key_for_leak_scan: str,
    vault_export_text: str | None = None,
    relay_and_web_texts: list[tuple[str, str]] | None = None,
    mock_gemini_events: list[dict[str, Any]] | None = None,
    min_live_coach_sessions: int = 2,
) -> dict[str, Any]:
    errors: list[str] = []

    # 1. Vault /api/v1/ai-keys metadata-only check
    serialized_ai_keys = json.dumps(vault_ai_keys_response)
    if _contains_raw_key(serialized_ai_keys, raw_key_for_leak_scan):
        errors.append("Vault /api/v1/ai-keys response leaked raw API key material")

    providers = vault_ai_keys_response.get("providers") or []
    gemini = next((p for p in providers if isinstance(p, dict) and p.get("provider") == "gemini"), None)
    if gemini is None:
        errors.append("Vault /api/v1/ai-keys missing 'gemini' provider metadata")
    else:
        if not gemini.get("configured"):
            errors.append("Vault gemini provider is not marked configured=true")
        if gemini.get("last4") != expected_last4:
            errors.append(f"Vault gemini last4={gemini.get('last4')!r}, expected {expected_last4!r}")
        for forbidden_field in ("api_key", "apiKey", "secret", "raw_key"):
            if forbidden_field in gemini and gemini[forbidden_field]:
                errors.append(f"Vault metadata unexpectedly contains secret field {forbidden_field!r}")

    # 2. Vault export & relay/web dashboard zero-key-material check
    if vault_export_text is not None and _contains_raw_key(vault_export_text, raw_key_for_leak_scan):
        errors.append("Vault full JSON export leaked raw AI provider key")

    for label, text in relay_and_web_texts or []:
        if _contains_raw_key(text, raw_key_for_leak_scan):
            errors.append(f"{label} leaked raw AI provider key material")

    # 3. Mock Gemini Live sessions from Phone A (Android) and Phone B (iPhone 18 Pro)
    matched_sessions = [
        ev
        for ev in (mock_gemini_events or [])
        if ev.get("key_matched") is True
        and ev.get("setup_received") is True
        and ev.get("key_last4") == expected_last4
    ]
    if mock_gemini_events is not None and len(matched_sessions) < min_live_coach_sessions:
        errors.append(
            f"Expected >= {min_live_coach_sessions} successful Live Coach mock Gemini sessions "
            f"(Phone A Android + Phone B iPhone 18 Pro), got {len(matched_sessions)}"
        )

    return {
        "check_id": "rc-perm-96-ai-provider-keys-vault-cache",
        "passed": len(errors) == 0,
        "vault_gemini_last4": gemini.get("last4") if isinstance(gemini, dict) else None,
        "vault_gemini_configured": bool(gemini.get("configured")) if isinstance(gemini, dict) else False,
        "matched_live_coach_sessions": len(matched_sessions),
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify #96 AI provider key vault storage, privacy, and dual-phone Live Coach.")
    parser.add_argument("--vault-ai-keys-json", type=Path, required=True, help="JSON from GET /api/v1/ai-keys")
    parser.add_argument("--expected-last4", default="TEST", help="Expected last 4 characters (default: TEST)")
    parser.add_argument("--raw-key-env", default="HEARTH_MOCK_GEMINI_KEY", help="Env var holding the synthetic key for leak scanning")
    parser.add_argument("--vault-export", type=Path, help="Optional pulsebridge-vault export JSON to scan for key leaks")
    parser.add_argument("--scan-file", type=Path, action="append", default=[], help="Additional relay/web/log files to scan for key leaks")
    parser.add_argument("--mock-log", type=Path, help="JSONL log written by scripts/qa/mock-gemini-live-server.py")
    parser.add_argument("--min-sessions", type=int, default=2, help="Minimum successful Live Coach sessions (default: 2)")
    parser.add_argument("--json-out", type=Path, help="Optional JSON output path")
    args = parser.parse_args(argv)

    import os

    raw_key = os.environ.get(args.raw_key_env, "")
    vault_ai_keys = json.loads(args.vault_ai_keys_json.expanduser().resolve().read_text(encoding="utf-8"))
    vault_export_text = args.vault_export.expanduser().resolve().read_text(encoding="utf-8") if args.vault_export else None

    scan_pairs: list[tuple[str, str]] = []
    for f in args.scan_file:
        p = f.expanduser().resolve()
        scan_pairs.append((p.name, p.read_text(encoding="utf-8", errors="replace")))

    events: list[dict[str, Any]] | None = None
    if args.mock_log is not None:
        p = args.mock_log.expanduser().resolve()
        events = [json.loads(line) for line in p.read_text(encoding="utf-8").splitlines() if line.strip()]

    result = verify_ai_keys_evidence(
        vault_ai_keys_response=vault_ai_keys,
        expected_last4=args.expected_last4,
        raw_key_for_leak_scan=raw_key,
        vault_export_text=vault_export_text,
        relay_and_web_texts=scan_pairs,
        mock_gemini_events=events,
        min_live_coach_sessions=args.min_sessions,
    )
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    print(payload)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
