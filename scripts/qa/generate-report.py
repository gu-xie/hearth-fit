#!/usr/bin/env python3
"""Release-Candidate QA Gate report generator and safety validator.

Reads JSON check results emitted by `scripts/qa/run-rc.sh` and renders a structured
Markdown QA report outside the repository (default: ~/knowledge/hearth-fit-qa/<id>/REPORT.md).
Also enforces safety invariants:
  - Production vault path protection (never open/read/modify ~/Library/Application Support/PulseBridgeVault)
  - Strict iOS Simulator allowlist (iPhone 18 Pro and iPhone Duo only; never iPhone 17 or others)
  - Output privacy scan (rejects raw session/vault/device tokens in generated reports)
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

ALLOWED_IOS_SIMULATORS = frozenset({"iPhone 18 Pro", "iPhone Duo"})
PROD_VAULT_SUFFIX = Path("Library") / "Application Support" / "PulseBridgeVault"

# Patterns that must never appear in QA reports or committed artifacts.
SECRET_TOKEN_PATTERNS = (
    (re.compile(r"\bhfs_[0-9a-fA-F]{16,}\b"), "account session token"),
    (re.compile(r"\bhfv_[0-9a-fA-F]{16,}\b"), "vault bearer token"),
    (re.compile(r"\bpb_dev_[0-9a-fA-F]{16,}\b"), "device sync token"),
    (re.compile(r"\bGOCSPX-[A-Za-z0-9_-]{10,}\b"), "Google OAuth client secret"),
    (re.compile(r"\bAIza[0-9A-Za-z_-]{30,}\b"), "Google API key"),
)


def is_forbidden_vault_data_dir(candidate_path: str | Path, home: Path | None = None) -> bool:
    """Return True if candidate_path points to or inside the production PulseBridgeVault folder."""
    resolved_home = (home or Path.home()).resolve()
    prod_dir = (resolved_home / PROD_VAULT_SUFFIX).resolve()
    try:
        resolved_candidate = Path(candidate_path).expanduser().resolve()
    except OSError:
        return True
    if resolved_candidate == prod_dir:
        return True
    try:
        resolved_candidate.relative_to(prod_dir)
        return True
    except ValueError:
        return False


def is_allowed_ios_simulator(device_name: str) -> bool:
    """Return True only for the approved iOS simulator models."""
    return device_name.strip() in ALLOWED_IOS_SIMULATORS


def scan_text_for_secret_leaks(text: str) -> list[str]:
    """Scan generated report text for raw tokens or API secrets."""
    findings: list[str] = []
    for lineno, line in enumerate(text.splitlines(), 1):
        for pattern, label in SECRET_TOKEN_PATTERNS:
            if pattern.search(line):
                findings.append(f"line {lineno}: potential {label}")
    return findings


def _status_badge(status: str) -> str:
    norm = status.strip().upper()
    if norm == "PASS":
        return "PASS"
    if norm == "FAIL":
        return "FAIL"
    if norm in ("BLOCKED", "WAITING"):
        return norm
    if norm in ("SKIP", "SKIPPED"):
        return "SKIP"
    if norm in ("NOT_IMPLEMENTED", "BASELINE_OPEN"):
        return "FAIL (baseline — open issue)"
    return norm or "UNKNOWN"


def count_statuses(items: list[dict[str, Any]]) -> dict[str, int]:
    counts = {"PASS": 0, "FAIL": 0, "BLOCKED": 0, "SKIP": 0}
    for item in items:
        raw = str(item.get("status", "")).strip().upper()
        if raw == "PASS":
            counts["PASS"] += 1
        elif raw in ("FAIL", "NOT_IMPLEMENTED", "BASELINE_OPEN"):
            counts["FAIL"] += 1
        elif raw in ("BLOCKED", "WAITING"):
            counts["BLOCKED"] += 1
        else:
            counts["SKIP"] += 1
    return counts


def render_report(payload: dict[str, Any]) -> str:
    candidate = payload.get("candidate", "unknown")
    commit_sha = payload.get("commit_sha", "unknown")
    branch = payload.get("branch", "unknown")
    run_started = payload.get("started_at", datetime.now(timezone.utc).isoformat())
    duration_sec = payload.get("duration_seconds", 0)
    account_url = payload.get("account_url", "https://staging-app.hearthfit.app")
    staging_decision = payload.get("staging_decision", "")
    devices: list[dict[str, Any]] = payload.get("devices", [])
    gates: list[dict[str, Any]] = payload.get("gates", [])
    regressions: list[dict[str, Any]] = payload.get("regressions", [])
    issue_checks: list[dict[str, Any]] = payload.get("issue_checks", [])
    recordings: list[dict[str, Any]] = payload.get("recordings", [])
    issues_filed: list[dict[str, Any]] = payload.get("issues_filed", [])
    pending_sign_in: list[str] = payload.get("pending_sign_in", [])
    rerun_command = payload.get("rerun_command", "./scripts/qa/run-rc.sh")

    all_criteria = gates + regressions + issue_checks
    totals = count_statuses(all_criteria)
    gate_totals = count_statuses(gates)
    reg_totals = count_statuses(regressions)
    issue_totals = count_statuses(issue_checks)

    lines: list[str] = [
        f"# Hearth Fit Release-Candidate QA Report — `{candidate}`",
        "",
        "## Run Metadata",
        "",
        "| Field | Value |",
        "| --- | --- |",
        f"| Candidate | `{candidate}` |",
        f"| Commit SHA | `{commit_sha}` |",
        f"| Branch | `{branch}` |",
        f"| Started (UTC) | `{run_started}` |",
        f"| Duration | `{duration_sec}s` |",
        f"| Account Control Plane | `{account_url}` |",
        f"| Overall Counts | **{totals['PASS']} PASS** / **{totals['FAIL']} FAIL** / **{totals['BLOCKED']} BLOCKED** / **{totals['SKIP']} SKIP** |",
        f"| Breakdown | Gates: {gate_totals['PASS']}P/{gate_totals['FAIL']}F · Regressions: {reg_totals['PASS']}P/{reg_totals['FAIL']}F/{reg_totals['BLOCKED']}B · Issue Criteria: {issue_totals['PASS']}P/{issue_totals['FAIL']}F/{issue_totals['BLOCKED']}B |",
        "",
    ]

    if staging_decision:
        lines.extend([
            "## Account Service Isolation Decision",
            "",
            staging_decision.strip(),
            "",
        ])

    lines.extend([
        "## Devices & Environment",
        "",
        "| Platform | Device / Host | OS / Version | Notes |",
        "| --- | --- | --- | --- |",
    ])
    for dev in devices:
        lines.append(
            f"| {dev.get('platform', '')} | {dev.get('device', '')} | {dev.get('os_version', '')} | {dev.get('notes', '')} |"
        )
    if not devices:
        lines.append("| — | — | — | No device metadata recorded |")
    lines.append("")

    if gates:
        lines.extend([
            "## Automated Build, Unit, DST & Safety Gates",
            "",
            "| Gate | Status | Duration | Note |",
            "| --- | --- | --- | --- |",
        ])
        for g in gates:
            dur = f"{g['duration_seconds']}s" if "duration_seconds" in g else "—"
            lines.append(
                f"| {g.get('name', '')} | {_status_badge(str(g.get('status', '')))} | {dur} | {g.get('note', '')} |"
            )
        lines.append("")

    if regressions:
        lines.extend([
            "## Existing Flows Regression Pass",
            "",
            "| Flow / Area | Platform(s) | Status | Note |",
            "| --- | --- | --- | --- |",
        ])
        for r in regressions:
            lines.append(
                f"| {r.get('name', '')} | {r.get('platforms', '')} | {_status_badge(str(r.get('status', '')))} | {r.get('note', '')} |"
            )
        lines.append("")

    if issue_checks:
        lines.extend([
            "## Tracked Issue Acceptance Criteria",
            "",
            "| Issue | Criterion | Status | Note |",
            "| --- | --- | --- | --- |",
        ])
        for c in issue_checks:
            lines.append(
                f"| #{c.get('issue', '')} | {c.get('criterion', '')} | {_status_badge(str(c.get('status', '')))} | {c.get('note', '')} |"
            )
        lines.append("")

    lines.extend([
        "## Screen Recordings & Screenshots (Synthetic Data Only)",
        "",
    ])
    if recordings:
        lines.extend([
            "| Flow | Platform | Artifact |",
            "| --- | --- | --- |",
        ])
        for rec in recordings:
            lines.append(
                f"| {rec.get('flow', '')} | {rec.get('platform', '')} | `{rec.get('path', '')}` |"
            )
    else:
        lines.append("No screen recordings captured in this run.")
    lines.append("")

    lines.extend([
        "## Pending Interactive Sign-In / Manual Gates",
        "",
    ])
    if pending_sign_in:
        for item in pending_sign_in:
            lines.append(f"- {item}")
    else:
        lines.append("- None.")
    lines.append("")

    lines.extend([
        "## GitHub Issues Filed",
        "",
    ])
    if issues_filed:
        for issue in issues_filed:
            lines.append(f"- #{issue.get('number', '')}: {issue.get('title', '')} ({issue.get('url', '')})")
    else:
        lines.append("- None filed in this run.")
    lines.append("")

    lines.extend([
        "## Re-Run Command",
        "",
        "```bash",
        rerun_command,
        "```",
        "",
    ])

    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Generate Hearth Fit RC QA report and run safety checks.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_render = sub.add_parser("render", help="Render REPORT.md from a JSON results file.")
    p_render.add_argument("--input", required=True, type=Path, help="Input JSON results file.")
    p_render.add_argument("--output", required=True, type=Path, help="Destination REPORT.md path.")

    p_check_vault = sub.add_parser("check-vault-dir", help="Exit non-zero if path touches production vault.")
    p_check_vault.add_argument("path", type=str)

    p_check_sim = sub.add_parser("check-ios-sim", help="Exit non-zero if simulator model is not allowlisted.")
    p_check_sim.add_argument("name", type=str)

    p_scan = sub.add_parser("scan-secrets", help="Exit non-zero if a report or log file contains raw tokens.")
    p_scan.add_argument("path", type=Path)

    args = parser.parse_args(argv)

    if args.cmd == "check-vault-dir":
        if is_forbidden_vault_data_dir(args.path):
            print(
                f"ERROR: Refusing to use production vault directory: {args.path}",
                file=sys.stderr,
            )
            return 2
        return 0

    if args.cmd == "check-ios-sim":
        if not is_allowed_ios_simulator(args.name):
            print(
                f"ERROR: Disallowed iOS Simulator '{args.name}'. Allowed: {sorted(ALLOWED_IOS_SIMULATORS)}",
                file=sys.stderr,
            )
            return 2
        return 0

    if args.cmd == "scan-secrets":
        text = args.path.read_text(encoding="utf-8", errors="replace")
        leaks = scan_text_for_secret_leaks(text)
        if leaks:
            print(f"ERROR: Potential secret/token leak in {args.path}:", file=sys.stderr)
            for leak in leaks:
                print(f"  - {leak}", file=sys.stderr)
            return 2
        return 0

    if args.cmd == "render":
        payload = json.loads(args.input.read_text(encoding="utf-8"))
        rendered = render_report(payload)
        leaks = scan_text_for_secret_leaks(rendered)
        if leaks:
            print("ERROR: Refusing to write report with raw token/secret matches:", file=sys.stderr)
            for leak in leaks:
                print(f"  - {leak}", file=sys.stderr)
            return 2
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered, encoding="utf-8")
        print(f"Wrote QA report: {args.output}")
        return 0

    return 1


if __name__ == "__main__":
    raise SystemExit(main())
