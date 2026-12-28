"""Host tools for native alpha video, verification and portable browser exports."""

import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from assets import DESTINATION, STUDIO_COLOR

TOOLS = DESTINATION.parents[1] / "build" / "motion-tools"
FFMPEG = os.environ.get("FF", "ffmpeg")


def tool(name):
    source = Path(__file__).with_name(name + ".swift")
    target = TOOLS / name
    if not target.is_file() or target.stat().st_mtime < source.stat().st_mtime:
        TOOLS.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=TOOLS) as temp:
            build = Path(temp) / name
            subprocess.run(["xcrun", "swiftc", "-O", "-parse-as-library", source, "-o", build], check=True)
            build.replace(target)
    return target


def composite(path, fps, filters, *, color=STUDIO_COLOR, capture=False):
    """Stream composited BGRA to FFmpeg for verification or a browser export."""
    size = "360x300" if path.suffix == ".png" else "960x800"
    with subprocess.Popen([tool("composite"), path, color, str(fps)], stdout=subprocess.PIPE) as decoder:
        try:
            result = subprocess.run(
                [FFMPEG, "-nostdin", "-hide_banner", "-v", "error", "-xerror", "-filter_threads", "1",
                 "-f", "rawvideo", "-pixel_format", "bgra", "-video_size", size, "-framerate", str(fps),
                 "-i", "pipe:0", *filters],
                stdin=decoder.stdout, capture_output=capture, check=True,
            )
        finally:
            decoder.stdout.close()
        if decoder.wait() != 0:
            raise ValueError(f"Could not read the alpha channel of {path}")
        return result


def web_movie(source, fps, folder=None):
    """Keep portable H.264 outside the iOS target. Reuse matching exports on any host."""
    if folder is None:
        folder = TOOLS.parent / "motion-web"
    folder.mkdir(exist_ok=True, parents=True)
    movie = folder / source.with_suffix(".mp4").name
    digest = hashlib.sha256(source.read_bytes()).hexdigest()
    stamp = f"Hearth Fit {STUDIO_COLOR} {digest}"
    if movie.is_file() and stamp.encode() in movie.read_bytes():
        return movie
    with tempfile.TemporaryDirectory(dir=folder) as temp:
        output = Path(temp) / movie.name
        composite(source, fps, [
            "-vf", "scale=iw:ih:out_color_matrix=bt709,format=yuv420p", "-an", "-c:v", "libx264",
            "-crf", "20", "-threads", "3", "-g", str(fps), "-sc_threshold", "0", "-colorspace", "bt709",
            "-color_trc", "bt709", "-color_primaries", "bt709", "-movflags", "+faststart",
            "-metadata", f"comment={stamp}", output,
        ])
        output.replace(movie)
    return movie
