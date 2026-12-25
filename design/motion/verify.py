"""Decode every bundled demo and validate its timing, mirroring, coverage and motion."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
import subprocess
from pathlib import Path

import numpy as np

from assets import DESTINATION, POSE_IDS

FFMPEG = os.environ.get("FF", "ffmpeg")
SAMPLES = [0] * 5 + list(range(55)) + [54] * 5 + list(reversed(range(55)))


def decode(path, threads="1"):
    cmd = [
        FFMPEG,
        "-hide_banner",
        "-xerror",
        "-nostdin",
        "-threads",
        threads,
        "-i",
        str(path),
        "-vf",
        "scale=180:150:flags=area,format=gray",
        "-fps_mode",
        "passthrough",
        "-f",
        "rawvideo",
        "-",
    ]
    result = subprocess.run(cmd, capture_output=True, check=True)
    images = np.frombuffer(result.stdout, np.uint8).reshape((-1, 150, 180))
    return images, result.stderr.decode()


def validate_movie(file, source):
    frames, info = decode(file)
    assert "Duration: 00:00:04.00" in info and "30 fps" in info, file
    assert "960x800" in info and "Video: h264" in info, file
    assert len(frames) == 120 and "Audio:" not in info, file
    assert frames.std(axis=(1, 2)).min() > 9, f"Blank frame in {file}"
    motion = frames[5:60].astype(np.float32)
    # Even a short scapular movement must visibly change part of the image.
    assert np.count_nonzero(np.ptp(motion, axis=0) > 24) >= 30, f"No movement in {file}"
    diff = np.abs(motion - frames[65:][::-1])
    assert diff.mean() < 2.3, f"Return phase diverged in {file}"
    assert diff[0].mean() < 2.3, f"Loop seam in {file}"
    if source:
        # Compare the encoded poses to the actual projected frames, including the two holds.
        images, _ = decode(source)
        assert len(images) == 55, source
        reference = images[SAMPLES].astype(np.float32)
        error = (frames - reference) ** 2
        assert error.mean(axis=(1, 2)).max() < 36, f"Frame order or footage mismatch in {file}"
    return frames[30]


def verify_exercise(folder, frames_dir, poses, key):
    jpg = folder / f"demo-{key}.jpg"
    cover, _ = decode(jpg)
    assert len(cover) == 1 and cover.std() > 9, jpg
    size = jpg.stat().st_size
    angle_signatures = []
    for view in (0, 1):
        movie = folder / f"demo-{key}-{view}.mp4"
        source = frames_dir / f"{poses.get(key, key)}-{view}-%03d.png" if frames_dir else None
        signature = validate_movie(movie, source)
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
    parser.add_argument("--jobs", type=int, default=min(8, os.cpu_count() or 4), help="Parallel ffmpeg workers")
    args = parser.parse_args()
    poses = {v: k for k, v in POSE_IDS.items()}
    manifest = json.loads((args.folder / "ExerciseGuides.json").read_text())
    ids = [item["id"] for item in manifest]
    assert len(ids) == len(set(ids)), "Duplicate exercise"
    if args.only:
        assert set(args.only) <= set(ids), "Unknown exercise"
        ids = args.only

    fingerprints = []
    seen = {}
    total = 0
    workers = max(1, min(args.jobs, len(ids)))
    with ThreadPoolExecutor(max_workers=workers) as pool:
        results = pool.map(lambda key: verify_exercise(args.folder, args.frames, poses, key), ids)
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
