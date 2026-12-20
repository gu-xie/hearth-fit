"""Project the equipment or body landmark for each pose into the two camera views."""

import json
from math import cos, pi
from pathlib import Path

import bpy
from bpy_extras.object_utils import world_to_camera_view

from assets import DESTINATION, exercise_id
from studio import V, X, Z, extensions, rig, scene_setup, vec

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


def points(lift, t, view):
    r = rig(lift, t)
    if lift in extensions():
        return extensions()[lift].points(r, view)
    if lift == "bench":
        mid = r["arms"][0][3] * V(0, 1, 1)
        return [mid + s * 1.057 * X for s in (-1, 1)]
    if lift == "squat":
        mid = r["arms"][0][3] * V(0, 1, 1) - 0.046 * Z
        return [mid + 0.143 * Z]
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


def build(folder):
    folder.mkdir(parents=True, exist_ok=True)
    entries = []
    poses = list(BASE_GUIDES)
    for key, module in extensions().items():
        metadata = module.MOVES[key]
        poses.append((key, metadata["angles"], metadata["phase"], metadata["cues"]))
    for name, angles, phase, cues in poses:
        tracks = []
        for v in [0, 1]:
            scene = scene_setup(name, v, 960, 800, 8, "CPU")
            bpy.context.view_layer.update()
            positions = []
            for i in range(55):
                t = 0.5 - 0.5 * cos(pi * i / 54)
                taps = []
                for point in points(name, t, v):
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
    if len({item["id"] for item in entries}) != len(entries):
        raise ValueError("Duplicate exercise keys in motion catalog")
    print(f"Projected paths for {len(entries)} exercises")
    (folder / "ExerciseGuides.json").write_text(
        json.dumps(entries, ensure_ascii=False, separators=(",", ":")) + "\n"
    )


if __name__ == "__main__":
    import sys

    build(Path(sys.argv[1]) if len(sys.argv) > 1 else DESTINATION)
