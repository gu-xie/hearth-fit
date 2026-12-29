"""Build an offline review of the native app's clips and movement cues."""

import argparse
import base64
import html
import json
import re
import subprocess
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from assets import STUDIO_COLOR
from native import web_movie

base = Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument(
    "--inline", action="store_true", help="Use the host theme, with absolute paths for local images"
)
parser.add_argument("--library", action="store_true", help="Show the entire searchable exercise catalog")
parser.add_argument("--exercises", nargs="+", help="Review a selection of exercise IDs")
args = parser.parse_args()
root = base.parents[1]
assets = root / "HearthFit/Motion"
core = root / "HearthFit/Core"
# Export the same titles, ordering and equipment labels as the iOS menu.
code = (
    (core / "Equipment.swift").read_text()
    + "\n"
    + (core / "Exercises.swift").read_text()
    + """
let lifts = Exercise.allCases.map { lift in
    ["id":lift.rawValue, "name":lift.title, "muscle":lift.muscle.rawValue,
     "group": lift.muscle.group.rawValue, "equipment":lift.equipmentLabel,
     "gear": lift.gear.map { $0.label }.sorted().joined(separator:"|")]
}
print(String(decoding: try JSONEncoder().encode(lifts), as: UTF8.self))
"""
)
entries = json.loads(subprocess.check_output(["swift", "-"], input=code.encode()))
library = args.library or bool(args.exercises)
guides = {row["id"]: row for row in json.loads((assets / "ExerciseGuides.json").read_text())}
exercises = {row["id"]: row for row in entries}
selected = args.exercises or (
    list(exercises) if library else ["benchPress", "dumbbellRow", "gobletSquat", "shoulderPress", "curl"]
)
lifts = [dict(guides[key], **exercises[key]) for key in selected]
brand = root / "design/brand/blue-steel"


def symbol(file):
    src = (brand / file).read_text().strip()
    src = re.sub(r' (width|height)="[0-9]+"', "", src)
    return src


def packed(p, mime):
    return "data:" + mime + ";base64," + base64.b64encode(p.read_bytes()).decode("ascii")


def img(p):
    if args.inline:
        return str(p.absolute())
    return packed(p, "image/png")


gallery = []
movies = []
posters = []


def portable_angles(entry):
    # Ordinary H.264 keeps the review usable in browsers that discard HEVC alpha.
    fps = entry.get("timing", {}).get("fps", 30)
    return [web_movie(assets / f"demo-{entry['id']}-{i}.mov", fps) for i in (0, 1)]


with ThreadPoolExecutor(max_workers=3) as pool:
    exports = list(pool.map(portable_angles, lifts))
for i, entry in enumerate(lifts):
    stem = "demo-" + entry["id"]
    still = assets / (stem + ".png")
    posters.append(img(still))
    movies.append([packed(f, "video/mp4") for f in exports[i]])
    main = html.escape(entry["name"])
    description = "3 work sets" if i == 0 else "3 × 10"
    rest = "2:30" if i == 0 else "1:30"
    caption = f"{entry['muscle']} · {entry['equipment']}" if library else f"{description} · {rest} rest"
    caption = html.escape(caption)
    gallery.append(
        f'<li><button data-index="{i}" aria-label="Preview {main}, {caption}"><img alt="" src="{posters[-1]}"><span class="label"><strong>{main}</strong><small>{caption}</small></span><span class="state" aria-hidden="true"><i></i><i></i><i></i><svg class="icon"><use href="#i-chevron"/></svg></span></button></li>'
    )
doc = (base / "player.template.html").read_text()
doc = (
    doc.replace("__STUDIO_COLOR__", STUDIO_COLOR)
    .replace("__POSTER__", posters[0])
    .replace("__ROWS__", "".join(gallery))
    .replace("__BRAND__", symbol("mark.svg") + symbol("wordmark.svg"))
    .replace("__DATA__", json.dumps(lifts, ensure_ascii=False, separators=(",", ":")))
    .replace("__JS__", (base / "player.js").read_text())
)
doc = doc.replace("__CLIPS__", json.dumps(movies, separators=(",", ":")))
doc = doc.replace("__COUNT__", f"{len(lifts):02}")
if library:
    nav = """<div class="tools">
<input type="search" id="findLift" placeholder="Exercise, muscle or equipment" aria-label="Search exercises">
<div class="families" role="group" aria-label="Exercise group">"""
    groups = ["All"] + [
        key for key in ("Push", "Pull", "Legs", "Core") if any(row["group"] == key for row in lifts)
    ]
    nav += "".join(
        f'<button type="button" data-group="{group}" aria-pressed="{str(group == "All").lower()}">{group}</button>'
        for group in groups
    )
    nav += '</div></div><p id="noMatches" role="status" hidden>No exercises match. Try a different name or group.</p>'
    doc = doc.replace("Full body", "Exercise library")
    doc = doc.replace("30 min · 5 lifts · 15 work sets", f'<b id="matches">{len(lifts)}</b> exercises')
    doc = doc.replace('<ol id="routine"', nav + '<ol id="routine"')
    doc = doc.replace(
        "One rep per lift. Change the angle, follow the weight path, or repeat a lift at half speed.",
        "Choose a lift to repeat it. Turn off repeat to play through the list.",
    )
    doc = doc.replace('<main id="guide">', '<main class="library" id="guide">')

if not args.inline:
    style = """<style>
    :root{color-scheme:light dark;--background:#080F19;--foreground:#F4F8FF;--muted-foreground:#AAB9CD;--secondary:#152031;--border:#2B394B;--ring:#69CEFF;--radius:15px;--font-mono:ui-monospace,SFMono-Regular,Menlo,monospace;background:var(--background);color:var(--foreground);font:16px -apple-system,BlinkMacSystemFont,system-ui,sans-serif}
    @media(prefers-color-scheme:light){:root{--background:#F0F4F8;--foreground:#101925;--muted-foreground:#4E6073;--secondary:#E4EDF7;--border:#D1DCE7;--ring:#0964BB}}
    body{max-width:998px;margin:auto;padding:clamp(24px,6vw,64px) clamp(16px,3.7vw,44px)}
    .viewer{box-shadow:0 0 0 1px var(--border),0 20px 50px #0003}
    @media(min-width:920px){.routine button{min-height:84px;grid-template-columns:68px 1fr 16px;gap:14px}.routine img{width:68px}.routine strong{font-size:16px}.routine small{font-size:13px}.intro{padding-block:28px 20px}.intro h1{font-size:30px}.helper{font-size:14px}.head{padding-inline:22px}.buttons{padding-inline:19px}}
    @media(max-width:620px){body{max-width:455px;padding:14px 13px 30px}}
    </style>"""
    doc = doc.replace("</head>", style + "</head>")
args.output.parent.mkdir(exist_ok=True, parents=True)
args.output.write_text(doc)
print(args.output, round(args.output.stat().st_size / 1024 / 1024, 2), "MiB")
