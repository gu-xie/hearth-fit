import Foundation
import Testing
@testable import HearthFitCore
#if canImport(UserNotifications)
import UserNotifications
#endif

@Suite("Health v5 Foundation Contracts")
struct HealthV5Tests {

    // MARK: - 1. Set 1 Revised Verdict Copy & Zero Split Collisions

    @Test("All five Set 1 Revised verdicts match VERDICT_WORDING.md with zero split collisions")
    func verdictsZeroSplitCollisions() {
        let reservedSplitWords = [
            "push", "pull", "legs", "upper", "lower", "full body", "cardio", "rest"
        ]
        let verdicts = [
            HealthV5Verdict.headline(band: .high, isScheduledDayOff: false),
            HealthV5Verdict.headline(band: .steady, isScheduledDayOff: false),
            HealthV5Verdict.headline(band: .lower, isScheduledDayOff: false),
            HealthV5Verdict.headline(band: .high, isScheduledDayOff: true),
            HealthV5Verdict.headline(band: .building, isScheduledDayOff: false),
            HealthV5Verdict.headline(band: .noScore, isScheduledDayOff: false)
        ]

        #expect(verdicts[0] == "Good day to train hard")
        #expect(verdicts[1] == "Good day for steady training")
        #expect(verdicts[2] == "Lighter day suggested")
        #expect(verdicts[3] == "Time to recover")
        #expect(verdicts[4] == "Follow your usual plan")
        #expect(verdicts[5] == "Follow your usual plan")

        // Scheduled day off always takes priority over readiness training advice.
        for band in HealthV5ReadinessBand.allCases {
            #expect(HealthV5Verdict.headline(band: band, isScheduledDayOff: true) == "Time to recover")
        }

        // Zero whole-word or phrase collision with any workout split name, and never "Good day to push".
        for verdict in verdicts {
            let lowered = verdict.lowercased()
            #expect(!lowered.contains("good day to push"))
            let tokens = lowered.split { !$0.isLetter && !$0.isNumber }.map(String.init)
            for reserved in reservedSplitWords {
                if reserved.contains(" ") {
                    #expect(!lowered.contains(reserved), "Collision '\(reserved)' in '\(verdict)'")
                } else {
                    #expect(!tokens.contains(reserved), "Word collision '\(reserved)' in '\(verdict)'")
                }
            }
        }
    }

    @Test("Color-blind-safe readiness badges pair unique shapes and labels across all bands")
    func readinessBadgesColorBlindSafe() {
        #expect(HealthV5ReadinessBand.high.badgeText == "▲ High")
        #expect(HealthV5ReadinessBand.steady.badgeText == "● Steady")
        #expect(HealthV5ReadinessBand.lower.badgeText == "▼ Lower")
        #expect(HealthV5ReadinessBand.building.badgeText == "○ Building")
        #expect(HealthV5ReadinessBand.noScore.badgeText == "○ No score")

        #expect(HealthV5ReadinessBand.from(vaultScore: 75, recordedNights: 7) == .high)
        #expect(HealthV5ReadinessBand.from(vaultScore: 74, recordedNights: 7) == .steady)
        #expect(HealthV5ReadinessBand.from(vaultScore: 55, recordedNights: 7) == .steady)
        #expect(HealthV5ReadinessBand.from(vaultScore: 54, recordedNights: 7) == .lower)
        #expect(HealthV5ReadinessBand.from(vaultScore: nil, recordedNights: 3, connection: .linked) == .building)
        #expect(HealthV5ReadinessBand.from(vaultScore: nil, recordedNights: 7, connection: .linked) == .noScore)
        #expect(HealthV5ReadinessBand.from(vaultScore: nil, recordedNights: 0, connection: .notLinked) == .noScore)
        #expect(HealthV5ReadinessBand.from(vaultScore: nil, recordedNights: 0, connection: .permissionMissing) == .noScore)
    }

    // MARK: - 2. Exact §5 VoiceOver Accessibility Labels

    @Test("§5.1 Readiness gauge VoiceOver labels match specification verbatim")
    func readinessGaugeVoiceOverLabels() {
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: 82,
                band: .high,
                usualRange: 68...84,
                buildingNights: nil
            ) == "Readiness gauge: 82 out of 100, High, within your usual range of 68 to 84."
        )
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: 41,
                band: .lower,
                usualRange: 68...84,
                buildingNights: nil
            ) == "Readiness gauge: 41 out of 100, Lower, below your usual range of 68 to 84."
        )
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: 90,
                band: .high,
                usualRange: 68...84,
                buildingNights: nil
            ) == "Readiness gauge: 90 out of 100, High, above your usual range of 68 to 84."
        )
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: 68,
                band: .steady,
                usualRange: nil,
                buildingNights: nil
            ) == "Readiness gauge: 68 out of 100, Steady."
        )
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: nil,
                band: .building,
                usualRange: nil,
                buildingNights: 5
            ) == "Readiness baseline building: 5 of 7 nights recorded. Score unavailable."
        )
        #expect(
            HealthV5Accessibility.readinessGaugeLabel(
                score: nil,
                band: .noScore,
                usualRange: nil,
                buildingNights: nil
            ) == "Readiness score unavailable. Waiting for all three overnight readings."
        )
    }

    @Test("§5.2 Day Rail stop VoiceOver labels match specification")
    func dayRailStopVoiceOverLabels() {
        #expect(
            HealthV5Accessibility.wakeStopLabel(
                wakeTimeText: "7:02 AM",
                verdict: HealthV5Verdict.trainHard,
                score: 82,
                band: .high,
                reasonText: "Recovery above your usual range"
            ) == "Wake stop at 7:02 AM. Good day to train hard. Readiness 82, High. Recovery above your usual range"
        )
        #expect(HealthV5Accessibility.nowDividerLabel(timeText: "7:45 AM") == "Current time 7:45 AM")
        #expect(
            HealthV5Accessibility.workoutStopLabel(
                planName: "Push A",
                modeLabel: "Normal",
                durationMinutes: 52,
                totalSets: 9,
                volumeText: "14,520 lb",
                isExpanded: false
            ) == "Workout stop at 8:00 AM. Push A, Normal mode, 52 minutes, 9 sets, 14,520 lb. Activate Customize to edit lifts in one tap."
        )
        #expect(
            HealthV5Accessibility.workoutStopLabel(
                planName: "Push A",
                modeLabel: "Normal",
                durationMinutes: 52,
                totalSets: 9,
                volumeText: "14,520 lb",
                isExpanded: true
            ) == "Workout stop at 8:00 AM. Push A, Normal mode, 52 minutes, 9 sets, 14,520 lb. Expanded with split, mode, pin, swap, preference, and warm-up controls."
        )
        #expect(
            HealthV5Accessibility.restDayStopLabel()
                == "Planned rest day. Rest Day, active recovery. Log workout anyway available."
        )
        #expect(
            HealthV5Accessibility.missedWorkoutStopLabel(planName: "Push A")
                == "8:00 AM Push A skipped. No problem. Options to move to tomorrow or log anyway."
        )
        #expect(
            HealthV5Accessibility.secondWorkoutStopLabel(
                title: "Evening Tempo Run",
                durationMinutes: 30,
                distanceText: "5.2 kilometers",
                combinedLoadText: "91.4"
            ) == "Second workout at 5:30 PM. Evening Tempo Run, 30 minutes, 5.2 kilometers. Combined daily activity load 91.4."
        )
        #expect(
            HealthV5Accessibility.reminderPromptStopLabel(backupTime: .t700)
                == "Morning reminder prompt. Optional local reminder at 7:00 AM."
        )
        #expect(
            HealthV5Accessibility.pmAlertsStopLabel(count: 3, isExpanded: false)
                == "PM review stop. 3 things to review. Collapsed. Activate Review to inspect items."
        )
        #expect(
            HealthV5Accessibility.pmAlertsStopLabel(count: 3, isExpanded: true)
                == "PM review stop. 3 things to review. Expanded."
        )
        #expect(
            HealthV5Accessibility.pmSingleDuplicateStopLabel(title: "Indoor Cycling", openCount: 1)
                == "PM possible duplicate. Indoor Cycling saved twice. 1 open."
        )
        #expect(
            HealthV5Accessibility.pmOfflineConflictStopLabel(
                title: "Evening Ride",
                localSummary: "iPhone chose Merge",
                remoteSummary: "Pixel chose Keep separate"
            ) == "Possible duplicate workout. Evening Ride: iPhone chose Merge, Pixel chose Keep separate."
        )
        #expect(
            HealthV5Accessibility.travelBannerLabel(offsetText: "+7h", cityName: "London")
                == "Travel notice: Time zone changed, plus 7 hours, London. Wake and bedtime are adjusting to local clock."
        )
        #expect(
            HealthV5Accessibility.bedtimeStopLabel(
                bedtimeText: "11:02 pm",
                surfaceSubtitle: HealthV5Copy.bedtimeSubtitle,
                goalHoursText: "8.0h"
            ) == "Bedtime stop tonight at 11:02 pm. Based on your wake time. Sleep goal 8.0h."
        )
        #expect(
            HealthV5Accessibility.tomorrowStopLabel(
                dayName: "Thursday",
                planName: "Pull A",
                durationMinutes: 48,
                totalSets: 9,
                openingSummary: "Weighted Pull-Ups 3×6"
            ) == "Tomorrow stop, Thursday. Pull A, 48 minutes, 9 sets. Opens with Weighted Pull-Ups 3×6."
        )
    }

    // MARK: - 3. First Week Days 1–7 & Night 7 Ready Transition + Zero Phone Readiness Math

    @Test("First Week Days 1–7 keep readiness unavailable and transition cleanly on Night 7")
    func firstWeekProgressionAndNightSevenTransition() {
        for nights in 0...6 {
            let input = HealthV5ReadinessInput(
                finalScore: 80, // Even if a stray score is passed, <7 nights MUST suppress it.
                recordedNights: nights
            )
            #expect(input.effectiveScore == nil)
            #expect(input.nightsProgressText == "\(nights) of 7 nights")
            let remaining = 7 - nights
            let expectedSubtitle = remaining == 1 ? "Baseline in 1 night" : "Baseline in \(remaining) nights"
            #expect(input.firstWeekSubtitle == expectedSubtitle)

            let band = HealthV5ReadinessBand.from(
                vaultScore: input.effectiveScore,
                recordedNights: nights,
                connection: .linked
            )
            #expect(band == .building)
            #expect(HealthV5Verdict.headline(band: band, isScheduledDayOff: false) == "Follow your usual plan")
        }

        // Night 7 arrives with vault-calculated score 68.
        let night7 = HealthV5ReadinessInput(
            finalScore: 68,
            hrvComponentScore: 66,
            rhrComponentScore: 70,
            sleepComponentScore: 69,
            usualRange: 62...78,
            usualMedian: 70,
            recordedNights: 7,
            justReachedBaseline: true
        )
        #expect(night7.effectiveScore == 68)
        #expect(night7.nightsProgressText == "7 of 7 nights")
        #expect(night7.firstWeekSubtitle == "Baseline ready")
        let readyBand = HealthV5ReadinessBand.from(vaultScore: night7.effectiveScore, recordedNights: 7)
        #expect(readyBand == .steady)
        #expect(HealthV5Verdict.headline(band: readyBand, isScheduledDayOff: false) == "Good day for steady training")
    }

    @Test("Phone never computes readiness from component scores when vault finalScore is absent or missingReasons exist")
    func zeroPhoneSideReadinessMath() {
        let componentsOnly = HealthV5ReadinessInput(
            finalScore: nil,
            hrvComponentScore: 90,
            rhrComponentScore: 85,
            sleepComponentScore: 88,
            recordedNights: 28
        )
        #expect(componentsOnly.effectiveScore == nil)

        let withMissingReason = HealthV5ReadinessInput(
            finalScore: 80,
            hrvComponentScore: 80,
            rhrComponentScore: 80,
            sleepComponentScore: 80,
            recordedNights: 28,
            missingReasons: [.hrv]
        )
        #expect(withMissingReason.effectiveScore == nil)
        #expect(withMissingReason.missingReasonsText == "Missing HRV")
    }

    // MARK: - 4. Deterministic Primary Sleep Selection & Global Sleep Goal

    @Test("Primary sleep selector ranks stages -> longer asleep -> watch -> active watch -> earlier start -> id, keeping naps separate")
    func deterministicPrimarySleepSelection() {
        let unstagedLonger = HealthV5SleepSession(
            id: "b-ring",
            deviceName: "Sleep Ring",
            startMinute: 23 * 60,
            endMinute: 31 * 60 + 30,
            asleepMinutes: 490,
            inBedMinutes: 510,
            hasDetailedStages: false,
            isWatch: false,
            isActiveWatch: false,
            isNap: false
        )
        let stagedShorter = HealthV5SleepSession(
            id: "z-tracker",
            deviceName: "Wrist Tracker",
            startMinute: 23 * 60 + 10,
            endMinute: 30 * 60 + 40,
            asleepMinutes: 430,
            inBedMinutes: 450,
            deepMinutes: 85,
            coreMinutes: 250,
            remMinutes: 95,
            awakeMinutes: 20,
            hasDetailedStages: true,
            isWatch: false,
            isActiveWatch: false,
            isNap: false
        )
        let nap = HealthV5SleepSession(
            id: "nap-1",
            deviceName: "Wrist Tracker",
            startMinute: 14 * 60,
            endMinute: 14 * 60 + 28,
            asleepMinutes: 28,
            inBedMinutes: 30,
            hasDetailedStages: false,
            isWatch: true,
            isActiveWatch: true,
            isNap: true
        )

        // Detailed stages beat longer unstaged sleep regardless of input order.
        let sel1 = HealthV5SleepSelector.selectPrimary(from: [unstagedLonger, stagedShorter, nap])
        let sel2 = HealthV5SleepSelector.selectPrimary(from: [nap, stagedShorter, unstagedLonger])
        #expect(sel1 == sel2)
        #expect(sel1?.primary.id == "z-tracker")
        #expect(sel1?.naps == [nap])
        #expect(sel1?.reasonText == "Using Wrist Tracker because it recorded detailed sleep stages.")

        // Plain language check: zero internal rule jargon.
        let lowered = sel1?.reasonText.lowercased() ?? ""
        #expect(!lowered.contains("stages first"))
        #expect(!lowered.contains("tie-breaker"))
        #expect(!lowered.contains("fallback"))
        #expect(!lowered.contains("§"))

        // When both have detailed stages, longer asleep wins.
        let stagedLonger = HealthV5SleepSession(
            id: "a-second",
            deviceName: "Sensor B",
            startMinute: 23 * 60,
            endMinute: 31 * 60,
            asleepMinutes: 465,
            inBedMinutes: 480,
            hasDetailedStages: true,
            isWatch: false,
            isActiveWatch: false,
            isNap: false
        )
        let selLonger = HealthV5SleepSelector.selectPrimary(from: [stagedShorter, stagedLonger])
        #expect(selLonger?.primary.id == "a-second")
        #expect(selLonger?.reasonText == "Using Sensor B because it captured the longest overnight sleep.")

        // Equal stages & asleep -> watch beats non-watch -> active watch beats passive watch.
        let watchPassive = HealthV5SleepSession(
            id: "w-1",
            deviceName: "Watch A",
            startMinute: 23 * 60,
            endMinute: 31 * 60,
            asleepMinutes: 465,
            inBedMinutes: 480,
            hasDetailedStages: true,
            isWatch: true,
            isActiveWatch: false,
            isNap: false
        )
        let watchActive = HealthV5SleepSession(
            id: "w-2",
            deviceName: "Watch B",
            startMinute: 23 * 60 + 5,
            endMinute: 31 * 60 + 5,
            asleepMinutes: 465,
            inBedMinutes: 480,
            hasDetailedStages: true,
            isWatch: true,
            isActiveWatch: true,
            isNap: false
        )
        let selTie = HealthV5SleepSelector.selectPrimary(from: [stagedLonger, watchPassive, watchActive])
        #expect(selTie?.primary.id == "w-2")

        // Nap-only sessions do not produce a primary overnight session.
        #expect(HealthV5SleepSelector.selectPrimary(from: [nap]) == nil)
    }

    @Test("Global sleep goal enforces 6.0h-10.0h in 0.5h steps with 8.0h default")
    func sleepGoalBoundsAndSteps() {
        #expect(HealthV5SleepGoal().minutes == 480)
        #expect(HealthV5SleepGoal().formattedHours == "8.0h")
        #expect(HealthV5SleepGoal(minutes: 360).formattedHours == "6.0h")
        #expect(HealthV5SleepGoal(minutes: 600).formattedHours == "10.0h")
        #expect(HealthV5SleepGoal(minutes: 450).formattedHours == "7.5h")
        // Out of range or off-step falls back to 8.0h default.
        #expect(HealthV5SleepGoal(minutes: 330).minutes == 480)
        #expect(HealthV5SleepGoal(minutes: 630).minutes == 480)
        #expect(HealthV5SleepGoal(minutes: 465).minutes == 480)
        #expect(HealthV5SleepGoal.allOptions.count == 9)
    }

    // MARK: - 5. Strict §10.4 Richness Breakdown (vault/crates/dedupe/src/richness.rs)

    @Test("§10.4 Richness breakdown matches vault richness.rs rules and excludes fixture-only tags")
    func section104RichnessExactRules() {
        // Empty / invalid numeric inputs -> 0
        let empty = HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
            isHearthFitWithCompletedSets: false,
            gpsRouteCompleted: true,
            gpsRouteConsent: false, // missing consent blocks GPS
            gpsRoutePoints: 100,
            hrSeriesCount: 0,
            avgHRBpm: 0,
            maxHRBpm: -10,
            distanceMeters: .nan,
            activeEnergyKcal: .infinity,
            totalEnergyKcal: 600, // total energy never substitutes for active energy
            hasSplits: false,
            hasPauseIntervals: false,
            hasElevation: false,
            elevationGainMeters: -.infinity
        ))
        #expect(empty.total == 0)
        #expect(empty.factors.isEmpty)

        // HR series (+3) suppresses HR summary (+1) even if avg & max are present.
        let hrSeriesWins = HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
            hrSeriesCount: 12,
            avgHRBpm: 148,
            maxHRBpm: 176
        ))
        #expect(hrSeriesWins.hrSeriesPts == 3)
        #expect(hrSeriesWins.hrSummaryPts == 0)
        #expect(hrSeriesWins.total == 3)

        // HR summary alone gives +1 when hrSeriesCount == 0.
        let hrSummaryOnly = HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
            hrSeriesCount: 0,
            avgHRBpm: 148
        ))
        #expect(hrSummaryOnly.hrSeriesPts == 0)
        #expect(hrSummaryOnly.hrSummaryPts == 1)
        #expect(hrSummaryOnly.total == 1)

        // All 4 extras flags cap at +1 total.
        let extrasCapped = HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
            hasSplits: true,
            hasPauseIntervals: true,
            hasElevation: true,
            elevationGainMeters: 120
        ))
        #expect(extrasCapped.extrasPts == 1)
        #expect(extrasCapped.total == 1)

        // Maximum score across all 7 canonical fields is 16 (5 + 4 + 3 + 2 + 0 + 1 + 1).
        let maxed = HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
            isHearthFitWithCompletedSets: true,
            gpsRouteCompleted: true,
            gpsRouteConsent: true,
            gpsRoutePoints: 250,
            hrSeriesCount: 200,
            avgHRBpm: 150,
            maxHRBpm: 182,
            distanceMeters: 5_000,
            activeEnergyKcal: 410,
            hasSplits: true,
            hasPauseIntervals: true,
            hasElevation: true,
            elevationGainMeters: 80
        ))
        #expect(maxed.hearthFitSetsPts == 5)
        #expect(maxed.gpsRoutePts == 4)
        #expect(maxed.hrSeriesPts == 3)
        #expect(maxed.distancePts == 2)
        #expect(maxed.hrSummaryPts == 0)
        #expect(maxed.activeEnergyPts == 1)
        #expect(maxed.extrasPts == 1)
        #expect(maxed.total == 16)
        #expect(maxed.factors.map(\.kind) == [.hearthFitSets, .gpsRoute, .hrSeries, .distance, .activeEnergy, .extras])
    }

    // MARK: - 6. Raw Daily Activity Load & Strict HRV Separation

    @Test("Daily activity load stays raw additive without capping and updates live with effort rating")
    func rawDailyActivityLoadNeverRescaled() {
        var load = HealthV5ActivityLoad(
            workouts: [
                HealthV5WorkoutEffortItem(id: "w1", title: "Push A", category: .lifting, activeMinutes: 52, effortRating: nil),
                HealthV5WorkoutEffortItem(id: "w2", title: "Tempo Run", category: .cardio, activeMinutes: 30, effortRating: 5)
            ],
            steps: 9_400,
            sevenDayAverage: nil
        )
        // Default effort is 5/10: (52 * 5 / 5) + (30 * 5 / 5) + (9400 / 1000) = 52 + 30 + 9.4 = 91.4
        #expect(load.workouts[0].effectiveEffort == 5)
        #expect(load.workouts[0].effortBadgeText == "5/10")
        #expect(load.totalLoad == 91.4)
        #expect(load.sevenDayAverage == nil)

        // Updating effort rating to 8/10 recalculates raw additive load: (52 * 8 / 5) + 30 + 9.4 = 83.2 + 39.4 = 122.6
        load.workouts[0].effortRating = 8
        #expect(load.totalLoad == 122.6)

        // Missing steps or active minutes returns nil (no fabricated partial total).
        let missingSteps = HealthV5ActivityLoad(workouts: load.workouts, steps: nil)
        #expect(missingSteps.totalLoad == nil)
        #expect(missingSteps.formattedTotalLoad == "—")
    }

    @Test("HRV series strictly separates SDNN and RMSSD without merging")
    func strictHRVSeparation() {
        let sdnn = HealthV5HRVSeries(id: "1", deviceID: "w1", deviceName: "Watch", method: .sdnn, todayMs: 62, usualMedianMs: 56, isReadinessInput: true)
        let rmssd = HealthV5HRVSeries(id: "2", deviceID: "f1", deviceName: "Band", method: .rmssd, todayMs: 49, usualMedianMs: 46, isReadinessInput: false)
        let separated = HealthV5HRVSeries.separate([sdnn, rmssd])
        #expect(separated.sdnn == [sdnn])
        #expect(separated.rmssd == [rmssd])
    }

    // MARK: - 7. Offline Conflict Preservation & Lighter-Plan Swap Guards

    @Test("Offline sync conflict preserves both device choices until explicit user selection and supports Undo")
    func offlineConflictPreservesBothChoices() {
        let recA = HealthV5SourceRecording(
            id: "a",
            sourceName: "Bike",
            windowSummary: "5:40 – 6:10 PM",
            durationSummary: "30 min",
            metricsNote: "Distance 13.8 km",
            richness: HealthV5RichnessBreakdown(hrSeriesPts: 3, distancePts: 2, activeEnergyPts: 1),
            isWatch: false,
            isActiveWatch: false,
            startTimestamp: 100
        )
        let recB = HealthV5SourceRecording(
            id: "b",
            sourceName: "Watch",
            windowSummary: "5:42 – 6:11 PM",
            durationSummary: "29 min",
            metricsNote: "HR series",
            richness: HealthV5RichnessBreakdown(hrSeriesPts: 3, activeEnergyPts: 1),
            isWatch: true,
            isActiveWatch: true,
            startTimestamp: 200
        )
        var workout = HealthV5CanonicalWorkout(
            id: "wk-1",
            title: "Evening Ride",
            recordings: [recA, recB],
            decision: .pending,
            conflict: HealthV5OfflineConflict(
                localDeviceName: "iPhone",
                localChoiceLabel: "Merge",
                localDecision: .merged(primaryID: "a"),
                remoteDeviceName: "Pixel",
                remoteChoiceLabel: "Keep separate",
                remoteDecision: .separate,
                isResolved: false
            ),
            previousDecision: nil
        )

        #expect(workout.decision == .pending)
        #expect(workout.conflict?.isResolved == false)
        #expect(workout.recordings.count == 2)

        workout.resolveConflict(keepLocal: false)
        #expect(workout.decision == .separate)
        #expect(workout.conflict?.isResolved == true)
        #expect(workout.recordings.count == 2) // Non-destructive: originals preserved!

        workout.undo()
        #expect(workout.decision == .pending)
        #expect(workout.conflict?.isResolved == false)
    }

    @Test("Lighter-plan swap guards allow only unstarted auto-generated today plan on lower readiness")
    func lighterPlanSwapGuards() {
        let base = HealthV5LighterSwapState(isTodayAutoGeneratedUnstartedPlan: true)
        #expect(base.isEligible(readinessBand: .lower))
        #expect(!base.isEligible(readinessBand: .steady))
        #expect(!base.isEligible(readinessBand: .high))
        #expect(!base.isEligible(readinessBand: .building))
        #expect(!base.isEligible(readinessBand: .noScore))

        var active = base; active.isActiveWorkout = true
        #expect(!active.isEligible(readinessBand: .lower))

        var confirmed = base; confirmed.isConfirmedDraft = true
        #expect(!confirmed.isEligible(readinessBand: .lower))

        var manual = base; manual.isManualPick = true
        #expect(!manual.isEligible(readinessBand: .lower))

        var future = base; future.isFutureDay = true
        #expect(!future.isEligible(readinessBand: .lower))

        var keptFull = base; keptFull.userKeptFullPlan = true
        #expect(!keptFull.isEligible(readinessBand: .lower))
    }

    // MARK: - 8. Release Honesty, Polish #1, Polish #2 & Zero Fake Baselines

    @Test("Default production store starts empty with Not linked, EmptyHealthV5TrendsRepository, and hides Why?")
    @MainActor
    func defaultStoreReleaseHonesty() {
        let store = HealthV5Store()
        #expect(store.snapshot == .empty)
        #expect(store.snapshot.connection == .notLinked)
        #expect(store.snapshot.statusLabel == "Not linked")
        #expect(store.usesDayRailOnToday)
        #expect(store.snapshot.nowTimeMorningText == nil)
        #expect(store.snapshot.nowTimeEveningText == nil)
        #expect(store.snapshot.readiness.effectiveScore == nil)
        #expect(store.snapshot.readiness.usualRange == nil)
        #expect(store.snapshot.readiness.usualMedian == nil)
        #expect(store.snapshot.activityLoad.sevenDayAverage == nil)
        #expect(store.snapshot.sleepSessions.isEmpty)
        #expect(store.snapshot.hrvSeries.isEmpty)
        #expect(store.snapshot.recordedSources.isEmpty)

        // Every metric hides "Why?" when nothing exists to explain.
        for metric in HealthV5Metric.allCases {
            #expect(!store.snapshot.canExplain(metric))
        }
        #expect(store.snapshot.readinessWhyButtonLabel == nil)

        // Attempting to open Why on empty state is a no-op.
        store.openWhy(.readiness)
        #expect(store.activeWhyMetric == nil)

        // Empty repository returns empty points and nil baselines across 7D/30D/90D.
        for range in HealthV5TrendRange.allCases {
            let win = store.trendsWindow(for: range)
            #expect(!win.hasAnyData)
            #expect(win.readiness.usualRange == nil)
            #expect(win.sleepHours.usualRange == nil)
            #expect(win.activityLoad.usualMedian == nil)
        }
    }

    @Test("Polish #1 and Polish #2 copy rules match specification")
    func polishOneAndTwoCopyRules() {
        // Polish #1: "Why no score yet?" (never "Why —?") when building or missing with explicit reason.
        var building = HealthV5Snapshot.empty
        building.connection = .linked
        building.readiness = HealthV5ReadinessInput(recordedNights: 4)
        #expect(building.canExplain(.readiness))
        #expect(building.readinessWhyButtonLabel == "Why no score yet?")
        #expect(building.readinessWhyButtonLabel != "Why —?")

        var scored = building
        scored.readiness = HealthV5ReadinessInput(finalScore: 82, recordedNights: 28)
        #expect(scored.readinessWhyButtonLabel == "Why 82?")

        // Polish #2: Exact reminder headline, and NO "Local only · No server push".
        #expect(HealthV5Copy.reminderHeadline == "Get a quiet nudge when your day is ready")
        #expect(!HealthV5Copy.reminderHeadline.localizedCaseInsensitiveContains("no server push"))
        #expect(!HealthV5Copy.reminderBody.localizedCaseInsensitiveContains("no server push"))

        // Clean Bedtime surface copy.
        #expect(HealthV5Copy.bedtimeSurfaceSubtitle(isTraveling: false) == "Based on your wake time")
        #expect(HealthV5Copy.bedtimeSurfaceSubtitle(isTraveling: true) == "Based on your wake time · adjusting to local clock")
    }

    @Test("Injectable clock drives header date, NOW divider time + VoiceOver, dayMode, and morning-only reminder prompt")
    @MainActor
    func injectableClockDrivesDateNowDividerDayModeAndReminderGating() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let suiteName = "healthv5-clock-test-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let morningDate = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 8, minute: 15))!
        let lateAfternoonDate = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 17, minute: 59))!
        let eveningBoundaryDate = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 18, minute: 0))!
        let eveningDate = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 21, minute: 35))!
        let nextMorningDate = calendar.date(from: DateComponents(year: 2026, month: 6, day: 16, hour: 7, minute: 30))!

        #expect(HealthV5DayMode.from(date: morningDate, calendar: calendar) == .morning)
        #expect(HealthV5DayMode.from(date: lateAfternoonDate, calendar: calendar) == .morning)
        #expect(HealthV5DayMode.from(date: eveningBoundaryDate, calendar: calendar) == .evening)
        #expect(HealthV5DayMode.from(date: eveningDate, calendar: calendar) == .evening)

        // Morning launch: real header date, real NOW time + VoiceOver, reminder prompt visible until handled
        let morningStore = HealthV5Store(defaults: defaults, clock: { morningDate }, calendar: calendar)
        #expect(morningStore.effectiveDayMode() == .morning)
        #expect(morningStore.headerDateText() == "Monday, Jun 15")
        #expect(morningStore.nowTimeText() == "8:15 AM")
        #expect(morningStore.nowDividerVoiceOverLabel() == "Current time 8:15 AM")
        #expect(morningStore.shouldShowMorningReminderPrompt())

        // Evening launch with unhandled reminder: reminder MUST be hidden at night, date/NOW reflect evening clock
        let eveningStore = HealthV5Store(defaults: defaults, clock: { eveningDate }, calendar: calendar)
        #expect(eveningStore.effectiveDayMode() == .evening)
        #expect(eveningStore.headerDateText() == "Monday, Jun 15")
        #expect(eveningStore.nowTimeText() == "9:35 PM")
        #expect(eveningStore.nowDividerVoiceOverLabel() == "Current time 9:35 PM")
        #expect(!eveningStore.shouldShowMorningReminderPrompt())

        // Next morning before dismissal: prompt reappears; once dismissed it stays hidden in morning too
        let nextMorningStore = HealthV5Store(defaults: defaults, clock: { nextMorningDate }, calendar: calendar)
        #expect(nextMorningStore.effectiveDayMode() == .morning)
        #expect(nextMorningStore.headerDateText() == "Tuesday, Jun 16")
        #expect(nextMorningStore.nowTimeText() == "7:30 AM")
        #expect(nextMorningStore.shouldShowMorningReminderPrompt())
        nextMorningStore.dismissReminderPrompt()
        #expect(!nextMorningStore.shouldShowMorningReminderPrompt())

        let afterDismissMorning = HealthV5Store(defaults: defaults, clock: { nextMorningDate }, calendar: calendar)
        #expect(!afterDismissMorning.shouldShowMorningReminderPrompt())
    }

    @Test("Opening morning notification or expanding Wake card in evening never locks dayMode across evening boundary")
    @MainActor
    func morningNotificationAndEveningWakeExpansionKeepClockDrivenDayMode() {
        final class MutableClock: @unchecked Sendable {
            var current: Date
            init(_ initial: Date) { self.current = initial }
        }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let suiteName = "healthv5-boundary-test-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let morning8am = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 8, minute: 0))!
        let evening605pm = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 18, minute: 5))!
        let evening730pm = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 19, minute: 30))!

        // Case (a): Open morning notification at 08:00, then advance clock past 18:00
        let clockA = MutableClock(morning8am)
        let storeA = HealthV5Store(defaults: defaults, clock: { clockA.current }, calendar: calendar)
        storeA.openTodayMorning()
        #expect(storeA.requestedTab == .today)
        #expect(storeA.effectiveDayMode() == .morning)
        #expect(storeA.shouldShowMorningReminderPrompt())

        clockA.current = evening605pm
        #expect(storeA.effectiveDayMode() == .evening)
        #expect(!storeA.shouldShowMorningReminderPrompt())
        #expect(storeA.nowTimeText() == "6:05 PM")
        #expect(storeA.nowDividerVoiceOverLabel() == "Current time 6:05 PM")

        // Case (b): In the evening (19:30), expanding the folded Wake card expands ONLY that card;
        // effectiveDayMode MUST remain .evening and reminder prompt MUST stay hidden.
        let clockB = MutableClock(evening730pm)
        let storeB = HealthV5Store(defaults: defaults, clock: { clockB.current }, calendar: calendar)
        #expect(storeB.effectiveDayMode() == .evening)
        #expect(!storeB.wakeCardExpandedInEvening)
        #expect(!storeB.shouldShowMorningReminderPrompt())

        storeB.expandWakeCardInEvening()
        #expect(storeB.wakeCardExpandedInEvening)
        #expect(storeB.effectiveDayMode() == .evening)
        #expect(!storeB.shouldShowMorningReminderPrompt())
    }

    @Test("Evening Wake card expansion stays expanded on Day 1 and resets to collapsed on Day 2 using Calendar.autoupdatingCurrent")
    @MainActor
    func eveningWakeCardExpansionResetsEachCalendarDay() {
        final class MutableClock: @unchecked Sendable {
            var current: Date
            init(_ initial: Date) { self.current = initial }
        }

        let calendar = Calendar.autoupdatingCurrent
        let suiteName = "healthv5-wake-reset-test-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let day1EveningStart = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 19, minute: 30))!
        let day1EveningLater = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 22, minute: 15))!
        let day2Morning = calendar.date(from: DateComponents(year: 2026, month: 6, day: 16, hour: 8, minute: 0))!
        let day2Evening = calendar.date(from: DateComponents(year: 2026, month: 6, day: 16, hour: 19, minute: 30))!

        let clock = MutableClock(day1EveningStart)
        let store = HealthV5Store(defaults: defaults, clock: { clock.current })

        // Evening Day 1: starts collapsed, expands on toggle, stays expanded later on Day 1.
        #expect(store.effectiveCalendar == calendar)
        #expect(store.effectiveDayMode(at: day1EveningStart) == .evening)
        #expect(!store.isWakeCardExpandedInEvening(at: day1EveningStart))
        #expect(!store.wakeCardExpandedInEvening)

        store.toggleEveningWakeCardExpanded(at: day1EveningStart)
        #expect(store.isWakeCardExpandedInEvening(at: day1EveningStart))
        #expect(store.wakeCardExpandedInEvening)
        #expect(store.effectiveDayMode(at: day1EveningStart) == .evening)

        clock.current = day1EveningLater
        #expect(store.isWakeCardExpandedInEvening(at: day1EveningLater))
        #expect(store.wakeCardExpandedInEvening)

        // Next calendar day (Day 2): morning and evening both reset to collapsed automatically.
        clock.current = day2Morning
        #expect(store.effectiveDayMode(at: day2Morning) == .morning)
        #expect(!store.isWakeCardExpandedInEvening(at: day2Morning))
        #expect(!store.wakeCardExpandedInEvening)

        clock.current = day2Evening
        #expect(store.effectiveDayMode(at: day2Evening) == .evening)
        #expect(!store.isWakeCardExpandedInEvening(at: day2Evening))
        #expect(!store.wakeCardExpandedInEvening)

        // Expanding again on Day 2 works and toggling collapses it back.
        store.toggleEveningWakeCardExpanded(at: day2Evening)
        #expect(store.isWakeCardExpandedInEvening(at: day2Evening))
        store.toggleEveningWakeCardExpanded(at: day2Evening)
        #expect(!store.isWakeCardExpandedInEvening(at: day2Evening))
    }

    // MARK: - 9. Privacy-Safe Local Morning Notification Scheduler

    @Test("Morning notification payload contains exact body, zero digits, and morning deep link")
    @MainActor
    func morningNotificationPrivacyAndScheduling() async {
        let payload = MorningNotificationPayload(backupTime: .t730)
        #expect(payload.identifier == "hearthfit.morning.dayReady")
        #expect(payload.title == "Hearth Fit")
        #expect(payload.body == "Your day is ready")
        #expect(payload.body.rangeOfCharacter(from: .decimalDigits) == nil)
        #expect(payload.deepLinkURLString == "hearthfit://today?mode=morning")
        #expect(payload.backupHour == 7)
        #expect(payload.backupMinute == 30)

        #expect(MorningNotificationPayload.isMorningDeepLink(MorningNotificationPayload.deepLinkURL))
        #expect(!MorningNotificationPayload.isMorningDeepLink(URL(string: "hearthfit://today?mode=evening")!))
        #expect(!MorningNotificationPayload.isMorningDeepLink(URL(string: "https://example.com")!))

        #if canImport(UserNotifications)
        let request = MorningNotificationScheduler.makeRequest(for: payload)
        #expect(request.identifier == MorningNotificationPayload.identifier)
        #expect(request.content.title == "Hearth Fit")
        #expect(request.content.body == "Your day is ready")
        #expect(request.content.body.rangeOfCharacter(from: .decimalDigits) == nil)
        #expect(request.content.userInfo[MorningNotificationPayload.deepLinkUserInfoKey] as? String == "hearthfit://today?mode=morning")
        let trigger = request.trigger as? UNCalendarNotificationTrigger
        #expect(trigger?.repeats == true)
        #expect(trigger?.dateComponents.hour == 7)
        #expect(trigger?.dateComponents.minute == 30)
        #endif

        // Mock client verifies permission is only requested on explicit enableReminder tap.
        let mock = MockMorningNotificationClient(status: .notDetermined, grantOnRequest: true)
        let scheduler = MorningNotificationScheduler(client: mock)
        #expect(mock.requestCount == 0)

        let enabled = await scheduler.enableReminder(backupTime: .t630)
        #expect(enabled)
        #expect(mock.requestCount == 1)
        #expect(mock.scheduledPayload == MorningNotificationPayload(backupTime: .t630))

        await scheduler.cancelReminder()
        #expect(mock.cancelCount >= 1)
        #expect(scheduler.scheduledPayload == nil)
    }

    // MARK: - 10. DEBUG-Only Fixture Coverage

    #if DEBUG
    @Test("DEBUG fixtures populate all 21 core, First Week, and Edge Day states cleanly")
    @MainActor
    func debugFixturesCoverAllStates() {
        #expect(HealthV5DebugState.allCases.count == 21)

        for state in HealthV5DebugState.allCases {
            let snap = HealthV5DebugFixtures.snapshot(for: state)
            #expect(!snap.wakeHeadline.isEmpty)
            #expect(!snap.wakeHeadline.lowercased().contains("good day to push"))
        }

        let alerts3 = HealthV5DebugFixtures.snapshot(for: .edgeAlerts3)
        #expect(alerts3.openAlertCount == 3)
        #expect(alerts3.shouldCollapseAlerts)
        #expect(alerts3.hasConflictAlert)

        let day1 = HealthV5DebugFixtures.snapshot(for: .day1)
        #expect(day1.readiness.effectiveScore == nil)
        #expect(day1.readiness.nightsProgressText == "0 of 7 nights")
        #expect(day1.sleepUnavailableReason == HealthV5Copy.waitingForFirstNight)

        let day7Ready = HealthV5DebugFixtures.snapshot(for: .day7Ready)
        #expect(day7Ready.readiness.effectiveScore == 68)
        #expect(day7Ready.readiness.justReachedBaseline)
        #expect(day7Ready.wakeHeadline == "Good day for steady training")

        let rest = HealthV5DebugFixtures.snapshot(for: .edgeRest)
        #expect(rest.wakeHeadline == "Time to recover")
        #expect(rest.effectiveWakeHeadline(dayPlanOverride: nil) == "Time to recover")

        // Selecting Rest overrides any readiness band (High, Building, Empty) to "Time to recover"
        let normal = HealthV5DebugFixtures.snapshot(for: .normal)
        #expect(normal.effectiveWakeHeadline(dayPlanOverride: nil) == "Good day to train hard")
        #expect(normal.effectiveWakeHeadline(dayPlanOverride: .rest) == "Time to recover")
        #expect(normal.effectiveWakeHeadline(dayPlanOverride: .cardio) == "Good day to train hard")

        #expect(day1.effectiveWakeHeadline(dayPlanOverride: nil) == "Follow your usual plan")
        #expect(day1.effectiveWakeHeadline(dayPlanOverride: .rest) == "Time to recover")
        #expect(day1.readiness.effectiveScore == nil)

        #expect(HealthV5Snapshot.empty.effectiveWakeHeadline(dayPlanOverride: .rest) == "Time to recover")
        #expect(HealthV5Snapshot.empty.readiness.effectiveScore == nil)

        let twoWorkouts = HealthV5DebugFixtures.snapshot(for: .edgeTwoWorkouts)
        #expect(twoWorkouts.activityLoad.totalLoad == 91.4)

        let travel = HealthV5DebugFixtures.snapshot(for: .edgeTravel)
        #expect(travel.bedtimeSurfaceSubtitle == "Based on your wake time · adjusting to local clock")

        let store = HealthV5Store()
        store.applyDebugLaunch(["HearthFit", "-healthv5-state", "low", "-healthv5-reminder-prompt", "show"])
        #expect(store.usesDayRailOnToday)
        #expect(store.reminderPromptVisible)
        #expect(store.applyLighterPlanSwap())
        #expect(store.snapshot.lighterSwap.isApplied)
        store.performToastUndo()
        #expect(!store.snapshot.lighterSwap.isApplied)

        let repo = SyntheticHealthV5TrendsRepository(profile: .normal)
        for range in HealthV5TrendRange.allCases {
            let win = repo.window(for: range)
            #expect(win.hasAnyData)
            #expect(win.hrvSDNN.summaryNote?.contains("SDNN") == true)
            #expect(win.hrvRMSSD.summaryNote?.contains("RMSSD") == true)
        }
    }
    #endif
}

@MainActor
private final class MockMorningNotificationClient: MorningNotificationClient {
    var status: MorningNotificationAuthorization
    var grantOnRequest: Bool
    var requestCount = 0
    var cancelCount = 0
    var scheduledPayload: MorningNotificationPayload?

    init(status: MorningNotificationAuthorization, grantOnRequest: Bool) {
        self.status = status
        self.grantOnRequest = grantOnRequest
    }

    func authorizationStatus() async -> MorningNotificationAuthorization {
        status
    }

    func requestAuthorization() async -> Bool {
        requestCount += 1
        if grantOnRequest {
            status = .authorized
        } else {
            status = .denied
        }
        return grantOnRequest
    }

    func schedule(_ payload: MorningNotificationPayload) async throws {
        scheduledPayload = payload
    }

    func cancel() async {
        cancelCount += 1
        scheduledPayload = nil
    }
}
