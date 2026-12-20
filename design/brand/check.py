"""Check the digital artwork and palettes with the Python standard library."""
import argparse
import json
from pathlib import Path
import re
from struct import unpack
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--sync", action="store_true", help="update the offline palette and Xcode asset catalog")
args = parser.parse_args()

source = (ROOT / "palettes.json").read_text().strip()
document = ROOT / "index.html"
html = document.read_text()
start = '<script type="application/json" id="palettes">'
before, rest = html.split(start)
embedded, after = rest.split("</script>", 1)
palettes = json.loads(source)


def luminance(color):
    assert re.fullmatch(r"#[0-9A-F]{6}", color), color
    channels = [v / 255 for v in bytes.fromhex(color[1:])]
    linear = [v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in channels]
    return sum(v * weight for v, weight in zip(linear, (0.2126, 0.7152, 0.0722)))


def contrast(one, two):
    dim, bright = sorted((luminance(one), luminance(two)))
    return (bright + 0.05) / (dim + 0.05)


text = "text secondary accent success caution danger push pull legs".split()
surfaces = ("canvas", "surface", "raised")
for name in ("blue-steel", "kiln", "chalk"):
    folder = ROOT / name
    for title in ("icon", "lockup", "reverse", "mark", "wordmark", "joined"):
        svg = ElementTree.parse(folder / (title + ".svg")).getroot()
        assert svg.get("viewBox") and svg.find("{*}title") is not None, (name, title)
        assert not any(element.tag.split("}")[-1] in ("text", "script", "image") for element in svg.iter())
        if title in ("lockup", "reverse"):
            mode = "light" if title == "lockup" else "dark"
            colors = palettes[name][mode]
            for element, role in (("symbol", "accent"), ("lettering", "text")):
                assert svg.find(f".//*[@id='{element}']").get("fill") == colors[role], (name, mode, element)
    png = (folder / "icon.png").read_bytes()
    assert png[:8] == b"\x89PNG\r\n\x1a\n" and unpack(">IIBB", png[16:26]) == (1024, 1024, 8, 2), name
    for mode in ("light", "dark"):
        colors = palettes[name][mode]
        for value in colors.values():
            luminance(value)
        pairs = [(fg, bg) for bg in surfaces for fg in text] + [("onAccent", "accent")]
        results = {(fg, bg): contrast(colors[fg], colors[bg]) for fg, bg in pairs}
        for pair, ratio in results.items():
            assert ratio >= 4.5, (name, mode, pair, ratio)
        boundary = min(contrast(colors["control"], colors[bg]) for bg in surfaces)
        assert boundary >= 3, (name, mode, "control", boundary)
        print(f"{name:11} {mode:5}   text {min(results.values()):.2f}   controls {boundary:.2f}   minimum ratios")
if args.sync:
    document.write_text(before + start + source + "</script>" + after)
else:
    assert json.loads(embedded) == palettes, "Run check.py --sync to refresh the offline sheet."

# Blue Steel is the adopted identity. The other two studies are review-only.
catalog = ROOT.parents[1] / "HearthFit/Assets.xcassets"
art = ROOT / "blue-steel"

for name, width, height in (("lockup", 2424, 468), ("reverse", 2424, 468),
                            ("mark", 1024, 1024), ("wordmark", 1914, 336)):
    png = (art / f"{name}.png").read_bytes()
    assert png[:8] == b"\x89PNG\r\n\x1a\n" and unpack(">IIBB", png[16:26]) == (width, height, 8, 6), name

header = b"\x89PNG\r\n\x1a\n"
for mode in ("light", "dark"):
    for screen in ("setup", "plan", "sets", "week", "muscles", "journal"):
        capture = ROOT / "screens" / f"{mode}-{screen}.png"
        data = capture.read_bytes()
        assert data[:8] == header and unpack(">II", data[16:24]) == (1206, 2622), capture

# XCUITest may record orientation as metadata on the open screen.
for posture, dimensions in (("closed", [1398, 2034]), ("open", [2006, 2852])):
    capture = ROOT / "screens" / f"duo-{posture}.png"
    data = capture.read_bytes()
    assert data[:8] == header and sorted(unpack(">II", data[16:24])) == dimensions, capture

cover = (ROOT / "art/strength-that-fits.png").read_bytes()
assert unpack(">II", cover[16:24]) == (1280, 640)


def sync(path, expected):
    if args.sync:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(expected)
    else:
        assert path.is_file() and path.read_bytes() == expected, f"Regenerate {path.name} with check.py --sync"


def contents(folder, **definition):
    definition["info"] = {"author": "xcode", "version": 1}
    sync(folder / "Contents.json", (json.dumps(definition, indent=2) + "\n").encode())


contents(catalog)
icon = catalog / "AppIcon.appiconset"
sync(icon / "BlueSteel.png", (art / "icon.png").read_bytes())
contents(icon, images=[{"filename": "BlueSteel.png", "idiom": "universal", "platform": "ios", "size": "1024x1024"}])
for file, asset in (("mark", "HearthMark"), ("wordmark", "HearthWordmark")):
    vector = (art / f"{file}.svg").read_text().replace("currentColor", "#000000")
    image = catalog / f"{asset}.imageset"
    sync(image / f"{asset}.svg", vector.encode())
    contents(image, images=[{"filename": f"{asset}.svg", "idiom": "universal"}],
             properties={"preserves-vector-representation": True, "template-rendering-intent": "template"})


for role in palettes["blue-steel"]["light"]:
    records = []
    for mode in ("light", "dark"):
        value = palettes["blue-steel"][mode][role][1:]
        components = {key: "0x" + value[i:i+2] for key, i in (("red", 0), ("green", 2), ("blue", 4))}
        components["alpha"] = "1.000"
        record = {"color": {"color-space": "srgb", "components": components}, "idiom": "universal"}
        if mode == "dark":
            record["appearances"] = [{"appearance": "luminosity", "value": "dark"}]
        records.append(record)
    name = "Hearth" + role[0].upper() + role[1:]
    contents(catalog / f"{name}.colorset", colors=records)
