# Imported cardio report checks

Run the Swift and Kotlin core tests for the native data adapters and local decisions. The renderer tests run against the bundled document using a local Chromium binary. No server or network connection is needed during the tests.

Both native suites compare the report payload with `WeekActivitySummary.suggestion` for the same history and readings. The renderer checks all eight Week activities under different strain values. An absent suggestion displays “No suggestion yet” directly under the strain strip, with no preview or inferred readiness badge.

```sh
npm install --prefix /tmp/cardio-tests puppeteer-core@26.3.0
NODE_PATH=/tmp/cardio-tests/node_modules CHROME_PATH="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" node --test Tests/CardioReport/report.test.cjs
```

The suite compares rendered text, structure and colors against snapshots for nine states in both unit systems. It checks the fold and horizontal overflow at five sizes, including 382 × 644 for the Duo cover content area. It also exercises the scrubber, linked selection, unit switch, expander, preview, effort and max HR controls, duplicate choices, retry and delete command. Set `UPDATE_SNAPSHOTS=1` to regenerate snapshots and review the diff before committing.

The fixtures are synthetic. For iOS simulator captures, copy `fixtures/fixtures.js` into the debug build product’s `HearthFit.app/CardioReport.bundle` and launch with the single argument `cardio=outdoor`. For Android build with `-PcardioFixtures :app:assembleDebug` and supply the string extra `cardio` with the state name. Additional comma-separated options are `light`, `km` and `200`. Release builds exclude these fixtures. The device images are in [the screenshot directory](../../docs/screenshots/cardio-report).

On-device fixture launches test the platform container and the shared renderer. They do not read HealthKit or Health Connect. The automated adapter tests feed the native builder synthetic data independently.
