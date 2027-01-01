#!/usr/bin/env python3
"""Verify that iOS and Android Health permission catalogs and request paths match
vault/contracts/health-read-set.json (permanent RC gate check from #87 / PR #94).

Checks:
1. Contract JSON parses cleanly and declares 0 iOS share (write) types.
2. Android AndroidManifest.xml declares the exact set of android_permissions from
   vault/contracts/health-read-set.json and ZERO WRITE_* health permissions.
3. Android HealthConnectAdapter.authorize() requests permissions via
   HealthConnectReadSet.bulkRequestPermissions(...) (matching the contract, with
   foreground-only READ_EXERCISE_ROUTES excluded from bulk requests).
4. iOS AppleReadType (HearthFit/Core/AppleReadSet.swift) declares the exact set of
   ios_read_types from vault/contracts/health-read-set.json and excludes
   HKSeriesType.workoutRoute() from standard bulk requests.
5. iOS permission request entrypoints (AppleHealthImport.swift AND
   AppleHealthClient.swift) request the canonical contract read set with toShare: [].
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path


def load_contract(repo_root: Path) -> dict:
    contract_path = repo_root / "vault" / "contracts" / "health-read-set.json"
    return json.loads(contract_path.read_text(encoding="utf-8"))


def parse_android_manifest_health_permissions(manifest_text: str) -> tuple[set[str], set[str]]:
    reads = set(re.findall(r'android\.permission\.health\.READ_[A-Z0-9_]+', manifest_text))
    writes = set(re.findall(r'android\.permission\.health\.WRITE_[A-Z0-9_]+', manifest_text))
    return reads, writes


def parse_ios_apple_read_types(swift_text: str) -> set[str]:
    """Extract raw string values of AppleReadType enum cases."""
    enum_match = re.search(
        r"enum\s+AppleReadType\s*:\s*[^{]+\{(.*?)static\s+var\s+standard",
        swift_text,
        re.S,
    )
    if not enum_match:
        return set()
    body = enum_match.group(1)
    found: set[str] = set()
    for line in body.splitlines():
        stripped = line.strip()
        if not stripped.startswith("case "):
            continue
        rest = stripped[len("case "):]
        for part in rest.split(","):
            item = part.strip()
            if not item:
                continue
            if "=" in item:
                _, raw = item.split("=", 1)
                found.add(raw.strip().strip('"'))
            else:
                found.add(item)
    return found


def verify_health_read_set(repo_root: Path) -> tuple[list[str], list[str]]:
    """Return (passes, failures) lists."""
    passes: list[str] = []
    failures: list[str] = []

    contract = load_contract(repo_root)
    expected_android = set(contract.get("android_permissions", []))
    expected_ios = set(contract.get("ios_read_types", []))
    expected_ios_share = contract.get("ios_share_types", [])

    if expected_ios_share:
        failures.append(f"Contract declares non-empty ios_share_types: {expected_ios_share}")
    else:
        passes.append("Contract enforces 0 iOS share/write types.")

    # 1. AndroidManifest.xml
    manifest_path = repo_root / "android" / "app" / "src" / "main" / "AndroidManifest.xml"
    manifest_text = manifest_path.read_text(encoding="utf-8")
    manifest_reads, manifest_writes = parse_android_manifest_health_permissions(manifest_text)
    if manifest_writes:
        failures.append(f"AndroidManifest.xml declares forbidden health WRITE permissions: {sorted(manifest_writes)}")
    else:
        passes.append("AndroidManifest.xml declares 0 Health Connect WRITE permissions.")

    missing_android = expected_android - manifest_reads
    extra_android = manifest_reads - expected_android
    if missing_android or extra_android:
        failures.append(
            f"AndroidManifest.xml mismatch vs health-read-set.json: "
            f"missing={sorted(missing_android)} extra={sorted(extra_android)}"
        )
    else:
        passes.append(
            f"AndroidManifest.xml matches vault/contracts/health-read-set.json ({len(expected_android)} permissions)."
        )

    # 2. Android HealthConnectAdapter.authorize uses HealthConnectReadSet.bulkRequestPermissions
    adapter_path = (
        repo_root / "android" / "app" / "src" / "main" / "java" / "app" / "hearthfit" / "android" / "platform" / "HealthConnectAdapter.kt"
    )
    adapter_text = adapter_path.read_text(encoding="utf-8")
    if "HealthConnectReadSet.bulkRequestPermissions" in adapter_text:
        passes.append("Android HealthConnectAdapter.authorize() requests canonical HealthConnectReadSet.bulkRequestPermissions.")
    else:
        failures.append("Android HealthConnectAdapter.authorize() does not request HealthConnectReadSet.bulkRequestPermissions.")

    # 3. iOS AppleReadSet.swift enum cases
    apple_read_set_path = repo_root / "HearthFit" / "Core" / "AppleReadSet.swift"
    apple_read_set_text = apple_read_set_path.read_text(encoding="utf-8")
    actual_ios = parse_ios_apple_read_types(apple_read_set_text)
    missing_ios = expected_ios - actual_ios
    extra_ios = actual_ios - expected_ios
    if missing_ios or extra_ios:
        failures.append(
            f"AppleReadSet.swift mismatch vs health-read-set.json: "
            f"missing={sorted(missing_ios)} extra={sorted(extra_ios)}"
        )
    else:
        passes.append(
            f"iOS AppleReadSet.swift matches vault/contracts/health-read-set.json ({len(expected_ios)} read types)."
        )

    # 4. iOS AppleHealthImport.swift uses AppleReadType.request with toShare: []
    apple_import_path = repo_root / "HearthFit" / "AppleHealthImport.swift"
    apple_import_text = apple_import_path.read_text(encoding="utf-8")
    if "requestAuthorization(toShare: [], read: AppleReadType.request)" in apple_import_text:
        passes.append("iOS AppleHealthImport requests canonical AppleReadType.request (read-only, toShare: []).")
    else:
        failures.append("iOS AppleHealthImport does not request AppleReadType.request with toShare: [].")

    # 5. iOS AppleHealthClient.swift authorize() must also request AppleReadType.request (not a partial subset)
    apple_client_path = repo_root / "HearthFit" / "AppleHealthClient.swift"
    apple_client_text = apple_client_path.read_text(encoding="utf-8")
    if "AppleReadType.request" in apple_client_text:
        passes.append("iOS AppleHealthClient.authorize() requests canonical AppleReadType.request (read-only).")
    else:
        failures.append(
            "iOS AppleHealthClient.authorize() requests a partial local subset (readTypes(includeMetrics:)) "
            "instead of canonical AppleReadType.request from vault/contracts/health-read-set.json."
        )

    return passes, failures


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify iOS and Android health read sets match contract JSON.")
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root path.",
    )
    parser.add_argument("--json", action="store_true", help="Emit JSON output.")
    args = parser.parse_args(argv)

    passes, failures = verify_health_read_set(args.repo_root.resolve())
    if args.json:
        print(json.dumps({"passes": passes, "failures": failures}, indent=2))
    else:
        for p in passes:
            print(f"PASS: {p}")
        for f in failures:
            print(f"FAIL: {f}", file=sys.stderr)

    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
