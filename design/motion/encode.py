"""Encode transparent poses as HEVC with alpha and matching PNG covers for iOS."""

import argparse
from pathlib import Path
import subprocess
import tempfile

from assets import DESTINATION, basename, default_cover
from native import FFMPEG, tool
from timeline import frame_rate, poses


def encode(source, dest, scene, encoder):
    count = len(poses(scene))
    for view in (0, 1):
        key = f"{scene}-{view}"
        frames = [source / f"{key}-{i:03d}.png" for i in range(count)]
        if sorted(source.glob(f"{key}-???.png")) != frames:
            raise ValueError(f"Missing or extra frames for {key}")
        output = dest / f"{basename(scene)}-{view}.mov"
        if output.exists() and output.stat().st_mtime > max(path.stat().st_mtime for path in [encoder, *frames]):
            continue
        with tempfile.TemporaryDirectory(dir=dest) as temp:
            movie = Path(temp) / output.name
            subprocess.run([encoder, source, key, movie, str(frame_rate(scene)), str(count)], check=True)
            movie.replace(output)
    cover = dest / f"{basename(scene)}.png"
    frame = source / f"{scene}-0-{default_cover(scene):03d}.png"
    if not cover.exists() or cover.stat().st_mtime < frame.stat().st_mtime:
        # Filter premultiplied color to avoid a dark line around the silhouette.
        filters = ("format=gbrap16le,premultiply=inplace=1,scale=360:300:flags=area,"
                   "unpremultiply=inplace=1,format=rgba")
        with tempfile.TemporaryDirectory(dir=dest) as temp:
            image = Path(temp) / cover.name
            subprocess.run([FFMPEG, "-nostdin", "-v", "error", "-filter_threads", "1",
                            "-i", frame, "-vf", filters, "-frames:v", "1", image], check=True)
            image.replace(cover)
    print("Encoded", scene, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Transparent poses from matte.py")
    parser.add_argument("dest", type=Path, nargs="?", default=DESTINATION)
    parser.add_argument("--only", nargs="+", help="Blender scene keys")
    args = parser.parse_args()
    keys = args.only or sorted(p.name.removesuffix("-0-000.png") for p in args.source.glob("*-0-000.png"))
    if not keys:
        parser.error(f"No input poses in {args.source}")
    args.dest.mkdir(exist_ok=True, parents=True)
    encoder = tool("encode-alpha")
    for scene in keys:
        encode(args.source, args.dest, scene, encoder)


if __name__ == "__main__":
    main()
