"""Encode the rendered poses, preserving each scene's timing."""

import argparse
import os
import subprocess
from pathlib import Path

from assets import DESTINATION, basename, default_cover
from timeline import PHASE_FRAMES, frame_rate, poses

ff = os.environ.get("FF", "ffmpeg")
parser = argparse.ArgumentParser()
parser.add_argument("source", type=Path, nargs="?", default=Path("frames"))
parser.add_argument("dest", type=Path, nargs="?", default=DESTINATION)
parser.add_argument("--only", nargs="+", help="Only encode these Blender scene keys")
args = parser.parse_args()
source, dest = args.source, args.dest
dest.mkdir(exist_ok=True, parents=True)
covers = {}
keys = [f"{scene}-{camera}" for scene in args.only for camera in (0, 1)] if args.only else sorted(
    f.stem[:-4] for f in source.glob("*-000.png")
)
if not keys:
    parser.error(f"No rendered frames in {source}")
for key in keys:
    pose, camera = key.rsplit("-", 1)
    files = sorted(source.glob(key + "-???.png"))
    expected = [source / f"{key}-{i:03}.png" for i in range(len(poses(pose)))]
    assert files == expected, (key, "Missing or extra source frames", set(files) ^ set(expected))
    rate = str(frame_rate(pose))
    if camera == "0":
        covers[pose] = default_cover(pose)
    target = dest / (basename(pose) + "-" + camera + ".mp4")
    if target.exists() and min(target.stat().st_mtime - f.stat().st_mtime for f in files) > 0:
        continue
    tmp = target.with_suffix(".pending.mp4")
    sequence = "[0:v]" if pose in PHASE_FRAMES else (
        "[0:v]split=2[up][down];[up]tpad=start=5:start_mode=clone,setpts=PTS-STARTPTS[a];"
        "[down]reverse,tpad=start=5:start_mode=clone,setpts=PTS-STARTPTS[b];"
        "[a][b]concat=n=2:v=1:a=0,"
    )
    filters = sequence + "scale=iw:ih:out_color_matrix=bt709:flags=lanczos,format=yuv420p[video]"
    cmd = [
        ff,
        "-nostdin",
        "-hide_banner",
        "-v",
        "error",
        "-y",
        "-framerate",
        rate,
        "-i",
        str(source / (key + "-%03d.png")),
        "-filter_complex",
        filters,
        "-map",
        "[video]",
        "-an",
        "-r",
        rate,
        "-c:v",
        "libx264",
        "-preset",
        "slow",
        "-crf",
        "20",
        "-g",
        rate,
        "-keyint_min",
        rate,
        "-sc_threshold",
        "0",
        "-threads",
        "4",
        "-colorspace",
        "bt709",
        "-color_trc",
        "bt709",
        "-color_primaries",
        "bt709",
        "-movflags",
        "+faststart",
        "-metadata",
        "title=Hearth Fit · " + key,
        str(tmp),
    ]
    subprocess.run(cmd, check=True)
    tmp.replace(target)
    print(target, round(target.stat().st_size / 1024), "KiB", flush=True)


# Downsample the filmstrip once to bound decoded memory even on long workouts.
for name, index in covers.items():
    f = source / f"{name}-0-{index:03}.png"
    destFrame = dest / (basename(name) + ".jpg")
    if not f.is_file() or (destFrame.exists() and destFrame.stat().st_mtime > f.stat().st_mtime):
        continue
    subprocess.run(
        [
            ff,
            "-v",
            "error",
            "-nostdin",
            "-y",
            "-i",
            str(f),
            "-frames:v",
            "1",
            "-vf",
            "scale=360:300:flags=lanczos",
            "-pix_fmt",
            "yuvj444p",
            "-q:v",
            "2",
            str(destFrame),
        ],
        check=True,
    )
    print("Cover", name, flush=True)
