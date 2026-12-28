"""Decode every bundled demo and validate its timing, coverage and motion."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
import subprocess
from pathlib import Path

import numpy as np

from assets import DESTINATION, POSE_IDS, STUDIO_COLOR, default_cover
from native import composite, tool
from timeline import PHASE_FRAMES, frame_rate, guide_timing

FFMPEG = os.environ.get("FF", "ffmpeg")
SAMPLES = [0] * 5 + list(range(55)) + [54] * 5 + list(reversed(range(55)))
STUDIO_RGB = tuple(bytes.fromhex(STUDIO_COLOR))


def verify_backdrop(rgb, path, target=STUDIO_RGB):
    # Measure each edge independently to catch letterboxing. A sparse grid
    # checks the actual studio behind the figure, even if the border matches.
    regions = {
        "top edge": rgb[:, :1],
        "bottom edge": rgb[:, -1:],
        "left edge": rgb[:, :, :1],
        "right edge": rgb[:, :, -1:],
        "interior": rgb[:, 5:-5:8, 5:-5:8],
    }
    for region, samples in regions.items():
        colors = np.median(samples, axis=(1, 2))
        # Allow small sRGB differences from JPEG and H.264 encoding.
        failures = np.flatnonzero(np.abs(colors - target).max(axis=1) > 5)
        if len(failures):
            frame = failures[0]
            raise AssertionError(
                f"{path} frame {frame}: {region} RGB {colors[frame].tolist()}, expected {target} ±5"
            )


def decode(path, fps=30, color=STUDIO_COLOR):
    output = ["-vf", "scale=180:150:flags=area,format=rgb24", "-fps_mode", "passthrough", "-f", "rawvideo", "-"]
    if path.suffix == ".mov" or (path.suffix == ".png" and path.name.startswith("demo-")):
        result = composite(path, fps, output, color=color, capture=True)
    else:
        cmd = [FFMPEG, "-hide_banner", "-xerror", "-nostdin", "-threads", "1", "-filter_threads", "1",
               "-i", str(path), *output]
        result = subprocess.run(cmd, capture_output=True, check=True)
    rgb = np.frombuffer(result.stdout, np.uint8).reshape((-1, 150, 180, 3))
    target = tuple(bytes.fromhex(color))
    verify_backdrop(rgb, path, target)
    # Derive the grayscale motion samples from the same decoded frames.
    images = np.rint(rgb @ np.array([0.299, 0.587, 0.114], np.float32)).astype(np.uint8)
    # A colored backdrop can have the same luminance as an entire limb.
    # Measure spatial contrast in each channel before averaging the variances.
    # Subtracting each channel's own mean keeps a solid color at zero.
    if target == STUDIO_RGB:
        variance = images.var(axis=(1, 2))
    else:
        variance = rgb.var(axis=(1, 2), dtype=np.float32).mean(axis=1)
    if variance.min() <= 9**2:
        raise AssertionError(f"Low contrast in {path} at frame {variance.argmin()}")
    return images, result.stderr.decode()


def validate_movie(file, source, scene, cover=None, color=STUDIO_COLOR):
    frames, info = decode(file, fps=frame_rate(scene), color=color)
    phases = PHASE_FRAMES.get(scene)
    count = sum(phases) if phases else len(SAMPLES)
    # The Apple decoder checks resolution, timestamps, alpha and silence for MOV files.
    if file.suffix == ".mp4":
        assert f"{frame_rate(scene)} fps" in info, file
        assert "960x800" in info and "Video: h264" in info, file
    assert len(frames) == count and "Audio:" not in info, file
    if cover is not None:
        pose = default_cover(scene)
        index = pose if phases else SAMPLES.index(pose)
        error = (frames[index] - cover.astype(np.float32)) ** 2
        assert error.mean() < 36, f"Thumbnail does not match frame {index} of {file}"
    start = 0
    peaks = []
    for i, length in enumerate(phases or (60, 60)):
        motion = frames[start:start + length]
        # Even a short scapular movement must visibly change part of the image.
        assert np.count_nonzero(np.ptp(motion, axis=0) > 24) >= 30, f"Still phase {i} in {file}"
        if i % 2 == 0:
            peaks.append(motion[-1])
        start += length
    if len(peaks) == 2:
        delta = np.abs(peaks[0].astype(float) - peaks[1])
        assert np.count_nonzero(delta > 24) >= 100, f"Repeated side in {file}"
    if not phases:
        diff = np.abs(frames[5:60].astype(float) - frames[65:][::-1])
        assert diff.mean() < 2.3, f"Return phase diverged in {file}"
    assert np.abs(frames[0].astype(float) - frames[-1]).mean() < 2.3, f"Loop seam in {file}"
    if source:
        # Compare the encoded poses to the rendered source, including legacy holds.
        images, _ = decode(source)
        assert len(images) == (count if phases else 55), source
        reference = (images if phases else images[SAMPLES]).astype(np.float32)
        error = (frames - reference) ** 2
        assert error.mean(axis=(1, 2)).max() < 36, f"Frame order or footage mismatch in {file}"
    return frames[30]


def verify_exercise(folder, frames_dir, poses, key, native, color):
    poster = folder / (f"demo-{key}.png" if native else f"demo-{key}.jpg")
    cover, _ = decode(poster, color=color)
    assert len(cover) == 1, poster
    size = poster.stat().st_size
    angle_signatures = []
    scene = poses.get(key, key)
    for view in (0, 1):
        movie = folder / (f"demo-{key}-{view}" + (".mov" if native else ".mp4"))
        source = frames_dir / f"{scene}-{view}-%03d.png" if frames_dir else None
        signature = validate_movie(movie, source, scene, cover[0] if view == 0 else None, color)
        angle_signatures.append((movie.name, signature))
        size += movie.stat().st_size
    return key, angle_signatures, size


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--folder", type=Path, default=DESTINATION)
    parser.add_argument(
        "--frames", type=Path, help="Also compare every decoded frame to a folder of PNG renders"
    )
    parser.add_argument("--only", nargs="+", help="Exercise IDs to check while rendering")
    parser.add_argument("--background", default=STUDIO_COLOR, help="Composite transparent assets over RRGGBB")
    parser.add_argument("--jobs", type=int, default=min(8, os.cpu_count() or 4), help="Parallel ffmpeg workers")
    args = parser.parse_args()
    poses = {v: k for k, v in POSE_IDS.items()}
    manifest = json.loads((args.folder / "ExerciseGuides.json").read_text())
    ids = [item["id"] for item in manifest]
    assert len(ids) == len(set(ids)), "Duplicate exercise"
    for item in manifest:
        scene = poses.get(item["id"], item["id"])
        assert item.get("timing") == guide_timing(scene), (scene, "Guide timing differs from the video schedule")
    if args.only:
        assert set(args.only) <= set(ids), "Unknown exercise"
        ids = args.only
    native = args.folder.resolve() == DESTINATION or any(args.folder.glob("*.mov"))
    if len(args.background) != 6 or not all(c in "0123456789ABCDEFabcdef" for c in args.background):
        parser.error("Expected a six-digit sRGB color")
    if args.background.upper() != STUDIO_COLOR and (not native or args.frames):
        parser.error("Check a custom background using transparent assets without the opaque --frames reference")
    if native:
        tool("composite")

    fingerprints = []
    seen = {}
    total = 0
    workers = max(1, min(args.jobs, len(ids)))
    with ThreadPoolExecutor(max_workers=workers) as pool:
        results = pool.map(lambda key: verify_exercise(args.folder, args.frames, poses, key, native, args.background), ids)
        for key, angle_signatures, size in results:
            for name, signature in angle_signatures:
                digest = signature.tobytes()
                if digest in seen:
                    raise AssertionError(f"Repeated shot in {name} and {seen[digest]}")
                seen[digest] = name
                fingerprints.append(name)
            total += size
            print("Verified", key, flush=True)
    print(f"Verified {len(ids)} exercises, {len(fingerprints)} unique angles, {total / 1024**2:.1f} MiB")


if __name__ == "__main__":
    main()
