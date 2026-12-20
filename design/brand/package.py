"""Build a portable Blue Steel kit without the early studies or development files."""
import json
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

here = Path(__file__).resolve().parent
repo = here.parents[1]
name = "Hearth-Fit-Blue-Steel"
archive = repo / "build" / (name + ".zip")
archive.parent.mkdir(exist_ok=True)
palette = json.loads((here / "palettes.json").read_text())["blue-steel"]
csv = "Role,Light,Dark\n" + "".join(
    f"{key},{color},{palette['dark'][key]}\n" for key, color in palette["light"].items()
)

with ZipFile(archive, "w", compression=ZIP_DEFLATED) as kit:
    kit.write(repo / "output/pdf" / (name + ".pdf"), f"{name}/Brand guide.pdf")
    kit.write(repo / "LICENSE", f"{name}/LICENSE")
    kit.writestr(f"{name}/Colors/palette.json", json.dumps(palette, indent=2) + "\n")
    kit.writestr(f"{name}/Colors/palette.csv", csv)
    for key, label in (("lockup", "Logo on light"), ("reverse", "Logo on dark"),
                       ("mark", "Mark"), ("wordmark", "Wordmark"), ("icon", "App icon")):
        for ext in ("svg", "png"):
            kit.write(here / "blue-steel" / f"{key}.{ext}", f"{name}/Logos/Hearth Fit - {label}.{ext}")
    for file in ("before-the-set.jpg", "strength-that-fits.png", "README.md"):
        kit.write(here / "art" / file, f"{name}/Campaign/{file}")
    for shot in sorted((here / "screens").glob("*.png")):
        kit.write(shot, f"{name}/Simulator examples/{shot.name}")

with ZipFile(archive) as kit:
    assert kit.testzip() is None
    print(f"Verified {len(kit.namelist())} files in {archive}")
