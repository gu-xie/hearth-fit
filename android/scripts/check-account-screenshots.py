#!/usr/bin/env python3
"""Check release captures from a fresh, offline Android install with capture blocking off."""

import argparse
from pathlib import Path

from PIL import Image


def check_capture(path: Path) -> bytes:
    with Image.open(path) as image:
        width, height = image.size
        if min(width, height) < 200:
            raise ValueError(f"{path.name} is too small to verify")
        # Ignore status/navigation bars, display cutouts and edge gestures. Require
        # visible UI contrast inside the app, including on a nearly black theme.
        content = image.crop((width // 10, height // 6, width * 9 // 10, height * 5 // 6))
        histogram = content.convert("L").histogram()
        pixels = sum(histogram)
        if sum(histogram[70:]) < pixels * 0.002 or max(histogram) > pixels * 0.995:
            raise ValueError(f"{path.name} has a black or blank app area")
        return content.tobytes()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--account", type=Path, required=True)
    parser.add_argument("--today", type=Path, required=True)
    args = parser.parse_args()
    if check_capture(args.account) == check_capture(args.today):
        raise ValueError("Account and Today must be separate captures")
    print("PASS: Android release Account and Today have visible app content")


if __name__ == "__main__":
    main()
