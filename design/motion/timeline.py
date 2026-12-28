"""Frame clocks shared by the studio, path projection, encoder and QA."""

from math import cos, pi
from typing import NamedTuple

# Outbound and return lengths in frames. Four phases exercise both sides.
# Each leg of the movement is solved in 3D, including the recovery.
PHASE_FRAMES = {
    "tricepsExtension": (63, 51),
    "cableCurl": (46, 62),
    "cablePushdown": (41, 55),
    "press": (48, 60),
    "squat": (61, 47),
    "kettlebellRow": (44, 58),
    "hangingKneeRaise": (54, 66),
    "bicycleCrunch": (42, 42) * 2,
    "deadBug": (54, 48) * 2,
    "plankShoulderTap": (34, 38) * 2,
    "mountainClimber": (38, 40) * 2,
    "crossBodyCurl": (42, 51) * 2,
    "lateralLunge": (57, 51) * 2,
    "birdDog": (50, 48) * 2,
    "swimmer": (34, 40) * 2,
}


def frame_rate(lift):
    # Quicker knee drives need more samples for a smooth foot path.
    return 60 if lift == "mountainClimber" else 30


def guide_timing(lift):
    """The guide omits timing for the original symmetric clips."""
    phases = PHASE_FRAMES.get(lift)
    return {"frames": list(phases), "fps": frame_rate(lift)} if phases else None


class Pose(NamedTuple):
    t: float
    side: int = 1
    returning: bool = False


def poses(lift):
    """Source frames in file order. Existing symmetric demos store one sweep."""
    result = []
    for phase, count in enumerate(PHASE_FRAMES.get(lift, (55,))):
        returning = phase % 2 == 1
        for i in range(count):
            fraction = i / (count - 1)
            t = 0.5 - 0.5 * cos(pi * fraction)
            result.append(Pose(1 - t if returning else t, 1 if phase < 2 else -1, returning))
    return result
