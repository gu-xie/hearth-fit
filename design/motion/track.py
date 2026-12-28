"""Project the equipment or body landmark for each pose into the two camera views."""

import argparse
import json
from pathlib import Path

import bpy
from bpy_extras.object_utils import world_to_camera_view

from assets import DESTINATION, exercise_id
from studio import V, X, Z, extensions, rig, scene_setup, vec
from timeline import guide_timing, poses

# Scene key, camera pair, phases and cues for the original five movements.
BASE_GUIDES = [
    (
        "bench",
        ["Angled", "Overhead"],
        ["Lower", "Press"],
        ["Lower the bar toward your chest.", "Press up, keeping both feet planted."],
    ),
    (
        "row",
        ["Side", "Rear"],
        ["Pull", "Lower"],
        ["Draw your elbows back toward your ribs.", "Keep your torso still as your arms extend."],
    ),
    (
        "squat",
        ["Side", "Front"],
        ["Lower", "Stand"],
        ["Keep the weight close to your chest.", "Push through both feet to stand."],
    ),
    (
        "press",
        ["Front", "Side"],
        ["Press", "Lower"],
        ["Press both weights overhead together.", "Lower the weights to shoulder height."],
    ),
    (
        "curl",
        ["Angled", "Side"],
        ["Curl", "Lower"],
        ["Keep your elbows close to your sides.", "Lower slowly without swinging."],
    ),
]


def points(lift, r, view):
    if lift in extensions():
        return extensions()[lift].points(r, view)
    if lift == "bench":
        mid = r["arms"][0][3] * V(0, 1, 1)
        return [mid + s * 1.057 * X for s in (-1, 1)]
    if lift == "squat":
        return [r["single"] + 0.143 * Z]
    pts = []
    for s, S, E, G, axis in r["arms"]:
        if lift == "row":
            if s == (-1 if view == 0 else 1):
                continue
            pts.append(G + (0.152 if view == 0 else -0.152) * axis)
        else:
            if view == 1 and s > 0:
                continue
            pts.append(G + s * 0.15 * axis)
    return pts


def build(folder, only=None):
    folder.mkdir(parents=True, exist_ok=True)
    entries = []
    catalog = list(BASE_GUIDES)
    for key, module in extensions().items():
        metadata = module.MOVES[key]
        catalog.append((key, metadata["angles"], metadata["phase"], metadata["cues"]))
    if only:
        unknown = set(only) - {row[0] for row in catalog}
        if unknown:
            raise ValueError(f"Unknown scenes: {unknown}")
        saved = {e["id"]: e for e in json.loads((folder / "ExerciseGuides.json").read_text())}
    for name, angles, phase, cues in catalog:
        if only and name not in only:
            entries.append(saved[exercise_id(name)])
            continue
        tracks = []
        frames = [rig(name, *pose) for pose in poses(name)]
        for v in [0, 1]:
            scene = scene_setup(name, v, 960, 800, 8, "CPU")
            bpy.context.view_layer.update()
            positions = []
            for i, frame in enumerate(frames):
                taps = []
                for point in points(name, frame, v):
                    coord = world_to_camera_view(scene, scene.camera, vec(point))
                    x, y = coord.x, 1 - coord.y
                    assert 0.01 < x < 0.99 and 0.01 < y < 0.99, (name, v, x, y)
                    taps.append([round(x, 5), round(y, 5)])
                assert len(taps) in (1, 2) and (not positions or len(positions[-1]) == len(taps)), (
                    name,
                    v,
                    i,
                )
                positions.append(taps)
            tracks.append([list(t) for t in zip(*positions)])
        entries.append(
            dict(
                id=exercise_id(name),
                angles=angles,
                phase=phase,
                cues=cues,
                tracks=tracks,
            )
        )
        if timing := guide_timing(name):
            entries[-1]["timing"] = timing
    if len({item["id"] for item in entries}) != len(entries):
        raise ValueError("Duplicate exercise keys in motion catalog")
    print(f"Projected paths for {len(only or entries)} exercises")
    (folder / "ExerciseGuides.json").write_text(
        json.dumps(entries, ensure_ascii=False, separators=(",", ":")) + "\n"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path, nargs="?", default=DESTINATION)
    parser.add_argument("--only", nargs="+", help="Update these Blender scene keys in an existing catalog")
    args = parser.parse_args()
    build(args.folder, args.only)
