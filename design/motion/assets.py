"""Keep the original five Blender scene names separate from Swift's exercise IDs."""

from pathlib import Path

DESTINATION = Path(__file__).resolve().parents[2] / "HearthFit" / "Motion"
# Reference for matte extraction and browser exports. iOS sets its own
# playback color in MovementStagePalette without rebuilding the media.
STUDIO_COLOR = "C8CDD3"
POSE_IDS = {
    "bench": "benchPress",
    "row": "dumbbellRow",
    "squat": "gobletSquat",
    "press": "shoulderPress",
    "curl": "curl",
    "bodySquat": "squat",
}


def exercise_id(pose):
    return POSE_IDS.get(pose, pose)


def basename(pose):
    return "demo-" + exercise_id(pose)


def default_cover(pose):
    return {
        "bench": 15, "row": 30, "squat": 36, "press": 25, "curl": 32,
        "chestDip": 42, "tricepsDip": 44,
    }.get(pose, 32)
