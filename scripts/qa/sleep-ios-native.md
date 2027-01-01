# Sleep native release gate

Run this check before the next build using the same candidate on all three layouts. A generic simulator build, a SwiftUI preview or an accessibility tree alone cannot pass this gate.

1. Boot only iPhone 18 Pro. Run `scripts/qa/run-sleep-ios-native.sh phone` and shut down that simulator.
2. Boot only iPhone Duo. Open a fresh driver session bound to that simulator. Run `scripts/qa/run-sleep-ios-native.sh duo "$DUO_DRIVER"`. Set `HEARTH_DUO_DEVICE_SET` to the resolved device set if the driver needs it. Shut down the Duo after the checks.
3. Review the three result bundles and exported PNGs under `~/knowledge/hearth-fit-qa/130-sleep-ios/<short-commit>/`. For a repeat, set `HEARTH_SLEEP_EVIDENCE` to a fresh directory. Use synthetic data only.

The phone and folded suites require a compact window. The unfolded suite requires at least 720 pt and runs the live hinge test. Only the first two suites skip that test. Check the October 15 headline “Solid sleep with a long morning pause”, both appearances at standard and accessibility sizes, the sources sheet, comparison count, trends and Week opening October 13. Confirm that the five vital rows show the correct source or an em dash and a reason, including the case with just one HRV method. Verify that screenshots show the active panel. If XCTest captures an inactive display, repeat with `TEST_RUNNER_HEARTH_DUO_CAPTURE=1` and capture the active panel with the bound driver during each four-second pause.

In the live hinge test, the app stays open on October 14. The driver folds and unfolds the Duo while the 30-day average is selected. Each time, check the date, the comparison and the cursor after returning to Timeline. Keep the hinge screenshots with the results.

## VoiceOver

On each layout, use the isolated fixture and launch arguments in `SleepReportUITests.launch` with a fresh test store. Listen to VoiceOver as you move from the date and recording source through the headline, chart and overnight vitals. Adjust the timeline in both directions. Confirm it announces time, stage and available pulse, and that SDNN and RMSSD are distinct. Repeat with `missing-vitals` and confirm the reason for every absent reading is spoken. Open a past night from Week and check the date and return focus. Restore the previous accessibility state.

Record the candidate, runtime, window widths, active-panel image paths, VoiceOver observations and any failures in the QA report. If speech cannot be exercised on the runtime, record it as blocked and require a VoiceOver pass on a supported device before signing off.
