#!/usr/bin/env python3
"""Permanent RC check (#103 / #87): Cardio workout backfill idempotence & Fitbit 615 kcal Total verification.

Verifies two properties across repeated syncs / relaunches:
  1. Backfill idempotence: running cardio workout backfill twice (run 1 -> run 2) produces
     byte-for-byte identical workout records, calories, source display name, HR zones 1-5,
     user edits/reviews, and vault state (zero duplicate records or drift).
  2. Synthetic Fitbit-origin run (50 min, 2.01 mi, ~615 kcal total, small active slice):
     reads within 5% of 615 kcal (584.25..645.75 kcal), labeled "Total", source shown as
     "Fitbit" (not package/bundle ID), HR zones 1-5 present, and user edits intact.

Supports both full Vault exports (`pulsebridge-vault export`) and client-side workout
snapshot JSON arrays.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path
from typing import Any

FITBIT_TARGET_KCAL = 615.0
FITBIT_TOLERANCE_FRAC = 0.05
FITBIT_MIN_KCAL = FITBIT_TARGET_KCAL * (1.0 - FITBIT_TOLERANCE_FRAC)  # 584.25
FITBIT_MAX_KCAL = FITBIT_TARGET_KCAL * (1.0 + FITBIT_TOLERANCE_FRAC)  # 645.75

VAULT_IDEMPOTENCE_KEYS = (
    "raw_workouts",
    "canonical_workouts",
    "training_reviews",
    "training_workouts",
    "training_sets",
    "training_gyms",
    "training_preferences",
)


def _canonical_json_bytes(obj: Any) -> bytes:
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


def _sha256_hex(obj: Any) -> str:
    return hashlib.sha256(_canonical_json_bytes(obj)).hexdigest()


def _parse_hr_zones(raw_zones: Any) -> list[int]:
    if raw_zones is None:
        return []
    parsed = raw_zones
    if isinstance(raw_zones, str):
        stripped = raw_zones.strip()
        if not stripped:
            return []
        try:
            parsed = json.loads(stripped)
        except json.JSONDecodeError:
            return []
    if not isinstance(parsed, list):
        return []
    zones: list[int] = []
    for item in parsed:
        raw_z = item.get("zone") if isinstance(item, dict) else item
        if isinstance(raw_z, int):
            zones.append(raw_z)
        elif isinstance(raw_z, str):
            digits = "".join(ch for ch in raw_z if ch.isdigit())
            if digits:
                zones.append(int(digits))
    return sorted(set(zones))


def _normalize_workout_record(raw: dict[str, Any]) -> dict[str, Any]:
    """Extract comparable cardio backfill fields from either a Vault ExportRawWorkout or client record."""
    source_display = (
        raw.get("source_display_name")
        or raw.get("sourceDisplayName")
        or raw.get("source")
        or ""
    )
    originating_app = raw.get("originating_app") or raw.get("rawSource") or raw.get("raw_source") or ""
    resolved_kcal = raw.get("resolved_calories_kcal")
    if resolved_kcal is None:
        resolved_kcal = raw.get("kilocalories")
    if resolved_kcal is None:
        resolved_kcal = raw.get("total_calories_kcal")

    cal_kind = raw.get("calories_kind") or raw.get("caloriesKind") or ""
    cal_label = raw.get("calories_label") or raw.get("caloriesLabel") or ""
    zones = _parse_hr_zones(raw.get("hr_zones_json") or raw.get("heartRateZones") or raw.get("hr_zones"))

    return {
        "id": str(raw.get("id") or raw.get("origin_record_id") or ""),
        "origin_record_id": str(raw.get("origin_record_id") or raw.get("id") or ""),
        "title": str(raw.get("title") or ""),
        "activity": str(raw.get("canonical_subtype") or raw.get("activity") or ""),
        "source_display_name": str(source_display),
        "originating_app": str(originating_app),
        "resolved_calories_kcal": float(resolved_kcal) if resolved_kcal is not None else None,
        "calories_kind": str(cal_kind),
        "calories_label": str(cal_label),
        "hr_zones": zones,
        "duration_sec": raw.get("elapsed_duration_sec") or raw.get("duration") or raw.get("duration_sec"),
        "distance_m": raw.get("reported_distance_m") or raw.get("distanceMeters") or raw.get("distance_m"),
        "is_deleted": bool(raw.get("is_deleted", False)),
    }


def _strip_volatile_vault_fields(export_doc: dict[str, Any]) -> dict[str, Any]:
    """Keep deterministic vault collections, dropping export-timestamp metadata."""
    snapshot: dict[str, Any] = {}
    for key in VAULT_IDEMPOTENCE_KEYS:
        if key in export_doc:
            snapshot[key] = export_doc[key]
    return snapshot


def _extract_workouts_from_doc(doc: Any) -> list[dict[str, Any]]:
    if isinstance(doc, list):
        return [_normalize_workout_record(w) for w in doc if isinstance(w, dict)]
    if isinstance(doc, dict):
        if "raw_workouts" in doc and isinstance(doc["raw_workouts"], list):
            return [_normalize_workout_record(w) for w in doc["raw_workouts"] if isinstance(w, dict)]
        if "workouts" in doc and isinstance(doc["workouts"], list):
            return [_normalize_workout_record(w) for w in doc["workouts"] if isinstance(w, dict)]
    return []


def verify_fitbit_workout(
    workouts: list[dict[str, Any]],
    *,
    target_kcal: float = FITBIT_TARGET_KCAL,
    tolerance_frac: float = FITBIT_TOLERANCE_FRAC,
    expected_title: str | None = None,
) -> dict[str, Any]:
    min_kcal = target_kcal * (1.0 - tolerance_frac)
    max_kcal = target_kcal * (1.0 + tolerance_frac)

    candidates = [
        w
        for w in workouts
        if not w["is_deleted"]
        and (
            "fitbit" in w["originating_app"].lower()
            or w["source_display_name"].strip().lower() == "fitbit"
            or "fitbit" in w["origin_record_id"].lower()
        )
    ]
    if not candidates:
        return {
            "found": False,
            "passed": False,
            "errors": ["No Fitbit-origin workout found in snapshot"],
        }

    w = candidates[0]
    errors: list[str] = []
    kcal = w["resolved_calories_kcal"]
    if kcal is None:
        errors.append("Fitbit workout missing resolved_calories_kcal / kilocalories")
    elif not (min_kcal <= kcal <= max_kcal):
        errors.append(
            f"Fitbit calories {kcal:.2f} kcal outside +/-{tolerance_frac*100:.0f}% of "
            f"{target_kcal:.1f} kcal ([{min_kcal:.2f}, {max_kcal:.2f}])"
        )

    cal_label_norm = w["calories_label"].strip().lower()
    if cal_label_norm not in {"total", "total calories"} and not cal_label_norm.startswith("total"):
        errors.append(f"Expected calories label containing 'Total', got {w['calories_label']!r}")
    if w["calories_kind"] and w["calories_kind"].strip().lower() != "total":
        errors.append(f"Expected calories_kind 'total', got {w['calories_kind']!r}")

    if w["source_display_name"].strip() != "Fitbit":
        errors.append(
            f"Expected source display name 'Fitbit' (not package/bundle ID), got {w['source_display_name']!r}"
        )

    if w["hr_zones"] != [1, 2, 3, 4, 5]:
        errors.append(f"Expected HR zones [1, 2, 3, 4, 5], got {w['hr_zones']}")

    if expected_title is not None and w["title"] != expected_title:
        errors.append(f"User edit title lost: expected {expected_title!r}, got {w['title']!r}")

    return {
        "found": True,
        "passed": len(errors) == 0,
        "workout": w,
        "errors": errors,
    }


def compare_backfill_runs(
    run1_doc: Any,
    run2_doc: Any,
    *,
    platform: str = "unknown",
    check_fitbit_run: bool = False,
    expected_user_title: str | None = None,
) -> dict[str, Any]:
    """Compare run 1 vs run 2 snapshots and verify strict backfill idempotence."""
    errors: list[str] = []

    if isinstance(run1_doc, dict) and isinstance(run2_doc, dict) and (
        "raw_workouts" in run1_doc or "canonical_workouts" in run1_doc
    ):
        state1 = _strip_volatile_vault_fields(run1_doc)
        state2 = _strip_volatile_vault_fields(run2_doc)
        hash1 = _sha256_hex(state1)
        hash2 = _sha256_hex(state2)
        vault_state_identical = hash1 == hash2
        if not vault_state_identical:
            changed_keys = [
                k
                for k in sorted(set(state1) | set(state2))
                if _canonical_json_bytes(state1.get(k)) != _canonical_json_bytes(state2.get(k))
            ]
            errors.append(f"Vault state changed on 2nd backfill run (changed sections: {', '.join(changed_keys)})")
    else:
        hash1 = _sha256_hex(run1_doc)
        hash2 = _sha256_hex(run2_doc)
        vault_state_identical = hash1 == hash2
        if not vault_state_identical:
            errors.append("Client workout snapshot changed on 2nd backfill run")

    w1 = sorted(_extract_workouts_from_doc(run1_doc), key=lambda x: (x["id"], x["origin_record_id"]))
    w2 = sorted(_extract_workouts_from_doc(run2_doc), key=lambda x: (x["id"], x["origin_record_id"]))
    workouts_identical = _canonical_json_bytes(w1) == _canonical_json_bytes(w2)
    if not workouts_identical:
        errors.append(
            f"Normalized workout records differed between run 1 ({len(w1)} rows) and run 2 ({len(w2)} rows)"
        )

    fitbit_check = None
    if check_fitbit_run:
        fitbit_check = verify_fitbit_workout(w2, expected_title=expected_user_title)
        if not fitbit_check["passed"]:
            errors.extend(fitbit_check["errors"])

    return {
        "check_id": "rc-perm-103-backfill-idempotence",
        "platform": platform,
        "passed": len(errors) == 0,
        "vault_state_identical": vault_state_identical,
        "workouts_identical": workouts_identical,
        "run1_sha256": hash1,
        "run2_sha256": hash2,
        "workout_count_run1": len(w1),
        "workout_count_run2": len(w2),
        "fitbit_check": fitbit_check,
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify #103 cardio workout backfill idempotence (run 1 vs run 2) and Fitbit ~615 kcal Total."
    )
    parser.add_argument("--platform", default="unknown", help="Platform label (e.g. 'iPhone 18 Pro', 'Android')")
    parser.add_argument("--run1", type=Path, required=True, help="JSON snapshot after backfill run 1")
    parser.add_argument("--run2", type=Path, required=True, help="JSON snapshot after backfill run 2")
    parser.add_argument(
        "--check-fitbit-run",
        action="store_true",
        help="Also assert the synthetic Fitbit-origin 50m/2.01mi/~615 kcal Total run with HR zones 1-5",
    )
    parser.add_argument(
        "--expect-user-title",
        default=None,
        help="Optional user-edited title that must survive both backfill runs",
    )
    parser.add_argument("--json-out", type=Path, help="Optional output path for JSON report")
    args = parser.parse_args(argv)

    run1_doc = json.loads(args.run1.expanduser().resolve().read_text(encoding="utf-8"))
    run2_doc = json.loads(args.run2.expanduser().resolve().read_text(encoding="utf-8"))

    result = compare_backfill_runs(
        run1_doc,
        run2_doc,
        platform=args.platform,
        check_fitbit_run=args.check_fitbit_run,
        expected_user_title=args.expect_user_title,
    )
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    print(payload)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
