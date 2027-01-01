#!/usr/bin/env python3
"""Verify cold-launch PNG frames open in Light mode with no dark flash (#86).

Supports two input modes so QA never feeds video files to an LLM:
  1. Launch screenshot burst directory:
       ./scripts/qa/verify-launch-no-dark-flash.py --frames-dir /path/to/burst
  2. First second of a launch screen recording extracted to PNG frames via ffmpeg:
       ./scripts/qa/verify-launch-no-dark-flash.py \
         --video /path/to/launch.mp4 \
         --extract-dir /path/to/launch-frames \
         --duration 1.0 --fps 15

Inspect only the extracted PNG frames (never pass .mp4/.mov files to a model).
"""

from __future__ import annotations

import argparse
import json
import shutil
import struct
import subprocess
import sys
import zlib
from pathlib import Path
from typing import Any

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
DEFAULT_MIN_LUMINANCE = 140.0
DEFAULT_MAX_DARK_RATIO = 0.45
DEFAULT_DARK_PIXEL_THRESHOLD = 64.0
DEFAULT_CROP_TOP_FRAC = 0.06


def _paeth_predictor(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa = abs(p - a)
    pb = abs(p - b)
    pc = abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    if pb <= pc:
        return b
    return c


def _unfilter_scanlines(
    raw: bytes, width: int, height: int, bpp: int
) -> bytearray:
    stride = width * bpp
    expected = height * (1 + stride)
    if len(raw) < expected:
        raise ValueError(f"Truncated PNG image data: got {len(raw)}, need {expected}")
    out = bytearray(height * stride)
    pos = 0
    for y in range(height):
        ftype = raw[pos]
        pos += 1
        row_start = y * stride
        prev_start = (y - 1) * stride
        for x in range(stride):
            byte = raw[pos + x]
            left = out[row_start + x - bpp] if x >= bpp else 0
            up = out[prev_start + x] if y > 0 else 0
            up_left = out[prev_start + x - bpp] if (y > 0 and x >= bpp) else 0
            if ftype == 0:
                val = byte
            elif ftype == 1:
                val = (byte + left) & 0xFF
            elif ftype == 2:
                val = (byte + up) & 0xFF
            elif ftype == 3:
                val = (byte + ((left + up) >> 1)) & 0xFF
            elif ftype == 4:
                val = (byte + _paeth_predictor(left, up, up_left)) & 0xFF
            else:
                raise ValueError(f"Unsupported PNG filter type: {ftype}")
            out[row_start + x] = val
        pos += stride
    return out


def _decode_png_rgb_pure(path: Path) -> tuple[int, int, bytes]:
    data = path.read_bytes()
    if len(data) < 33 or data[:8] != PNG_SIGNATURE:
        raise ValueError(f"Not a valid PNG file: {path}")

    width = height = bit_depth = color_type = interlace = 0
    palette: bytes | None = None
    idat_chunks: list[bytes] = []

    offset = 8
    while offset + 8 <= len(data):
        length, ctype = struct.unpack(">I4s", data[offset : offset + 8])
        offset += 8
        chunk = data[offset : offset + length]
        offset += length + 4  # skip CRC
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, comp, flt, interlace = struct.unpack(
                ">IIBBBBB", chunk
            )
            if comp != 0 or flt != 0:
                raise ValueError(f"Unsupported PNG compression/filter in {path}")
        elif ctype == b"PLTE":
            palette = chunk
        elif ctype == b"IDAT":
            idat_chunks.append(chunk)
        elif ctype == b"IEND":
            break

    if width <= 0 or height <= 0:
        raise ValueError(f"Missing or invalid IHDR in {path}")
    if bit_depth != 8 or interlace != 0:
        raise ValueError(
            f"Unsupported PNG format (bit_depth={bit_depth}, interlace={interlace})"
        )

    bpp_map = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}
    if color_type not in bpp_map:
        raise ValueError(f"Unsupported PNG color_type={color_type}")
    bpp = bpp_map[color_type]

    raw = zlib.decompress(b"".join(idat_chunks))
    pixels = _unfilter_scanlines(raw, width, height, bpp)

    if color_type == 2:
        return width, height, bytes(pixels)

    rgb = bytearray(width * height * 3)
    if color_type == 6:
        # RGBA -> RGB (strip alpha; screenshots are opaque)
        rgb[0::3] = pixels[0::4]
        rgb[1::3] = pixels[1::4]
        rgb[2::3] = pixels[2::4]
    elif color_type == 0:
        rgb[0::3] = pixels
        rgb[1::3] = pixels
        rgb[2::3] = pixels
    elif color_type == 4:
        gray = pixels[0::2]
        rgb[0::3] = gray
        rgb[1::3] = gray
        rgb[2::3] = gray
    elif color_type == 3:
        if palette is None:
            raise ValueError(f"Indexed PNG missing PLTE chunk: {path}")
        dst = 0
        for idx in pixels:
            p = idx * 3
            rgb[dst] = palette[p]
            rgb[dst + 1] = palette[p + 1]
            rgb[dst + 2] = palette[p + 2]
            dst += 3
    return width, height, bytes(rgb)


def _decode_png_rgb_ffmpeg(path: Path) -> tuple[int, int, bytes]:
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg not found for fallback PNG decoding")
    # Downsample to max 256px wide for fast luminance inspection.
    cmd = [
        ffmpeg,
        "-v",
        "error",
        "-i",
        str(path),
        "-vf",
        "scale=256:-1:flags=area",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgb24",
        "-",
    ]
    raw = subprocess.check_output(cmd)
    width = 256
    height = max(1, len(raw) // (width * 3))
    return width, height, raw[: width * height * 3]


def analyze_png_frame(
    path: Path,
    *,
    min_luminance: float = DEFAULT_MIN_LUMINANCE,
    max_dark_ratio: float = DEFAULT_MAX_DARK_RATIO,
    dark_pixel_threshold: float = DEFAULT_DARK_PIXEL_THRESHOLD,
    crop_top_frac: float = DEFAULT_CROP_TOP_FRAC,
) -> dict[str, Any]:
    """Compute mean sRGB luminance and dark-pixel ratio for a single PNG frame."""
    if path.stat().st_size > 65_536 and shutil.which("ffmpeg"):
        width, height, rgb = _decode_png_rgb_ffmpeg(path)
    else:
        try:
            width, height, rgb = _decode_png_rgb_pure(path)
        except ValueError:
            width, height, rgb = _decode_png_rgb_ffmpeg(path)

    start_row = min(height - 1, max(0, int(height * crop_top_frac)))
    # Sample every Nth pixel on large frames so 4K/Retina PNGs finish in milliseconds.
    row_step = max(1, (height - start_row) // 160)
    col_step = max(1, width // 160)

    total_luma = 0.0
    dark_count = 0
    sampled = 0
    row_stride = width * 3

    for y in range(start_row, height, row_step):
        base = y * row_stride
        for x in range(0, width, col_step):
            idx = base + x * 3
            r = rgb[idx]
            g = rgb[idx + 1]
            b = rgb[idx + 2]
            luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
            total_luma += luma
            if luma < dark_pixel_threshold:
                dark_count += 1
            sampled += 1

    mean_luma = total_luma / max(1, sampled)
    dark_ratio = dark_count / max(1, sampled)
    is_dark_flash = (mean_luma < min_luminance) or (dark_ratio > max_dark_ratio)

    return {
        "frame": path.name,
        "path": str(path),
        "width": width,
        "height": height,
        "mean_luminance": round(mean_luma, 2),
        "dark_pixel_ratio": round(dark_ratio, 4),
        "dark_flash": is_dark_flash,
        "status": "FAIL" if is_dark_flash else "PASS",
    }


def extract_launch_frames_from_video(
    video_path: Path,
    extract_dir: Path,
    *,
    duration_seconds: float = 1.0,
    fps: float = 15.0,
) -> list[Path]:
    """Extract PNG frames from the opening window of a recording via ffmpeg."""
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is required to extract PNG frames from a video")
    if not video_path.is_file():
        raise FileNotFoundError(f"Video file not found: {video_path}")
    extract_dir.mkdir(parents=True, exist_ok=True)
    for stale in extract_dir.glob("frame_*.png"):
        stale.unlink()

    out_pattern = str(extract_dir / "frame_%03d.png")
    cmd = [
        ffmpeg,
        "-v",
        "error",
        "-y",
        "-i",
        str(video_path),
        "-t",
        f"{duration_seconds:.3f}",
        "-vf",
        f"fps={fps:g}",
        out_pattern,
    ]
    subprocess.run(cmd, check=True)
    return sorted(extract_dir.glob("frame_*.png"))


def analyze_launch_burst(
    frame_paths: list[Path],
    *,
    platform: str = "unknown",
    min_luminance: float = DEFAULT_MIN_LUMINANCE,
    max_dark_ratio: float = DEFAULT_MAX_DARK_RATIO,
    dark_pixel_threshold: float = DEFAULT_DARK_PIXEL_THRESHOLD,
    crop_top_frac: float = DEFAULT_CROP_TOP_FRAC,
) -> dict[str, Any]:
    if not frame_paths:
        raise ValueError("No PNG frames provided to analyze")

    frames = [
        analyze_png_frame(
            p,
            min_luminance=min_luminance,
            max_dark_ratio=max_dark_ratio,
            dark_pixel_threshold=dark_pixel_threshold,
            crop_top_frac=crop_top_frac,
        )
        for p in frame_paths
    ]
    dark_frames = [f for f in frames if f["dark_flash"]]
    worst = min(frames, key=lambda f: f["mean_luminance"])
    return {
        "check_id": "rc-perm-86-light-no-dark-flash",
        "platform": platform,
        "passed": len(dark_frames) == 0,
        "frame_count": len(frames),
        "dark_flash_count": len(dark_frames),
        "thresholds": {
            "min_luminance": min_luminance,
            "max_dark_ratio": max_dark_ratio,
            "dark_pixel_threshold": dark_pixel_threshold,
            "crop_top_frac": crop_top_frac,
        },
        "worst_frame": worst,
        "dark_flash_frames": [f["frame"] for f in dark_frames],
        "frames": frames,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Check opening launch PNG frames (burst or first 1s extracted from video) "
            "for dark flashes in OS Light mode (#86)."
        )
    )
    parser.add_argument(
        "--platform",
        default="unknown",
        help="Platform label (e.g. 'iPhone 18 Pro', 'iPhone Duo', 'Android', 'Mac vault', 'Web')",
    )
    parser.add_argument(
        "--frames-dir",
        type=Path,
        help="Directory containing launch screenshot burst PNGs",
    )
    parser.add_argument(
        "--frames",
        type=Path,
        nargs="+",
        help="Explicit list of launch PNG frame paths in chronological order",
    )
    parser.add_argument(
        "--video",
        type=Path,
        help="Launch recording (.mp4/.mov) to extract PNG frames from via ffmpeg",
    )
    parser.add_argument(
        "--extract-dir",
        type=Path,
        help="Directory where extracted PNG frames are written when --video is used",
    )
    parser.add_argument(
        "--duration",
        type=float,
        default=1.0,
        help="Opening seconds to extract when --video is used (default: 1.0)",
    )
    parser.add_argument(
        "--fps",
        type=float,
        default=15.0,
        help="Frames per second to extract when --video is used (default: 15)",
    )
    parser.add_argument(
        "--min-luminance",
        type=float,
        default=DEFAULT_MIN_LUMINANCE,
        help=f"Minimum mean frame luminance (0-255) for Light mode (default: {DEFAULT_MIN_LUMINANCE})",
    )
    parser.add_argument(
        "--max-dark-ratio",
        type=float,
        default=DEFAULT_MAX_DARK_RATIO,
        help=f"Maximum fraction of dark pixels allowed per frame (default: {DEFAULT_MAX_DARK_RATIO})",
    )
    parser.add_argument(
        "--crop-top-frac",
        type=float,
        default=DEFAULT_CROP_TOP_FRAC,
        help=f"Fraction of top screen height ignored (status bar/bezel; default: {DEFAULT_CROP_TOP_FRAC})",
    )
    parser.add_argument(
        "--json-out",
        type=Path,
        help="Optional path to write the JSON report",
    )
    args = parser.parse_args(argv)

    frame_paths: list[Path] = []
    if args.video is not None:
        if args.extract_dir is None:
            parser.error("--extract-dir is required when --video is specified")
        frame_paths = extract_launch_frames_from_video(
            args.video.expanduser().resolve(),
            args.extract_dir.expanduser().resolve(),
            duration_seconds=args.duration,
            fps=args.fps,
        )
    elif args.frames_dir is not None:
        frame_paths = sorted(args.frames_dir.expanduser().resolve().glob("*.png"))
    elif args.frames:
        frame_paths = [p.expanduser().resolve() for p in args.frames]
    else:
        parser.error("Provide one of --frames-dir, --frames, or --video + --extract-dir")

    if not frame_paths:
        print("ERROR: No PNG frames found to inspect.", file=sys.stderr)
        return 2

    result = analyze_launch_burst(
        frame_paths,
        platform=args.platform,
        min_luminance=args.min_luminance,
        max_dark_ratio=args.max_dark_ratio,
        crop_top_frac=args.crop_top_frac,
    )
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    print(payload)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
