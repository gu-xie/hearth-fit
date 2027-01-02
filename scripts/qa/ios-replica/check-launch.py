"""Check one offline process launch per console file against the v1 fixture."""
import re
import sys
from pathlib import Path


def check(path):
    events = re.findall(r"^Replica (.+?) process_ms=(\d+)\r?$", path.read_text(), re.M)
    if sum(stage == "app-init" for stage, _ in events) != 1:
        raise ValueError("expected one process launch")
    stages = ["app-init", "before-open", "restored", "init-complete",
              "build-tab=journal", "Journal appeared revision=12 workouts=1"]
    launch = []
    for stage, ms in events:
        if stage == "build-tab=journal" and launch and launch[-1][0] == stage:
            continue
        launch.append((stage, int(ms)))
        if stage.startswith("Journal appeared"):
            break
    if [stage for stage, _ in launch] != stages:
        raise ValueError("expected restore, only Journal built, then revision 12 with one workout")
    times = [ms for _, ms in launch]
    if times != sorted(times):
        raise ValueError("out-of-order process timestamps")
    if times[-1] >= 1000:
        raise ValueError(f"populated Journal took {times[-1]} ms, must be under 1000 ms")
    return times[-1]


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Pass a separate console file for each offline launch")
    failed = False
    for name in sys.argv[1:]:
        try:
            print(f"{name} passed in {check(Path(name))} ms")
        except ValueError as error:
            print(f"{name} failed — {error}", file=sys.stderr)
            failed = True
    sys.exit(int(failed))
