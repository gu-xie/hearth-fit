"""Check every rendered pose, both cameras, the motion manifest and the loop seam."""

import argparse
import json
from pathlib import Path

import bpy
import numpy as np
from numpy.linalg import norm

import studio
from assets import DESTINATION, exercise_id
from timeline import PHASE_FRAMES, guide_timing, poses
from track import points


def camera(key, angle):
    scene = studio.scene_setup(key, angle, 240, 200, 4, "CPU")
    bpy.context.view_layer.update()
    lens = scene.camera
    # Orthographic projection, normalized with upper-left origin as in SwiftUI.
    rotation = np.array(lens.matrix_world)[:3, :2]
    axes = rotation * [1.0, -1.2] / lens.data.ortho_scale
    return axes, 0.5 - np.array(lens.location) @ axes


def verify_overhead_extension(pose, index):
    """Catch a detached grip, a collapsed elbow or the bell passing through the head."""
    axis = pose["bell_axis"]
    center = pose["single"]
    head = pose["hip"] + 0.619 * pose["w"] + 0.025 * pose["f"] + 0.13 * pose["hw"]
    for side, shoulder, elbow, grip, _ in pose["arms"]:
        contact = center + 0.059 * axis + side * 0.084 * studio.X
        assert norm(grip - contact) < 0.001, (index, side, "Lost contact with upper disc")
        assert side * elbow[0] > 0.14, (index, side, "Elbow too close to head")
        upper = studio.unit(elbow - shoulder)
        assert upper[2] > 0.97, (index, side, "Unsteady upper arm")
    # Test the entire dumbbell against a sphere enclosing the head.
    nearest = center + np.clip(np.dot(head - center, axis), -0.152, 0.152) * axis
    assert norm(nearest - head) > 0.12 + 0.078, (index, "Dumbbell intersects head")


# Regression windows for the authored 3D poses, independent of camera
# foreshortening. These are animation checks, not exercise prescriptions.
ENDPOINTS = {
    # scene: (joint, flexed angle, extended angle)
    "tricepsExtension": ("elbow", (44, 55), (152, 166)),
    "cableCurl": ("elbow", (27, 39), (160, 175)),
    "cablePushdown": ("elbow", (49, 62), (165, 179)),
    "press": ("elbow", (37, 53), (165, 177)),
    "squat": ("knee", (40, 53), (170, 179)),
    "hangingKneeRaise": ("hip", (34, 47), (165, 178)),
    "kettlebellRow": ("elbow", (60, 74), (165, 178)),
}


def check_range(key, pose, t):
    joint, flexed, extended = ENDPOINTS[key]
    for i in (0, 1):
        if key == "kettlebellRow" and i == 0:
            continue  # This hand stays on the front thigh.
        side, shoulder, elbow, grip, _ = pose["arms"][i]
        _, hip, knee, foot, _ = pose["legs"][i]
        a, b, c = {"elbow": (shoulder, elbow, grip), "knee": (hip, knee, foot), "hip": (shoulder, hip, knee)}[joint]
        dot = np.dot(studio.unit(a - b), studio.unit(c - b))
        angle = np.degrees(np.arccos(np.clip(dot, -1, 1)))
        assert flexed[0] <= angle <= extended[1], (key, joint, "Overtravel", angle)
        if t in (0, 1):
            bent = t == (0 if key in ("press", "cablePushdown") else 1)
            low, high = flexed if bent else extended
            assert low <= angle <= high, (key, joint, t, angle)
        if key == "press" and t == 0:
            assert abs(grip[2] - shoulder[2]) < 0.10, "Press starts above shoulder level"
        if key == "squat":
            assert abs(foot[2] - 0.104) < 1e-6, "Foot left floor"
            palm = pose["single"] + 0.059 * studio.Z + side * 0.097 * studio.X
            assert norm(grip - palm) < 0.001, "Goblet grip lost the upper disc"
            thigh = studio.unit(knee - hip)
            closest = hip + np.clip((elbow - hip) @ thigh, 0, 0.451) * thigh
            assert norm(elbow - closest) > 0.12, "Elbow intersects thigh"
        if key == "hangingKneeRaise":
            assert norm(grip - studio.V(side * 0.28, 0, 2.35)) < 1e-6, "Lost bar"
        if key in ("cableCurl", "cablePushdown"):
            assert pose["travel"] >= -1e-6, "Stack passed through the base plates"


def check_side(key, pose, side):
    """Check geometry on each side, not just which limb the guide labels."""
    i = int(side > 0)
    _, shoulder, _, hand, _ = pose["arms"][i]
    _, opposite, elbow, other_hand, _ = pose["arms"][1 - i]
    _, hip, knee, foot, _ = pose["legs"][i]
    _, _, other_knee, other_foot, _ = pose["legs"][1 - i]
    if key == "bicycleCrunch":
        assert norm(elbow - knee) < 0.18 and other_foot[1] > 0.9, (key, side)
    elif key == "deadBug":
        assert hand[1] < -1 and other_foot[1] > 0.9 and other_hand[2] > 0.75 and knee[2] > 0.55, (key, side)
    elif key == "mountainClimber":
        assert knee[1] > 0.40 and other_knee[1] < -0.30 and other_foot[1] < -0.8, (key, side)
    elif key == "plankShoulderTap":
        assert norm(hand - opposite) < 0.14 and other_hand[2] < 0.03, (key, side)
    elif key == "crossBodyCurl":
        assert side * hand[0] < -0.04 and shoulder[2] - hand[2] < 0.12 and other_hand[2] < 0.91, (key, side)
    elif key == "lateralLunge":
        assert side * foot[0] > 0.85 and side * hip[0] > 0.7 and abs(other_foot[0]) < 0.15, (key, side)
    elif key == "birdDog":
        assert hand[1] > 0.9 and hand[2] > 0.6 and other_foot[1] < -1 and other_foot[2] > 0.5, (key, side)
        assert other_hand[2] < 0.03 and knee[2] < 0.07, (key, side, "Lost floor contact")
    elif key == "swimmer":
        assert hand[2] > 0.26 and other_foot[2] > 0.26 and other_hand[2] < 0.08 and foot[2] < 0.1, (key, side)
    else:
        raise ValueError(f"Missing alternating pose check for {key}")


def verify(key, guide):
    cameras = [camera(key, n) for n in (0, 1)]
    phases = PHASE_FRAMES.get(key)
    assert guide.get("timing") == guide_timing(key), (key, "Stale timing")
    frames = poses(key)
    assert all(len(track) == len(frames) for view in guide["tracks"] for track in view), key
    sides = []
    prev = None
    maximum = 0.0
    margin = 1.0
    for index, frame in enumerate(frames):
        pose = studio.actor(key, *frame)
        if key == "tricepsExtension":
            verify_overhead_extension(pose, index)
        if key in ENDPOINTS:
            check_range(key, pose, frame.t)
        if phases and len(phases) == 4 and frame.t == 1 and not frame.returning:
            check_side(key, pose, frame.side)
            sides.append(frame.side)
        current = np.concatenate(studio.mesh.verts)
        assert np.isfinite(current).all(), (key, index, "Nonfinite mesh")
        if prev is None:
            start = current
        else:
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
            landmarks = np.array(points(key, pose, view)) @ axes + offset
            reference = np.array(guide["tracks"][view])[:, index, :]
            assert np.allclose(landmarks, reference, atol=0.00002), (key, index, view, "Stale motion path")
    if phases:
        assert norm(current - start, axis=1).max() < 0.001, (key, "Loop seam")
        if len(phases) == 4:
            assert sides == [1, -1], (key, "Missing switch")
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
