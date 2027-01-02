"""Measure a complete offline Journal series using the bound simulator driver."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import uuid

check = runpy.run_path(str(Path(__file__).resolve().parents[1] / "ios-replica/check-launch.py"))["check"]


def launch(args, console):
    probe = ["-replica-probe", str(uuid.UUID(args.fixture)), "-healthv5-skip-setup",
             "-healthv5-tab", "journal", "-healthv5-clock", "2026-11-02T12:00"]
    subprocess.run([args.driver, "open", args.bundle, "--relaunch", "--no-snapshot",
                    "--launch-console", str(console),
                    *[flag for arg in probe for flag in ("--launch-args", arg)]], check=True)


def measure(args):
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if args.seed:
        launch(args, out / "seed.log")
        return
    video = out / "launches.mp4"
    logs = [out / f"{i:02}.log" for i in range(1, 11)]
    if any(file.exists() for file in [video, *logs]):
        raise ValueError("Keep prior measurements and use a fresh evidence directory")
    loads = []
    subprocess.run([args.driver, "record", "start", "--scope", "device", str(video)], check=True)
    try:
        for log in logs:
            loads.append(os.getloadavg())
            (out / "loads.json").write_text(json.dumps(loads))
            launch(args, log)
    finally:
        subprocess.run([args.driver, "record", "stop"], cwd=out, check=True)
    summarize(out, logs, loads)


def summarize(out, logs, loads):
    video = out / "launches.mp4"
    times = [check(log) for log in logs]
    result = dict(process_ms=times, p95_ms=max(times), logical_cpus=os.cpu_count(),
                  load_1_5_15=loads, video=video.name,
                  video_sha256=hashlib.sha256(video.read_bytes()).hexdigest())
    (out / "series.json").write_text(json.dumps(result, indent=2) + "\n")
    print(times)


def verify_series(out):
    """Recompute the nearest-rank p95 from all ten independent process logs."""
    import math
    from measurements import require

    result = json.loads((out / "series.json").read_text())
    loads = result["load_1_5_15"]
    require(type(result["logical_cpus"]) is int and result["logical_cpus"] > 0 and
            len(loads) in (2, 10) and all(len(triple) == 3 and all(
                type(n) in (float, int) and math.isfinite(n) and n >= 0 for n in triple)
                for triple in loads), "missing launch load measurements")
    times = [check(out / f"{i:02}.log") for i in range(1, 11)]
    require(min(times) > 0 and times == result["process_ms"] and
            result["p95_ms"] == max(times) < 1000, "incorrect iOS launch series")
    video = out / "launches.mp4"
    require(result["video"] == video.name and
            result["video_sha256"] == hashlib.sha256(video.read_bytes()).hexdigest(),
            "wrong launch recording")
    seconds = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
        "-show_entries", "stream=duration", "-of", "csv=p=0", str(video)])
    require(float(seconds) * 1000 >= sum(times), "incomplete launch series recording")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("driver")
    parser.add_argument("bundle")
    parser.add_argument("fixture")
    parser.add_argument("output", type=Path)
    parser.add_argument("--seed", action="store_true")
    measure(parser.parse_args())
