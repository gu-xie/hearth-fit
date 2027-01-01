#!/usr/bin/env python3
"""Permanent RC check verifier (from #84 / #95, merged 076642af):

A fresh phone, with app data cleared, logs a quick set BEFORE vault approval/pairing,
then links to a POPULATED test Mac vault.

Pass criteria:
  1. The vault's gyms are byte-for-byte unchanged (identical canonical JSON & SHA-256).
  2. The vault's settings/preferences are byte-for-byte unchanged.
  3. The pre-approval set (and workout) logged on the fresh phone is uploaded to the vault.
  4. Zero phantom starter or default gyms (e.g. "Full gym", "Home gym", "Bodyweight") appear.

Subcommands:
  seed     --vault-bin <path> --data-dir <dir> --out-snapshot <path>
  verify   --vault-bin <path> --data-dir <dir> --before-snapshot <path> --out-after <path>
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any

# Reuse production-vault guard from generate-report.py
_GEN_PATH = Path(__file__).resolve().parent / "generate-report.py"
_GEN_SPEC = importlib.util.spec_from_file_location("qa_generate_report_guard", _GEN_PATH)
assert _GEN_SPEC is not None and _GEN_SPEC.loader is not None
_GEN_MOD = importlib.util.module_from_spec(_GEN_SPEC)
_GEN_SPEC.loader.exec_module(_GEN_MOD)

SEED_GYM_ID = "10000000-0000-4000-8000-00000000a001"
SEED_GYM_NAME = "QA Populated Garage Gym"
SEED_WORKOUT_ID = "30000000-0000-4000-8000-00000000a001"
PHANTOM_GYM_NAMES = frozenset({"Full gym", "Home gym", "Bodyweight"})


def build_populated_seed_training_log() -> dict[str, Any]:
    """Build a synthetic populated TrainingLog with non-default gym and settings."""
    # Apple Reference Date (2001-01-01) offset for 2026-12-29T15:00:00Z
    apple_epoch_offset = 978307200.0
    start_unix = 1798556400.0
    start_ref = start_unix - apple_epoch_offset
    end_ref = start_ref + 2400.0
    gym = {
        "id": SEED_GYM_ID,
        "name": SEED_GYM_NAME,
        "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
        "unit": "kg",
        "bar": {"minimum": 20.0, "increment": 2.5, "maximum": 220.0},
        "dumbbell": {"minimum": 2.5, "increment": 2.5, "maximum": 40.0},
    }
    return {
        "version": 1,
        "gyms": [gym],
        "selectedGymID": SEED_GYM_ID,
        "defaultSplit": "Push",
        "minutes": 45,
        "preferences": ["benchPress", "Preferred"],
        "weeklyGoal": ["Push", 14, "Pull", 14, "Legs", 12],
        "history": [
            {
                "id": SEED_WORKOUT_ID,
                "plan": {
                    "gym": gym,
                    "split": "Push",
                    "minutes": 45,
                    "lifts": [
                        {
                            "exercise": "benchPress",
                            "sets": [{"load": 80.0, "reps": 5, "isWarmup": False}],
                        }
                    ],
                },
                "startedAt": start_ref,
                "finishedAt": end_ref,
                "completed": [
                    {
                        "exercise": "benchPress",
                        "actual": {"load": 80.0, "reps": 5, "isWarmup": False},
                        "repsInReserve": 2,
                        "loggedAt": start_ref + 300.0,
                    }
                ],
            }
        ],
    }


def _canonical_bytes(value: Any) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8")


def _sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def extract_training_snapshot(export_doc: dict[str, Any]) -> dict[str, Any]:
    """Extract gyms, preferences, workouts, sets, and conflicts from a full vault export."""
    gyms = export_doc.get("training_gyms", [])
    preferences = export_doc.get("training_preferences", [])
    workouts = export_doc.get("training_workouts", [])
    sets = export_doc.get("training_sets", [])
    conflicts = export_doc.get("training_conflicts", [])

    gyms_bytes = _canonical_bytes(gyms)
    prefs_bytes = _canonical_bytes(preferences)
    return {
        "gyms": gyms,
        "gyms_sha256": _sha256_hex(gyms_bytes),
        "gyms_bytes_len": len(gyms_bytes),
        "preferences": preferences,
        "preferences_sha256": _sha256_hex(prefs_bytes),
        "preferences_bytes_len": len(prefs_bytes),
        "workouts": workouts,
        "sets": sets,
        "conflicts": conflicts,
    }


def compare_snapshots(before: dict[str, Any], after: dict[str, Any]) -> dict[str, Any]:
    """Compare pre-pairing and post-pairing vault snapshots for all pass criteria."""
    failures: list[str] = []

    before_gyms_bytes = _canonical_bytes(before["gyms"])
    after_gyms_bytes = _canonical_bytes(after["gyms"])
    gyms_unchanged = before_gyms_bytes == after_gyms_bytes
    if not gyms_unchanged:
        before_names = [g.get("name") for g in before["gyms"]]
        after_names = [g.get("name") for g in after["gyms"]]
        failures.append(
            f"Vault gyms changed! before={before_names} (sha={before['gyms_sha256'][:12]}) "
            f"after={after_names} (sha={after['gyms_sha256'][:12]})"
        )

    before_prefs_bytes = _canonical_bytes(before["preferences"])
    after_prefs_bytes = _canonical_bytes(after["preferences"])
    prefs_unchanged = before_prefs_bytes == after_prefs_bytes
    if not prefs_unchanged:
        failures.append(
            f"Vault settings/preferences changed! before_sha={before['preferences_sha256'][:12]} "
            f"after_sha={after['preferences_sha256'][:12]} "
            f"(before_count={len(before['preferences'])}, after_count={len(after['preferences'])})"
        )

    phantom_gyms = [
        g.get("name")
        for g in after["gyms"]
        if not g.get("is_deleted") and g.get("name") in PHANTOM_GYM_NAMES
    ]
    if phantom_gyms:
        failures.append(f"Phantom starter/default gyms appeared in vault: {phantom_gyms}")

    before_set_ids = {s.get("id") for s in before["sets"] if not s.get("is_deleted")}
    after_set_ids = {s.get("id") for s in after["sets"] if not s.get("is_deleted")}
    new_set_ids = sorted(sid for sid in (after_set_ids - before_set_ids) if sid)

    before_workout_ids = {w.get("id") for w in before["workouts"] if not w.get("is_deleted")}
    after_workout_ids = {w.get("id") for w in after["workouts"] if not w.get("is_deleted")}
    new_workout_ids = sorted(wid for wid in (after_workout_ids - before_workout_ids) if wid)

    if not new_set_ids:
        failures.append(
            f"Pre-approval set was NOT uploaded to the vault (before_sets={len(before_set_ids)}, after_sets={len(after_set_ids)})"
        )

    return {
        "passed": len(failures) == 0,
        "gyms_byte_identical": gyms_unchanged,
        "preferences_byte_identical": prefs_unchanged,
        "phantom_gyms": phantom_gyms,
        "new_workout_ids": new_workout_ids,
        "new_set_ids": new_set_ids,
        "open_conflicts": [c for c in after.get("conflicts", []) if c.get("status") == "open"],
        "before_gyms_sha256": before["gyms_sha256"],
        "after_gyms_sha256": after["gyms_sha256"],
        "before_preferences_sha256": before["preferences_sha256"],
        "after_preferences_sha256": after["preferences_sha256"],
        "failures": failures,
    }


def _export_vault(vault_bin: Path, data_dir: Path) -> dict[str, Any]:
    with tempfile.TemporaryDirectory() as tmp:
        out_file = Path(tmp) / "export.json"
        env = dict(os.environ)
        env["PULSEBRIDGE_NO_KEYCHAIN"] = "1"
        subprocess.run(
            [str(vault_bin), "export", "--data-dir", str(data_dir), "--out", str(out_file), "--json"],
            check=True,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        return json.loads(out_file.read_text(encoding="utf-8"))


def cmd_seed(args: argparse.Namespace) -> int:
    data_dir = args.data_dir.expanduser().resolve()
    if _GEN_MOD.is_forbidden_vault_data_dir(data_dir):
        print(f"ERROR: Refusing to touch production vault directory: {data_dir}", file=sys.stderr)
        return 2

    if data_dir.exists():
        shutil.rmtree(data_dir)
    data_dir.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        seed_json = tmp_path / "seed_training.json"
        seed_json.write_text(json.dumps(build_populated_seed_training_log(), indent=2), encoding="utf-8")
        backup_dir = tmp_path / "unused_backup"

        env = dict(os.environ)
        env["PULSEBRIDGE_NO_KEYCHAIN"] = "1"

        # First initialize DB/master key via `status` or direct migrate? `migrate` requires initialized data_dir or creates it.
        # Ensure vault DB is initialized cleanly by exporting recovery key or running smoke/migrate.
        subprocess.run(
            [
                str(args.vault_bin),
                "migrate",
                "--data-dir",
                str(data_dir),
                "--backup-dir",
                str(backup_dir),
                "--ios-training",
                str(seed_json),
                "--ios-device-id",
                "qa-seed-primary-phone",
                "--skip-backup",
                "--json",
            ],
            check=True,
            env=env,
        )

    export_doc = _export_vault(args.vault_bin, data_dir)
    snap = extract_training_snapshot(export_doc)
    args.out_snapshot.parent.mkdir(parents=True, exist_ok=True)
    args.out_snapshot.write_text(json.dumps(snap, indent=2), encoding="utf-8")
    print(
        json.dumps(
            {
                "status": "seeded",
                "data_dir": str(data_dir),
                "gyms_count": len(snap["gyms"]),
                "gyms_sha256": snap["gyms_sha256"],
                "preferences_count": len(snap["preferences"]),
                "preferences_sha256": snap["preferences_sha256"],
                "workouts_count": len(snap["workouts"]),
                "sets_count": len(snap["sets"]),
            },
            indent=2,
        )
    )
    return 0


def cmd_verify(args: argparse.Namespace) -> int:
    data_dir = args.data_dir.expanduser().resolve()
    if _GEN_MOD.is_forbidden_vault_data_dir(data_dir):
        print(f"ERROR: Refusing to touch production vault directory: {data_dir}", file=sys.stderr)
        return 2

    before = json.loads(args.before_snapshot.read_text(encoding="utf-8"))
    export_doc = _export_vault(args.vault_bin, data_dir)
    after = extract_training_snapshot(export_doc)
    if args.out_after:
        args.out_after.parent.mkdir(parents=True, exist_ok=True)
        args.out_after.write_text(json.dumps(after, indent=2), encoding="utf-8")

    result = compare_snapshots(before, after)
    print(json.dumps(result, indent=2))
    return 0 if result["passed"] else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Seed a populated test Mac vault and verify #84/#95 pre-approval set sync invariants."
    )
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_seed = sub.add_parser("seed", help="Create a fresh isolated populated test vault and save before-snapshot.")
    p_seed.add_argument("--vault-bin", required=True, type=Path)
    p_seed.add_argument("--data-dir", required=True, type=Path)
    p_seed.add_argument("--out-snapshot", required=True, type=Path)

    p_ver = sub.add_parser("verify", help="Export vault after phone pairing/sync and assert byte-for-byte invariants.")
    p_ver.add_argument("--vault-bin", required=True, type=Path)
    p_ver.add_argument("--data-dir", required=True, type=Path)
    p_ver.add_argument("--before-snapshot", required=True, type=Path)
    p_ver.add_argument("--out-after", type=Path, default=None)

    args = parser.parse_args(argv)
    if args.cmd == "seed":
        return cmd_seed(args)
    if args.cmd == "verify":
        return cmd_verify(args)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
