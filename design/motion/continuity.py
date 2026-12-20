"""Check the actual 55 poses used in a rep against both cameras and the motion manifest."""

import argparse
import json
from math import cos, pi
from pathlib import Path

import bpy
import numpy as np
from numpy.linalg import norm

import studio
from assets import DESTINATION, exercise_id
from track import points


def camera(key, angle):
    scene = studio.scene_setup(key, angle, 240, 200, 4, "CPU")
    bpy.context.view_layer.update()
    lens = scene.camera
    # Orthographic projection, normalized with upper-left origin as in SwiftUI.
    rotation = np.array(lens.matrix_world)[:3, :2]
    axes = rotation * [1.0, -1.2] / lens.data.ortho_scale
    return axes, 0.5 - np.array(lens.location) @ axes


def verify(key, guide):
    cameras = [camera(key, n) for n in (0, 1)]
    prev = None
    maximum = 0.0
    margin = 1.0
    for index in range(55):
        t = 0.5 - 0.5 * cos(pi * index / 54)
        pose = studio.actor(key, t)
        current = np.concatenate(studio.mesh.verts)
        assert np.isfinite(current).all(), (key, index, "Nonfinite mesh")
        if prev is not None:
            delta = norm(current - prev, axis=1)
            maximum = max(maximum, float(delta.max()))
            assert delta.max() < 0.045, (key, index, "Mesh jump", delta.max(), delta.argmax())
        prev = current
        for limbs, a, b in ((pose["legs"], 0.451, 0.453), (pose["arms"], 0.325, 0.321)):
            for side, root, joint, end, _ in limbs:
                assert abs(norm(root - joint) - a) < 0.002, (key, index, side, norm(root - joint))
                assert abs(norm(end - joint) - b) < 0.002, (key, index, side, norm(end - joint))
        for view, (axes, offset) in enumerate(cameras):
            # The two wall panels intentionally continue offscreen.
            if key not in ("wallTricepsExtension", "wallPushUp"):
                xy = current @ axes + offset
                margin = min(margin, float(xy.min()), 1 - float(xy.max()))
            landmarks = np.array(points(key, t, view)) @ axes + offset
            reference = np.array(guide["tracks"][view])[:, index, :]
            assert np.allclose(landmarks, reference, atol=0.00002), (key, index, view, "Stale motion path")
    assert margin > 0, (key, "Out of frame", margin)
    print(f"Checked {key}: maximum step {maximum * 1000:.1f} mm", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("lifts", nargs="*", help="Blender scene keys to check, or all if omitted")
    parser.add_argument("--folder", type=Path, default=DESTINATION)
    args = parser.parse_args()
    guides = json.loads((args.folder / "ExerciseGuides.json").read_text())
    by_id = {x["id"]: x for x in guides}
    keys = list(studio.BASE_MUSCLES) + list(studio.extensions())
    assert set(by_id) == {exercise_id(k) for k in keys}, "Stale exercise list"
    for key in args.lifts or keys:
        verify(key, by_id[exercise_id(key)])


if __name__ == "__main__":
    main()
