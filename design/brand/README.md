# Hearth Fit · Blue Steel

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="blue-steel/reverse.svg">
  <img src="blue-steel/lockup.svg" width="310" alt="Hearth Fit">
</picture>

**Strength that fits.** A private training log that plans around the equipment in front of you. The name is **Hearth Fit** in the app, on the Home Screen and in copy, matching [Hearth Mail](https://github.com/gu-xie/hearth-mail) and [Hearth Money](https://github.com/gu-xie/hearth-money). Use `HearthFit` for the Xcode project, Swift types and filenames where spaces get in the way.

[Brand reference](../../output/pdf/Hearth-Fit-Blue-Steel.pdf) · [Campaign cover](art/strength-that-fits.png) · [Offline guide](index.html) · [Palette values](palettes.json) · [Simulator screens](screens)

Open `index.html` from a local copy in Safari or Chrome. Switch between light and dark, inspect six screens, try the seven-set barbell example, select swatches to copy hex values, and download individual assets. The guide runs from disk. Its **Early concepts** section preserves two alternatives, Kiln and Chalk. Only Blue Steel ships in the app.

## The mark

A blue ribbon of light twists between the plates of a loaded bar. The ribbon links the three Hearth products. The paired plates make the strength focus legible even when there is no room for the name. The corners on the H and F repeat the cuts in the plates.

| Use | Editable vector | Ready to use |
| --- | --- | --- |
| iOS icon, square and opaque | [Icon](blue-steel/icon.svg) | [1024 × 1024 PNG](blue-steel/icon.png) |
| Mark and name on light | [Light logo](blue-steel/lockup.svg) | [Transparent PNG](blue-steel/lockup.png) |
| Mark and name on dark | [Dark logo](blue-steel/reverse.svg) | [Transparent PNG](blue-steel/reverse.png) |
| Monochrome symbol | [Mark](blue-steel/mark.svg) | [Transparent PNG](blue-steel/mark.png) |
| Outlined lettering | [Wordmark](blue-steel/wordmark.svg) | [Transparent PNG](blue-steel/wordmark.png) |

- Keep at least half the height of the flat mark clear around the whole logo. Use the full logo at 120 px wide or larger and the flat mark alone down to 20 px. These are design recommendations at display size.
- The black mark and wordmark support single-ink work. The SVGs use `currentColor` for tinting when embedded inline. The lettering is all paths and needs no font installation.
- Keep the icon’s dark field, blue light and plates together. Supply the complete square artwork to iOS and let the system apply the mask. See [Apple’s app icon guidance](https://developer.apple.com/design/human-interface-guidelines/app-icons/).
- Keep the plate geometry, ribbon and lettering in proportion. Reserve light effects for the icon. Use the simpler mark beside type.

## Color and hierarchy

Blue is the next action, green is a completed set. Blue, violet and amber distinguish the three training groups. Show the group name and count with the color. Pair every error or warning with a concrete correction.

| Role | Light | Dark |
| --- | --- | --- |
| Canvas | `#F0F4F8` | `#0B111B` |
| Surface | `#FFFFFF` | `#151E2C` |
| Raised control or selection | `#E4EDF7` | `#202D40` |
| Primary text | `#101925` | `#F4F8FF` |
| Secondary text | `#4E6073` | `#AAB9CD` |
| Decorative divider | `#D1DCE7` | `#304055` |
| Control edge | `#63768B` | `#758AA3` |
| Action and Push | `#0964BB` | `#69CEFF` |
| On action | `#FFFFFF` | `#071828` |
| Pull | `#6851B7` | `#BCA6FF` |
| Legs | `#9E511C` | `#FFB47E` |
| Complete | `#0A7156` | `#72DDB6` |
| Caution | `#87520B` | `#F6C567` |
| Error | `#AF2E42` | `#FF92A1` |

Measured in sRGB, the lowest contrast among tested text/background pairs is 4.87:1 in light mode and 6.54:1 in dark mode. The control edge reaches at least 3.95:1 and 3.92:1 respectively. These numbers cover the opaque palette combinations tested in [check.py](check.py). Review photographs, translucency and native materials independently.

## A compact training journal

The barbell in the logo carries through to the setup drawing, the weight change cue and the shape of each set. Use opposing cuts on the upper left and lower right corners. Separate entries with fine rules. Keep exercise names, units and the next action visible together.

- **Today** groups the three color plates by training day. Show only the days in the chosen method. The strip above the exercise list shows one mark per lift. Tap it to inspect the timing. Pin or rate exercises in place.
- **Set entry** draws weighted sets at relative heights in lifting order. Gray marks warm-ups, blue marks the current set and green checks mark completed sets. Load and reps remain visible as text. For bodyweight exercises use one notch per rep through 20 reps, then a continuous bar. The steel sleeve drawing shows relative load. Only the text specifies the mass change per side.
- **Week** uses the same cut corners for seven columns of working sets. Show the upcoming rotation separately from set totals by movement group. Tapping a day explains its counts.
- **Muscles** puts both views of the same figure together and lists the most recent work for each muscle. Show recent Sore and Fine responses next to the muscle name. Tap a muscle for the training history behind the estimate.
- **Journal** gives each session a visual record of the sets actually logged. Intervals between groups of bars indicate a change of exercise. **Use again** prepares a draft for the current equipment. A workout review pairs the training focus, effort and muscle feedback with any available Apple Health readings.

## Motion

The setup bar assembles once. The selector moves a cut-corner plate between days, and a short spring acknowledges a rating. As a set is logged, the current marker moves to the next set, the load changes on both sleeves and the progress strip fills. Keep all taps available throughout. Reduce Motion replaces the movement with a direct state change.

## Typography and controls

- Reserve the outlined lettering for the name. Use the system font with Dynamic Type in the app. At the default size use 22 pt page titles, 17 pt section headings, 15 pt semibold exercise names and 13 pt supporting text.
- Use tabular digits for weights, reps and clocks. The weight and rep controls use 22 pt semibold figures with smaller unit labels. Short monospaced indices align the list.
- Start with 18 pt side margins, 44 pt minimum touch targets and a 46 pt primary action. Anchor the summary and the action above the native tabs.
- Put the current lift and set diagram side by side at 720 pt of available width when the type fits. Collapse into reading order on narrow displays. At larger text sizes, show labeled rows for sets and days. Confirm a successful log with one brief haptic.

<p>
  <img src="screens/duo-open.png" width="60%" alt="Open iPhone Duo showing the push-up demo beside the current set">
  <img src="screens/duo-closed.png" width="29%" alt="The same workout continues in one column after closing the Duo">
</p>

*The iPhone Duo simulator keeps the same session and rest deadline when the display changes.*

## Copy and photography

Write like a training partner who remembers the last session. Be specific about equipment, weights and what happens when the lifter taps. Leave judgment out of recovery and missed sessions.

| Moment | Copy |
| --- | --- |
| Opening | “Where are you lifting?” |
| Explanation | “After 4 warm-ups, bench press builds from 175 to 185 lb.” |
| Loading cue | “Add 2.5 lb per side” |
| Empty history | “Your first page” |
| Privacy | “Saved on this iPhone. No account required.” |

Use close views of honest materials, cool directional light and a quiet left edge for lettering. Keep promotional photography outside the active workout. The [campaign still](art/before-the-set.jpg) is illustrative. Its [generation prompt and tool](art/README.md) are recorded with the original. The screenshots show illustrative training sessions in the iPhone 18 Pro and iPhone Duo simulators. They contain no personal workout data.

## Maintaining the kit

Edit the original SVGs and `palettes.json` here. Re-export changed artwork at the PNG sizes listed in [check.py](check.py). Use RGB for the icon and transparent RGBA for the flat artwork. The sync command updates the embedded palette and [Xcode asset catalog](../../HearthFit/Assets.xcassets), including the template vectors and app icon. Only the selected palette is copied to iOS.

```sh
python3 design/brand/check.py --sync
python3 design/brand/check.py
```

The second command is read-only. It checks the SVG structure, icon format, exported artwork sizes, captures, paired color contrast and agreement between the design files and the iPhone assets. Refresh the PDF and captures when their content changes.

To build a portable handoff, run `python3 design/brand/package.py`. It writes `build/Hearth-Fit-Blue-Steel.zip` with the PDF, production logos, light and dark color values in CSV and JSON, the campaign still, example simulator captures and the repository license. The archive leaves out the one-word study and both retired directions.
