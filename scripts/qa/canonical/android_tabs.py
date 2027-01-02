"""Collect 20 complete paired tab cycles on the isolated Android replica app."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

from mark_tabs import timings
from measurements import require

APP = "app.hearthfit.android.replicatest"
TABS = ("Week", "Muscles", "Journal", "Health", "Today")


def collect(driver, serial, directory):
    require(re.fullmatch(r"emulator-\d+", serial), "synthetic emulator required")
    directory = directory.resolve()
    directory.mkdir(mode=0o700, parents=True, exist_ok=False)

    def run(*args):
        return subprocess.check_output(args, cwd=directory, text=True)

    def press(name):
        nodes = [json.loads(line) for line in run(driver, "snapshot", "--raw").splitlines()
                 if line.startswith("{")]
        labels = [node["rect"] for node in nodes if node.get("bundleId") == APP
                  and node.get("label") == name and node.get("visibleToUser")]
        require(labels, "missing tab in test app")
        rect = max(labels, key=lambda frame: frame["y"])
        run(driver, "press", str(rect["x"] + rect["width"] // 2), str(rect["y"] + rect["height"] // 2))
        require(f'"{name}" [selected]' in run(driver, "snapshot"), "tab selection failed")

    adb = ["adb", "-s", serial]
    initial = run(driver, "open", APP, "--relaunch")
    require('"Today" [selected]' in initial and "50.2" in initial, "unpopulated synthetic Today")
    pid = run(*adb, "shell", "pidof", APP).strip()
    require(pid.isdecimal(), "missing app process")
    movie = directory / "tabs.mp4"
    run(driver, "record", "start", "--scope", "device", "--hide-touches", str(movie))
    try:
        for _ in range(20):
            for name in TABS:
                press(name)
    finally:
        run(driver, "record", "stop")
    logs = run(*adb, "logcat", "-d", "--pid=" + pid, "-s", "CanonicalTab:I")
    lines = "\n".join(line for line in logs.splitlines() if "CanonicalTab:" in line)
    (directory / "tabs.log").write_text(lines + "\n")
    result = dict(screens=timings(lines), video=movie.name,
                  video_sha256=hashlib.sha256(movie.read_bytes()).hexdigest())
    (directory / "tabs.json").write_text(json.dumps(result, indent=2) + "\n")
    verify_tabs(directory)


def verify_tabs(directory):
    report = json.loads((directory / "tabs.json").read_text())
    samples = timings((directory / "tabs.log").read_text())
    require(report["screens"] == samples, "Android draw counters do not match captured log")
    require(all(row["p95_ms"] < 500 for row in samples.values()), "paired screen reached 500 ms")
    movie = directory / "tabs.mp4"
    require(report["video"] == movie.name and
            report["video_sha256"] == hashlib.sha256(movie.read_bytes()).hexdigest(),
            "wrong Android tab recording")
    duration = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
        "-show_entries", "stream=duration", "-of", "csv=p=0", str(movie)])
    require(float(duration) * 1e9 >= sum(sum(row["samples_ns"]) for row in samples.values()),
            "incomplete Android tab video")
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("driver")
    parser.add_argument("serial")
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    collect(args.driver, args.serial, args.directory)
