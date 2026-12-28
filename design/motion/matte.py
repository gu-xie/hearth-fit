"""Recover straight RGBA frames from the opaque Blender studio renders.

Run with the studio Python environment, Clang and libpng (libpng-config or
pkg-config). Use a fresh output directory after changing geometry or lighting.
"""

import argparse
import ctypes as C
import os
from pathlib import Path
import shlex
import shutil
import struct
import subprocess
import tempfile

import numpy as np

import studio
from assets import POSE_IDS, STUDIO_COLOR
from continuity import camera
from timeline import poses

WIDTH, HEIGHT = 960, 800
FLOOR_Z = -0.003  # studio.scene_setup's shadow catcher
BACKGROUND = bytes.fromhex(STUDIO_COLOR)
RGBA_HEADER = b"\x89PNG\r\n\x1a\n" + struct.pack(">I4sIIBB", 13, b"IHDR", WIDTH, HEIGHT, 8, 6)


def compile_helper():
    source = Path(__file__).resolve().with_name("silhouette.c")
    build = source.parents[2] / "build" / "motion-tools"
    library = build / "silhouette.so"
    if not library.exists() or library.stat().st_mtime_ns < source.stat().st_mtime_ns:
        build.mkdir(parents=True, exist_ok=True)
        config = (["libpng-config", "--cflags", "--ldflags"] if shutil.which("libpng-config")
                  else ["pkg-config", "--cflags", "--libs", "libpng"])
        flags = shlex.split(subprocess.check_output(config, text=True))
        with tempfile.TemporaryDirectory(dir=build) as tmp:
            output = Path(tmp) / library.name
            subprocess.run(["clang", "-shared", "-fPIC", "-O3", "-ffast-math",
                            source, "-o", output, *flags, "-lm"], check=True)
            output.replace(library)
    make_frame = C.CDLL(str(library)).make_frame
    make_frame.argtypes = [C.c_char_p, C.c_char_p, C.c_int, C.c_int,
                           C.c_void_p, C.c_void_p, C.c_int, C.c_char_p]
    make_frame.restype = C.c_char_p
    return make_frame


def complete(path):
    # Never silently accept an opaque or interrupted file from a previous run.
    try:
        with path.open("rb") as image:
            if image.read(len(RGBA_HEADER)) == RGBA_HEADER:
                image.seek(-12, os.SEEK_END)
                if image.read() == b"\0\0\0\0IEND\xaeB\x60\x82":
                    return True
    except FileNotFoundError:
        return False
    raise ValueError(f"Expected a complete RGBA PNG at {path}. Refusing to overwrite it.")


def convert(key, source, dest, pending, make_frame):
    sequence = poses(key)
    cameras = {}
    written = 0
    for i, pose in enumerate(sequence):
        views = {a: dest / f"{key}-{a}-{i:03}.png" for a in (0, 1)}
        views = {a: path for a, path in views.items() if not complete(path)}
        if not views:
            continue
        # Set up the same two orthographic cameras as the motion guides. Each
        # setup resets the scene, so finish both before posing the shared rig.
        if not cameras:
            cameras = {a: camera(key, a) for a in (0, 1)}
        studio.actor(key, *pose)
        vertices = np.concatenate(studio.mesh.verts)
        faces = studio.mesh.obj.data.loop_triangles
        triangles = np.empty((len(faces), 3), dtype=np.int32)
        faces.foreach_get("vertices", triangles.ravel())
        points = np.empty(vertices.shape, dtype=np.float64)
        points[:, 2] = vertices[:, 2] - FLOOR_Z
        for angle, path in views.items():
            axes, bias = cameras[angle]
            points[:, :2] = (vertices @ axes + bias) * (WIDTH, HEIGHT)
            src, tmp = source / path.name, pending / path.name
            if not src.is_file():
                raise FileNotFoundError(src)
            error = make_frame(os.fsencode(src), os.fsencode(tmp), WIDTH, HEIGHT,
                               points.ctypes.data, triangles.ctypes.data, len(faces), BACKGROUND)
            if error:
                raise ValueError(f"{src} → {path}: {error.decode()}")
            try:
                # Publish atomically without replacing a concurrent worker's output.
                os.link(tmp, path)
                written += 1
            except FileExistsError:
                if not complete(path):
                    raise
            tmp.unlink()
    print(f"{key}: {written} written, {2*len(sequence) - written} existing", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("dest", type=Path)
    parser.add_argument("--only", nargs="+", help="Scene keys or unambiguous exercise IDs. "
                        "Use squat for goblet squats and bodySquat for bodyweight squats.")
    args = parser.parse_args()
    if not args.source.is_dir() or args.source.resolve() == args.dest.resolve():
        parser.error("Provide an existing source and a separate output directory")
    scenes = [*studio.BASE_MUSCLES, *studio.extensions()]
    aliases = {value: key for key, value in POSE_IDS.items() if value not in scenes}
    keys = dict.fromkeys(aliases.get(name, name) for name in args.only or scenes)
    for key in keys:
        if key not in scenes:
            parser.error(f"Unknown scene {key}")
    make_frame = compile_helper()
    args.dest.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".matte-", dir=args.dest) as pending:
        for key in keys:
            convert(key, args.source, args.dest, Path(pending), make_frame)


if __name__ == "__main__":
    main()
