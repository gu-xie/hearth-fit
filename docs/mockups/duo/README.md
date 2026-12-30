# Hearth Fit on an open Duo

Open [index.html](index.html) locally. The right rail switches destinations. Use Preview below the screen to jump to alternate fixtures. The mockups use synthetic records and do not write data, start workouts or request permissions.

- [Health](health.png) shows the five measures. Follow the ride to [compare recordings](originals.png) or use [Timeline](timeline.png) to review Tuesday’s overlap.
- Wednesday’s readiness estimate rounds 86.42 to 86. One 45-minute ride at effort 6 contributes 54, and 8,000 steps add 8. Tuesday’s pending pair does not affect Wednesday’s total.
- [Light day](light-day.png), [empty](empty.png), [six prior days](baseline.png), [read access](permission.png) and [offline](offline.png) are independent scenarios. Decision screens illustrate individual outcomes. Navigating elsewhere resets to the main fixture.

The canvas is 950 × 669 logical pixels. To check links, rail order, images and layout bounds and regenerate the 2× PNGs on macOS, run the following from the repository root with Chrome and Node available.

```sh
npm install --prefix .build/duo playwright@1.66.1
NODE_PATH="$PWD/.build/duo/node_modules" node docs/mockups/duo/render.cjs
```
