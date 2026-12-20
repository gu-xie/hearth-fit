"""Assemble closed 4s loops from 55 constrained poses. No interpolated frames."""

import os
import subprocess
import sys
from pathlib import Path

from assets import DESTINATION, basename, default_cover

ff = os.environ.get("FF", "ffmpeg")
source = Path(sys.argv[1] if len(sys.argv) > 1 else "frames")
dest = Path(sys.argv[2]) if len(sys.argv) > 2 else DESTINATION
dest.mkdir(exist_ok=True, parents=True)
covers = {}
for f in sorted(source.glob("*-054.png")):
    key = f.stem[:-4]
    files = sorted(source.glob(key + "-???.png"))
    assert len(files) == 55, (key, len(files))
    pose, camera = key.rsplit("-", 1)
    if camera == "0":
        covers[pose] = default_cover(pose)
    target = dest / (basename(pose) + "-" + camera + ".mp4")
    if target.exists() and min(target.stat().st_mtime - f.stat().st_mtime for f in files) > 0:
        continue
    tmp = target.with_suffix(".pending.mp4")
    filters = (
        "[0:v]split=2[up][down];[up]tpad=start=5:start_mode=clone,setpts=PTS-STARTPTS[a];"
        "[down]reverse,tpad=start=5:start_mode=clone,setpts=PTS-STARTPTS[b];"
        "[a][b]concat=n=2:v=1:a=0,scale=iw:ih:out_color_matrix=bt709:flags=lanczos,format=yuv420p[video]"
    )
    cmd = [
        ff,
        "-nostdin",
        "-hide_banner",
        "-v",
        "error",
        "-y",
        "-framerate",
        "30",
        "-i",
        str(source / (key + "-%03d.png")),
        "-filter_complex",
        filters,
        "-map",
        "[video]",
        "-an",
        "-r",
        "30",
        "-c:v",
        "libx264",
        "-preset",
        "slow",
        "-crf",
        "20",
        "-g",
        "30",
        "-keyint_min",
        "30",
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
