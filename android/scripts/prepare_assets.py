#!/usr/bin/env python3
"""Prepare all offline media, recovery anatomy, and brand icons for Hearth Fit Android."""

from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

REPO_ROOT = Path(__file__).resolve().parents[2]
ANDROID_APP = REPO_ROOT / "android" / "app" / "src" / "main"
MOTION_SRC = REPO_ROOT / "HearthFit" / "Motion"
RECOVERY_SRC = REPO_ROOT / "HearthFit" / "Recovery"
ICON_SRC = REPO_ROOT / "HearthFit" / "Assets.xcassets" / "AppIcon.appiconset" / "BlueSteel.png"

MOTION_DST = ANDROID_APP / "assets" / "motion"
RECOVERY_DST = ANDROID_APP / "assets" / "recovery"
RES_DIR = ANDROID_APP / "res"

STUDIO_HEX = "0xC8CDD3"


def probe_fps(mov_path: Path) -> str:
    out = subprocess.check_output(
        [
            "ffprobe", "-v", "error", "-select_streams", "v:0",
            "-show_entries", "stream=r_frame_rate",
            "-of", "default=noprint_wrappers=1:nokey=1",
            str(mov_path),
        ],
        text=True,
    ).strip()
    if out in ("60/1", "60"):
        return "60"
    return "30"


def convert_movie(mov_path: Path) -> tuple[str, int]:
    mp4_path = MOTION_DST / (mov_path.stem + ".mp4")
    if mp4_path.exists() and mp4_path.stat().st_mtime >= mov_path.stat().st_mtime and mp4_path.stat().st_size > 10_000:
        return mp4_path.name, mp4_path.stat().st_size

    fps = probe_fps(mov_path)
    tmp_path = mp4_path.with_suffix(".tmp.mp4")
    cmd = [
        "ffmpeg", "-y", "-v", "error",
        "-f", "lavfi", "-i", f"color=c={STUDIO_HEX}:s=960x800:r={fps}",
        "-i", str(mov_path),
        "-filter_complex", "[0:v][1:v]overlay=shortest=1:format=rgb:alpha=premultiplied,format=yuv420p",
        "-an",
        "-c:v", "libx264",
        "-profile:v", "main",
        "-level", "3.1",
        "-preset", "medium",
        "-crf", "26",
        "-g", "15",
        "-keyint_min", "15",
        "-movflags", "+faststart",
        str(tmp_path),
    ]
    subprocess.check_call(cmd)
    tmp_path.replace(mp4_path)
    return mp4_path.name, mp4_path.stat().st_size


def prepare_icons() -> None:
    densities = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    for folder, size in densities.items():
        out_dir = RES_DIR / folder
        out_dir.mkdir(parents=True, exist_ok=True)
        square = out_dir / "ic_launcher.png"
        round_icon = out_dir / "ic_launcher_round.png"
        subprocess.check_call([
            "magick", str(ICON_SRC),
            "-resize", f"{size}x{size}",
            "-strip", str(square),
        ])
        subprocess.check_call([
            "magick", str(ICON_SRC),
            "-resize", f"{size}x{size}",
            "(", "+clone", "-alpha", "extract",
            "-draw", f"fill black polygon 0,0 0,{size} {size},{size} {size},0 fill white circle {size/2},{size/2} {size/2},0",
            ")", "-alpha", "off", "-compose", "CopyOpacity", "-composite",
            "-strip", str(round_icon),
        ])

    # Adaptive icon foreground (432x432 padded into safe zone) + XML
    drawable_nodpi = RES_DIR / "drawable-nodpi"
    drawable_nodpi.mkdir(parents=True, exist_ok=True)
    fg = drawable_nodpi / "ic_launcher_foreground.png"
    subprocess.check_call([
        "magick", str(ICON_SRC),
        "-resize", "312x312",
        "-background", "#0B111B",
        "-gravity", "center",
        "-extent", "432x432",
        "-strip", str(fg),
    ])

    anydpi = RES_DIR / "mipmap-anydpi-v26"
    anydpi.mkdir(parents=True, exist_ok=True)
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
</adaptive-icon>
"""
    (anydpi / "ic_launcher.xml").write_text(adaptive_xml)
    (anydpi / "ic_launcher_round.xml").write_text(adaptive_xml)


def main() -> int:
    MOTION_DST.mkdir(parents=True, exist_ok=True)
    RECOVERY_DST.mkdir(parents=True, exist_ok=True)

    print("→ Preparing launcher icons...")
    prepare_icons()

    print("→ Copying ExerciseGuides.json, 100 cover PNGs, and 39 recovery PNGs...")
    shutil.copy2(MOTION_SRC / "ExerciseGuides.json", MOTION_DST / "ExerciseGuides.json")
    covers = sorted(MOTION_SRC.glob("demo-*.png"))
    for p in covers:
        shutil.copy2(p, MOTION_DST / p.name)
    recoveries = sorted(RECOVERY_SRC.glob("recovery-*.png"))
    for p in recoveries:
        shutil.copy2(p, RECOVERY_DST / p.name)
    print(f"  Copied {len(covers)} covers and {len(recoveries)} recovery images.")

    movs = sorted(MOTION_SRC.glob("demo-*.mov"))
    print(f"→ Compositing and encoding {len(movs)} exercise demos over {STUDIO_HEX} using {os.cpu_count() or 4} workers...")
    total_bytes = 0
    done = 0
    workers = min(10, max(2, (os.cpu_count() or 4) - 2))
    with ThreadPoolExecutor(max_workers=workers) as pool:
        futures = [pool.submit(convert_movie, m) for m in movs]
        for fut in as_completed(futures):
            name, size = fut.result()
            total_bytes += size
            done += 1
            if done % 40 == 0 or done == len(movs):
                print(f"  [{done}/{len(movs)}] {total_bytes / (1024 * 1024):.1f} MiB total")

    guides = json.loads((MOTION_DST / "ExerciseGuides.json").read_text())
    assert len(guides) == 100, f"Expected 100 guides, got {len(guides)}"
    assert len(covers) == 100, f"Expected 100 covers, got {len(covers)}"
    assert len(movs) == 200, f"Expected 200 videos, got {len(movs)}"
    assert len(recoveries) == 39, f"Expected 39 recovery PNGs, got {len(recoveries)}"
    print(f"✓ All Android assets ready ({total_bytes / (1024 * 1024):.1f} MiB of MP4 demos).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
