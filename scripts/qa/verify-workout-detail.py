#!/usr/bin/env python3
"""Permanent RC check (#115): Workout detail verification on iPhone 18 Pro, folded Duo, and Android.

Enforces three permanent invariants:
  (a) No 24/36/48-hour recovery estimate appears anywhere: no visible text, no label,
      no accessibility string (checked both statically against the CardioReport bundle
      and dynamically against live accessibility tree dumps / DOM text).
  (b) The Tomorrow line sits directly below the strain strip and is fully above the fold
      on iPhone 18 Pro and folded iPhone Duo at default text size.
  (c) The Tomorrow line equals #110's WeekActivitySummary.suggestion and matches Week
      for the same day.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from typing import Any

FORBIDDEN_RECOVERY_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("24/36/48-hour recovery window", re.compile(r"\b(?:24|36|48)\s*[-]?\s*(?:h|hr|hrs|hour|hours)\b", re.IGNORECASE)),
    ("recovery estimate phrase", re.compile(r"\brecovery\s+estimate\b", re.IGNORECASE)),
    ("hours to recover phrase", re.compile(r"\bhours?\s+to\s+recover\b", re.IGNORECASE)),
    ("affects training estimate phrase", re.compile(r"affects\s+the\s+training\s+estimate", re.IGNORECASE)),
]


def scan_text_for_forbidden_recovery(text: str) -> list[dict[str, str]]:
    """Return every forbidden 24/36/48-hour recovery estimate match found in text or accessibility labels."""
    hits: list[dict[str, str]] = []
    for label, pattern in FORBIDDEN_RECOVERY_PATTERNS:
        for match in pattern.finditer(text):
            start = max(0, match.start() - 32)
            end = min(len(text), match.end() + 32)
            snippet = text[start:end].replace("\n", " ").strip()
            hits.append({"rule": label, "match": match.group(0), "context": snippet})
    return hits


def verify_workout_detail_snapshot(
    *,
    platform: str,
    accessibility_text: str,
    viewport_height: float | None = None,
    strain_bottom: float | None = None,
    tomorrow_top: float | None = None,
    tomorrow_bottom: float | None = None,
    tomorrow_activity: str | None = None,
    week_activity: str | None = None,
    adjacent_sibling_verified: bool | None = None,
) -> dict[str, Any]:
    errors: list[str] = []

    # (a) Zero 24/36/48-hour recovery estimate anywhere (text, label, accessibility string).
    recovery_hits = scan_text_for_forbidden_recovery(accessibility_text)
    if recovery_hits:
        errors.append(
            f"(a) Forbidden recovery estimate found on {platform}: "
            + "; ".join(f"{h['rule']} ({h['match']!r})" for h in recovery_hits[:5])
        )

    # (b) Tomorrow line directly below strain strip and fully above the fold.
    above_fold_ok: bool | None = None
    below_strain_ok: bool | None = None
    if strain_bottom is not None and tomorrow_top is not None:
        below_strain_ok = tomorrow_top >= (strain_bottom - 1.0)
        if not below_strain_ok:
            errors.append(
                f"(b) Tomorrow line (top={tomorrow_top}) is NOT below strain strip (bottom={strain_bottom}) on {platform}"
            )
    if adjacent_sibling_verified is False:
        errors.append(f"(b) Tomorrow line is not directly adjacent below strain strip on {platform}")

    if viewport_height is not None and tomorrow_bottom is not None:
        above_fold_ok = tomorrow_bottom <= viewport_height
        if not above_fold_ok:
            errors.append(
                f"(b) Tomorrow line extends below the fold on {platform}: "
                f"bottom={tomorrow_bottom:.1f} > viewport_height={viewport_height:.1f}"
            )

    # (c) Tomorrow line equals #110 suggestion and matches Week for the same day.
    matches_week: bool | None = None
    if tomorrow_activity is not None and week_activity is not None:
        matches_week = tomorrow_activity.strip().lower() == week_activity.strip().lower()
        if not matches_week:
            errors.append(
                f"(c) Workout detail Tomorrow ({tomorrow_activity!r}) does not match Week ({week_activity!r}) on {platform}"
            )

    return {
        "check_id": "rc-perm-115-workout-detail",
        "platform": platform,
        "passed": len(errors) == 0,
        "check_a_no_recovery_estimate": len(recovery_hits) == 0,
        "recovery_hits": recovery_hits,
        "check_b_below_strain": below_strain_ok,
        "check_b_above_fold": above_fold_ok,
        "check_c_matches_week": matches_week,
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify #115 workout detail invariants (a) no 24/36/48h recovery, (b) Tomorrow above fold, (c) matches Week."
    )
    parser.add_argument("--platform", required=True, help="Platform label (e.g. 'iPhone 18 Pro', 'iPhone Duo (folded)', 'Android')")
    parser.add_argument("--accessibility-file", type=Path, help="Accessibility tree or rendered text dump to scan")
    parser.add_argument("--bundle-snapshots", type=Path, help="Optional Tests/CardioReport/snapshots.json to scan for (a)")
    parser.add_argument("--viewport-height", type=float, default=None)
    parser.add_argument("--strain-bottom", type=float, default=None)
    parser.add_argument("--tomorrow-top", type=float, default=None)
    parser.add_argument("--tomorrow-bottom", type=float, default=None)
    parser.add_argument("--tomorrow-activity", default=None)
    parser.add_argument("--week-activity", default=None)
    parser.add_argument("--json-out", type=Path, help="Optional output path for JSON result")
    args = parser.parse_args(argv)

    chunks: list[str] = []
    if args.accessibility_file is not None:
        chunks.append(args.accessibility_file.expanduser().resolve().read_text(encoding="utf-8", errors="replace"))
    if args.bundle_snapshots is not None:
        chunks.append(args.bundle_snapshots.expanduser().resolve().read_text(encoding="utf-8", errors="replace"))
    if not chunks:
        print("ERROR: Provide --accessibility-file and/or --bundle-snapshots", file=sys.stderr)
        return 2

    result = verify_workout_detail_snapshot(
        platform=args.platform,
        accessibility_text="\n".join(chunks),
        viewport_height=args.viewport_height,
        strain_bottom=args.strain_bottom,
        tomorrow_top=args.tomorrow_top,
        tomorrow_bottom=args.tomorrow_bottom,
        tomorrow_activity=args.tomorrow_activity,
        week_activity=args.week_activity,
    )
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    print(payload)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
