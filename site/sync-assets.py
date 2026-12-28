#!/usr/bin/env python3
"""Reproducibly sync curated Blue Steel brand assets, simulator captures,
offline exercise demos, and exact Swift exercise/equipment metadata into site/public/assets/.

Changed motion clips are flattened for browsers using a local build tool.
"""
from __future__ import annotations

import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SITE = Path(__file__).resolve().parent
ASSETS = SITE / "public" / "assets"

SHOWCASE_EXERCISES = [
    {
        "id": "benchPress",
        "title": "Bench press",
        "group": "push",
        "muscle": "Chest",
        "equipmentLabel": "Barbell",
        "tag": "Heavy compound",
        "note": "Auto-builds 4 warm-up sets before your top ramp.",
    },
    {
        "id": "backSquat",
        "title": "Back squat",
        "group": "legs",
        "muscle": "Quads",
        "equipmentLabel": "Barbell",
        "tag": "Heavy compound",
        "note": "Warm-up sets and per-side plate cues adapt to your rack.",
    },
    {
        "id": "pullUp",
        "title": "Pull-up",
        "group": "pull",
        "muscle": "Back",
        "equipmentLabel": "Pull-up bar",
        "tag": "Bodyweight",
        "note": "Clean rep notches and controlled tempo tracking.",
    },
    {
        "id": "chestDip",
        "title": "Chest dip",
        "group": "push",
        "muscle": "Chest",
        "equipmentLabel": "Dip bar",
        "tag": "Bodyweight",
        "note": "Choose a dip bar in your gym to include this chest-focused variation.",
    },
    {
        "id": "tricepsDip",
        "title": "Triceps dip",
        "group": "push",
        "muscle": "Triceps",
        "equipmentLabel": "Dip bar",
        "tag": "Optional weight",
        "note": "Log reps at bodyweight or enter just the extra weight you carry.",
    },
    {
        "id": "kettlebellDeadlift",
        "title": "Kettlebell deadlift",
        "group": "legs",
        "muscle": "Hamstrings",
        "equipmentLabel": "Kettlebell",
        "tag": "Exact weights",
        "note": "Respects uneven kettlebell collections out of the box.",
    },
    {
        "id": "latPulldown",
        "title": "Lat pulldown",
        "group": "pull",
        "muscle": "Back",
        "equipmentLabel": "Machine",
        "tag": "Cable / Stack",
        "note": "Individual machine stacks configured per gym profile.",
    },
    {
        "id": "curl",
        "title": "Dumbbell curl",
        "group": "pull",
        "muscle": "Biceps",
        "equipmentLabel": "Dumbbells · each",
        "tag": "Pair required",
        "note": "Automatically filtered out when a gym has only one dumbbell.",
    },
]

BRAND_FILES = [
    ("design/brand/blue-steel/icon.png", "brand/icon.png"),
    ("design/brand/blue-steel/icon.svg", "brand/icon.svg"),
    ("design/brand/blue-steel/lockup.svg", "brand/lockup.svg"),
    ("design/brand/blue-steel/reverse.svg", "brand/reverse.svg"),
    ("design/brand/blue-steel/mark.svg", "brand/mark.svg"),
    ("design/brand/blue-steel/wordmark.svg", "brand/wordmark.svg"),
    ("design/brand/art/before-the-set.jpg", "brand/before-the-set.jpg"),
    ("design/brand/art/strength-that-fits.png", "brand/og-strength-that-fits.png"),
    ("design/brand/palettes.json", "data/palettes.json"),
]

SCREEN_FILES = [
    "dark-plan.png",
    "light-sets.png",
    "dark-week.png",
    "dark-muscles.png",
    "dark-journal.png",
    "dark-setup.png",
    "light-profile.png",
    "light-next-day.png",
    "dark-sets.png",
    "light-plan.png",
    "duo-open.png",
    "duo-closed.png",
]


def parse_case_block(source: str, enum_name: str) -> str:
    match = re.search(rf"enum\s+{enum_name}\b[^{{]*\{{(.*?)^\}}", source, re.M | re.S)
    if not match:
        raise ValueError(f"Could not find enum {enum_name}")
    return match.group(1)


def parse_switch_map(body: str, prop_name: str) -> dict[str, str]:
    match = re.search(rf"var\s+{prop_name}\s*:\s*[^\{{\n]+\{{(.*?)\n    \}}", body, re.S)
    if not match:
        raise ValueError(f"Could not find var {prop_name}")
    mapping: dict[str, str] = {}
    for line in match.group(1).splitlines():
        m = re.match(r"\s*case\s+([^:]+):\s*(.+?)\s*$", line)
        if not m:
            continue
        keys = [k.strip().lstrip(".") for k in m.group(1).split(",")]
        val = m.group(2).strip()
        for k in keys:
            mapping[k] = val
    return mapping


def parse_equipment() -> list[dict]:
    src = (ROOT / "HearthFit/Core/Equipment.swift").read_text(encoding="utf-8")
    body = parse_case_block(src, "Equipment")
    ids: list[str] = []
    for line in body.splitlines():
        m = re.match(r"\s*case\s+([a-zA-Z0-9_,\s]+)$", line)
        if m:
            ids.extend(k.strip() for k in m.group(1).split(",") if k.strip())
    labels = parse_switch_map(body, "label")
    weighted_default = True
    non_weighted: set[str] = set()
    wmatch = re.search(r"var\s+isWeighted\s*:\s*Bool\s*\{(.*?)\n    \}", body, re.S)
    if wmatch:
        for line in wmatch.group(1).splitlines():
            m = re.match(r"\s*case\s+([^:]+):\s*false", line)
            if m:
                non_weighted.update(k.strip().lstrip(".") for k in m.group(1).split(","))
    categories = {
        "barbell": "Free weights",
        "bench": "Free weights",
        "rack": "Free weights",
        "dumbbells": "Free weights",
        "pullUpBar": "Free weights",
        "dipBar": "Free weights",
        "kettlebell": "Free weights",
        "resistanceBand": "Bands & cables",
        "lowCable": "Bands & cables",
        "highCable": "Bands & cables",
        "chestPressMachine": "Machines",
        "latPulldownMachine": "Machines",
        "rowMachine": "Machines",
        "legPressMachine": "Machines",
        "legExtensionMachine": "Machines",
        "legCurlMachine": "Machines",
    }
    items = []
    for eid in ids:
        raw_label = labels.get(eid, eid).strip('"')
        items.append({
            "id": eid,
            "label": raw_label,
            "category": categories.get(eid, "Other"),
            "weighted": (eid not in non_weighted) if weighted_default else False,
        })
    return items


def parse_exercises() -> list[dict]:
    src = (ROOT / "HearthFit/Core/Exercises.swift").read_text(encoding="utf-8")
    muscle_to_group = {
        "chest": "push",
        "shoulders": "push",
        "triceps": "push",
        "back": "pull",
        "biceps": "pull",
        "quads": "legs",
        "glutes": "legs",
        "hamstrings": "legs",
        "calves": "legs",
    }
    muscle_labels = {
        "chest": "Chest",
        "shoulders": "Shoulders",
        "triceps": "Triceps",
        "back": "Back",
        "biceps": "Biceps",
        "quads": "Quads",
        "glutes": "Glutes",
        "hamstrings": "Hamstrings",
        "calves": "Calves",
    }
    body = parse_case_block(src, "Exercise")
    ids: list[str] = []
    for line in body.splitlines():
        if re.match(r"\s*var\s+id\b", line):
            break
        if line.strip().startswith("case ") and ":" not in line:
            part = line.strip()[5:]
            ids.extend(k.strip() for k in part.split(",") if k.strip())
    titles = parse_switch_map(body, "title")
    # Handle multiline muscle mapping cleanly
    muscle_match = re.search(r"var\s+muscle\s*:\s*Muscle\s*\{(.*?)\n    \}", body, re.S)
    muscles: dict[str, str] = {}
    if muscle_match:
        block = re.sub(r",\s*\n\s*", ", ", muscle_match.group(1))
        for line in block.splitlines():
            m = re.match(r"\s*case\s+([^:]+):\s*\.([a-zA-Z0-9_]+)", line)
            if m:
                for k in m.group(1).split(","):
                    muscles[k.strip().lstrip(".")] = m.group(2)

    gear_match = re.search(r"var\s+gear\s*:\s*Set<Equipment>\s*\{(.*?)\n    \}", body, re.S)
    gears: dict[str, list[str]] = {}
    if gear_match:
        block = re.sub(r",\s*\n\s*", ", ", gear_match.group(1))
        for line in block.splitlines():
            m = re.match(r"\s*case\s+([^:]+):\s*\[([^\]]*)\]", line)
            if m:
                items = [g.strip().lstrip(".") for g in m.group(2).split(",") if g.strip()]
                for k in m.group(1).split(","):
                    gears[k.strip().lstrip(".")] = items

    single_db_ok = {"gobletSquat", "tricepsExtension", "pullover", "dumbbellBridge"}

    # Parse single_db_ok directly from perHand if present
    ph_match = re.search(r"!\[([^\]]+)\]\.contains\(self\)", body)
    if ph_match:
        single_db_ok = {x.strip().lstrip(".") for x in ph_match.group(1).split(",") if x.strip()}

    exercises = []
    for eid in ids:
        g_list = gears.get(eid, [])
        m_id = muscles.get(eid, "chest")
        heavy = "barbell" in g_list
        per_hand = ("dumbbells" in g_list) and (eid not in single_db_ok)
        if heavy:
            eq_label = "Barbell"
        elif "dumbbells" in g_list:
            eq_label = "Dumbbells · each" if per_hand else "One dumbbell"
        elif "kettlebell" in g_list:
            eq_label = "Kettlebell"
        elif "resistanceBand" in g_list:
            eq_label = "Resistance band"
        elif "highCable" in g_list:
            eq_label = "High cable"
        elif "lowCable" in g_list:
            eq_label = "Low cable"
        elif "pullUpBar" in g_list:
            eq_label = "Pull-up bar"
        elif "dipBar" in g_list:
            eq_label = "Dip bar"
        elif not g_list:
            eq_label = "Bodyweight"
        else:
            eq_label = "Machine"

        exercises.append({
            "id": eid,
            "title": titles.get(eid, eid).strip('"'),
            "muscle": muscle_labels.get(m_id, m_id.title()),
            "group": muscle_to_group.get(m_id, "push"),
            "gear": g_list,
            "heavy": heavy,
            "perHand": per_hand,
            "equipmentLabel": eq_label,
        })
    return exercises


def sync_motion() -> int:
    sys.path.insert(0, str(ROOT / "design" / "motion"))
    from native import web_movie

    source = ROOT / "HearthFit" / "Motion"
    guides_all = json.loads((source / "ExerciseGuides.json").read_text(encoding="utf-8"))
    guide_map = {item["id"]: item for item in guides_all}

    showcase_out = []
    for item in SHOWCASE_EXERCISES:
        eid = item["id"]
        guide = guide_map[eid]
        cover = source / f"demo-{eid}.png"
        shutil.copy2(cover, ASSETS / "motion" / cover.name)
        for camera in (0, 1):
            web_movie(source / f"demo-{eid}-{camera}.mov", 30, ASSETS / "motion")
        showcase_out.append({
            **item,
            "angles": guide["angles"],
            "phase": guide["phase"],
            "cues": guide["cues"],
            "tracks": guide["tracks"],
            "duration": 4.0,
            "fps": 30,
            "sideFrames": 60,
            "hold": 5,
            "cover": f"assets/motion/demo-{eid}.png",
            "videos": [
                f"assets/motion/demo-{eid}-0.mp4",
                f"assets/motion/demo-{eid}-1.mp4",
            ],
        })

    # Keep usable cached angles, but don't publish removed demos or obsolete JPEGs.
    current = {Path(path).name for row in showcase_out for path in [row["cover"], *row["videos"]]}
    for asset in (ASSETS / "motion").glob("demo-*"):
        if asset.is_file() and asset.name not in current:
            asset.unlink()
    (ASSETS / "data" / "showcase.json").write_text(
        json.dumps(showcase_out, separators=(",", ":")), encoding="utf-8"
    )
    return len(showcase_out)


def main() -> None:
    for sub in ["brand", "screens", "motion", "data"]:
        # Retain the web exports so a deploy can reuse them without an Apple toolchain.
        if sub != "motion" and (ASSETS / sub).exists():
            shutil.rmtree(ASSETS / sub)
        (ASSETS / sub).mkdir(parents=True, exist_ok=True)

    # 1. Copy brand files & palette
    for src_rel, dst_rel in BRAND_FILES:
        src = ROOT / src_rel
        dst = ASSETS / dst_rel
        shutil.copy2(src, dst)

    # 2. Copy curated simulator captures
    for name in SCREEN_FILES:
        src = ROOT / "design/brand/screens" / name
        if src.exists():
            shutil.copy2(src, ASSETS / "screens" / name)

    # 3. Export the showcase videos, their transparent covers and guide tracks.
    count = sync_motion()

    # 4. Generate exact 16-equipment / 100-exercise catalog straight from Swift sources
    equipment = parse_equipment()
    exercises = parse_exercises()
    assert len(equipment) == 16, f"Expected 16 equipment items, got {len(equipment)}"
    assert len(exercises) == 100, f"Expected 100 exercises, got {len(exercises)}"

    catalog = {
        "equipment": equipment,
        "exercises": exercises,
    }
    (ASSETS / "data" / "catalog.json").write_text(
        json.dumps(catalog, separators=(",", ":")), encoding="utf-8"
    )

    # 5. Print summary and enforce Cloudflare single-file safety (<25 MiB)
    total_bytes = 0
    max_file = (0, "")
    for path in sorted(ASSETS.rglob("*")):
        if path.is_file():
            sz = path.stat().st_size
            total_bytes += sz
            if sz > max_file[0]:
                max_file = (sz, str(path.relative_to(SITE)))
            if sz > 24 * 1024 * 1024:
                raise RuntimeError(f"File exceeds safe Cloudflare asset limit: {path} ({sz} bytes)")

    print(f"Synced {count} showcase exercises ({count * 2} MP4 + {count} PNG)")
    print(f"Parsed {len(equipment)} equipment items, {len(exercises)} exercises from Swift sources")
    print(f"Total assets: {total_bytes / (1024 * 1024):.2f} MB (largest: {max_file[1]} at {max_file[0] / 1024:.1f} KB)")


if __name__ == "__main__":
    main()
