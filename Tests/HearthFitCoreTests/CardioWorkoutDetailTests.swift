import Foundation
import Testing
@testable import HearthFitCore

@Suite("Cardio Workout Detail Data Layer (#87)")
struct CardioWorkoutDetailTests {
    // Dec 31, 2026 3:39 PM – 4:29 PM CT (UTC-6) = 21:39:00Z – 22:29:00Z (50 min)
    private static let fitbitRunStart = Date(timeIntervalSince1970: 1_798_753_140)
    private static let fitbitRunEnd = Date(timeIntervalSince1970: 1_798_756_140)
    private static let fitbitRunDistanceMeters = 2.01 * 1609.344

    // MARK: - 1. Source-name mapping

    @Test("Source-name map resolves known package/bundle IDs, Apple Health metadata, and unknown fallbacks")
    func sourceNameMapping() {
        let cases: [(String, String)] = [
            ("com.fitbit.FitbitMobile", "Fitbit"),
            ("com.fitbit.Fitbit", "Fitbit"),
            ("com.google.android.wearable.fitbit", "Pixel Watch"),
            ("com.google.android.apps.wear.companion", "Pixel Watch"),
            ("com.onepeloton.callisto", "Peloton"),
            ("com.onepeloton.peloton", "Peloton"),
            ("com.apple.SessionTrackerApp", "Apple Watch"),
            ("com.garmin.android.apps.connectmobile", "Garmin"),
            ("com.garmin.connect.mobile", "Garmin"),
            ("com.strava", "Strava"),
            ("com.strava.stravaride", "Strava"),
            ("com.sec.android.app.shealth", "Samsung Health"),
            ("com.google.android.apps.fitness", "Google Fit"),
            ("com.ouraring.oura", "Oura"),
            ("com.whoop.android", "Whoop"),
            ("com.whoop.whoop", "Whoop"),
            ("fi.polar.polarflow", "Polar"),
            ("com.coros.coros", "Coros"),
            ("com.wahoofitness.fitness", "Wahoo"),
            ("com.zwift.zwiftgame", "Zwift"),
            ("app.hearthfit.android", "Hearth Fit"),
        ]
        for (identifier, expected) in cases {
            #expect(WorkoutSourceName.resolve(identifier: identifier) == expected)
        }

        // Apple Health first-party watch workouts use productType / device to resolve cleanly to Apple Watch.
        #expect(
            WorkoutSourceName.resolve(
                identifier: "com.apple.health.12345678-ABCD",
                hkSourceName: "Watch",
                deviceName: "Apple Watch",
                deviceModel: "Watch",
                productType: "Watch7,5"
            ) == "Apple Watch"
        )
        #expect(
            WorkoutSourceName.resolve(
                identifier: "com.apple.Fitness",
                hkSourceName: "Fitness",
                deviceName: "iPhone",
                deviceModel: "iPhone",
                productType: "iPhone17,1"
            ) == "Apple Fitness"
        )
        // Third-party iOS app on Apple Watch keeps its app name.
        #expect(
            WorkoutSourceName.resolve(
                identifier: "com.onepeloton.callisto",
                hkSourceName: "Peloton",
                deviceName: "Apple Watch",
                deviceModel: "Watch",
                productType: "Watch7,5"
            ) == "Peloton"
        )
        // Unknown bundle ID with a clean HKSource name uses the HKSource name.
        #expect(
            WorkoutSourceName.resolve(
                identifier: "com.custom.runningtracker",
                hkSourceName: "WorkOutDoors"
            ) == "WorkOutDoors"
        )
        // Unknown package/bundle ID with no HKSource name falls back to raw ID.
        #expect(
            WorkoutSourceName.resolve(identifier: "com.example.unknownfitness") == "com.example.unknownfitness"
        )
    }

    // MARK: - 2. Calories fallback, sanity thresholds, and Dec 31 Fitbit run regression

    @Test("Dec 31 Fitbit 50-min 2.01 mi run with 615 total kcal and 40 kcal active slice resolves to ~615 total")
    func fitbitRun615TotalVs40ActiveRegression() {
        let start = Self.fitbitRunStart
        let end = Self.fitbitRunEnd
        let workout = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "com.fitbit.FitbitMobile",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: start,
            endedAt: end,
            duration: 3000,
            distanceMeters: Self.fitbitRunDistanceMeters,
            kilocalories: 40
        )

        // Small 40 kcal active slice covering 5 min (10% of 50 min) + 615 kcal total calories.
        let samples = CardioWorkoutSamples(
            activeEnergySamples: [
                EnergyIntervalSample(
                    start: start.addingTimeInterval(600),
                    end: start.addingTimeInterval(900),
                    kilocalories: 40,
                    sourceIdentifier: "com.fitbit.FitbitMobile"
                ),
            ],
            totalEnergySamples: [
                EnergyIntervalSample(
                    start: start,
                    end: end,
                    kilocalories: 615,
                    sourceIdentifier: "com.fitbit.FitbitMobile"
                ),
            ]
        )

        let detail = CardioWorkoutDetailBuilder.build(workout: workout, samples: samples)
        #expect(detail.source.displayName == "Fitbit")
        let calories = detail.summary.calories
        #expect(calories != nil)
        #expect(calories?.kind == .total)
        #expect(calories?.label == "Total calories")
        #expect(abs((calories?.kilocalories ?? 0) - 615.0) <= 615.0 * 0.05)
    }

    @Test("Boundary-spanning calorie records are sliced proportionally to the workout window")
    func proportionalBoundaryEnergySlicing() {
        let start = Self.fitbitRunStart
        let end = Self.fitbitRunEnd
        // 70-minute total record spanning 10 min before and 10 min after the 50-min run:
        // 861 kcal * (50 / 70) = 615 kcal exact.
        let summary = CardioCaloriesResolver.summarizeIntervals(
            [
                EnergyIntervalSample(
                    start: start.addingTimeInterval(-600),
                    end: end.addingTimeInterval(600),
                    kilocalories: 861,
                    sourceIdentifier: "com.fitbit.FitbitMobile"
                ),
            ],
            workoutStart: start,
            workoutEnd: end,
            preferredSourceIdentifier: "com.fitbit.FitbitMobile"
        )
        #expect(summary != nil)
        #expect(abs((summary?.kilocalories ?? 0) - 615.0) < 0.01)
        #expect(abs((summary?.coverageRatio ?? 0) - 1.0) < 1e-6)
    }

    @Test("Calories fallback enforces 50% coverage, per-activity kcal/min thresholds, and never invents values")
    func caloriesThresholdsCoverageAndNone() {
        // Documented per-activity thresholds.
        #expect(CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(for: .run) == 2.0)
        #expect(CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(for: .ride) == 1.5)
        #expect(CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(for: .walk) == 1.0)

        // Plausible active with full coverage -> keeps active.
        let goodRun = CardioCaloriesResolver.resolve(
            activity: .run,
            durationSeconds: 3000,
            activeKilocalories: 450,
            activeCoverageRatio: 0.95,
            totalKilocalories: 530
        )
        #expect(goodRun?.kind == .active)
        #expect(goodRun?.label == "Active calories")
        #expect(goodRun?.kilocalories == 450)
        #expect(goodRun?.fallbackReason == nil)

        // Active above kcal/min floor (3.0 kcal/min) but < 50% duration coverage -> falls back to total.
        let lowCoverage = CardioCaloriesResolver.resolve(
            activity: .run,
            durationSeconds: 3000,
            activeKilocalories: 150,
            activeCoverageRatio: 0.40,
            totalKilocalories: 615
        )
        #expect(lowCoverage?.kind == .total)
        #expect(lowCoverage?.label == "Total calories")
        #expect(lowCoverage?.kilocalories == 615)
        #expect(lowCoverage?.fallbackReason == .incompleteActiveCoverage)

        // Ride < 1.5 kcal/min (60 kcal / 60 min = 1.0) -> falls back to total.
        let badRide = CardioCaloriesResolver.resolve(
            activity: .ride,
            durationSeconds: 3600,
            activeKilocalories: 60,
            activeCoverageRatio: 1.0,
            totalKilocalories: 510
        )
        #expect(badRide?.kind == .total)
        #expect(badRide?.kilocalories == 510)
        #expect(badRide?.fallbackReason == .implausibleActiveRate)

        // Walk at 1.2 kcal/min (>= 1.0 floor) -> stays active.
        let easyWalk = CardioCaloriesResolver.resolve(
            activity: .walk,
            durationSeconds: 1800,
            activeKilocalories: 36,
            activeCoverageRatio: 1.0,
            totalKilocalories: 90
        )
        #expect(easyWalk?.kind == .active)
        #expect(easyWalk?.kilocalories == 36)

        // Walk below 1.0 kcal/min -> falls back to total.
        let badWalk = CardioCaloriesResolver.resolve(
            activity: .walk,
            durationSeconds: 1800,
            activeKilocalories: 20,
            activeCoverageRatio: 1.0,
            totalKilocalories: 95
        )
        #expect(badWalk?.kind == .total)
        #expect(badWalk?.kilocalories == 95)

        // Neither available -> returns nil (never invents a value).
        let neither = CardioCaloriesResolver.resolve(
            activity: .run,
            durationSeconds: 3000,
            activeKilocalories: nil,
            activeCoverageRatio: nil,
            totalKilocalories: nil
        )
        #expect(neither == nil)

        // Implausible active with NO total -> keeps real active value labeled with reason, never invents.
        let activeOnlySuspect = CardioCaloriesResolver.resolve(
            activity: .run,
            durationSeconds: 3000,
            activeKilocalories: 40,
            activeCoverageRatio: 0.10,
            totalKilocalories: nil
        )
        #expect(activeOnlySuspect?.kind == .activePartial)
        #expect(activeOnlySuspect?.label == "Active calories (partial)")
        #expect(activeOnlySuspect?.kilocalories == 40)
    }

    @Test("Apple Health calories resolver mirrors totalEnergyBurned vs activeEnergyBurned rules")
    func appleHealthEnergyResolution() {
        let start = Self.fitbitRunStart
        let end = Self.fitbitRunEnd

        // Case 1: Third-party workout wrote totalEnergyBurned = 615 while active statistics only had a 40 kcal slice.
        let fallbackToTotal = CardioCaloriesResolver.resolveAppleHealth(
            activity: .run,
            workoutStart: start,
            workoutEnd: end,
            durationSeconds: 3000,
            sourceBundleIdentifier: "com.fitbit.FitbitMobile",
            statisticsActiveKcal: 40,
            statisticsBasalKcal: nil,
            workoutTotalEnergyKcal: 615
        )
        #expect(fallbackToTotal?.kind == .total)
        #expect(fallbackToTotal?.label == "Total calories")
        #expect(abs((fallbackToTotal?.kilocalories ?? 0) - 615.0) <= 615.0 * 0.05)

        // Case 2: Native Apple Watch run with valid active (480) + basal (85) keeps Active calories.
        let appleWatchRun = CardioCaloriesResolver.resolveAppleHealth(
            activity: .run,
            workoutStart: start,
            workoutEnd: end,
            durationSeconds: 3000,
            sourceBundleIdentifier: "com.apple.health.WATCH",
            statisticsActiveKcal: 480,
            statisticsBasalKcal: 85,
            workoutTotalEnergyKcal: 480
        )
        #expect(appleWatchRun?.kind == .active)
        #expect(appleWatchRun?.label == "Active calories")
        #expect(appleWatchRun?.kilocalories == 480)

        // Case 3: HealthKit mirrored a broken 40 kcal active statistic into totalEnergyBurned (no basal) ->
        // does NOT mislabel 40 kcal as Total calories.
        let mirroredBroken = CardioCaloriesResolver.resolveAppleHealth(
            activity: .run,
            workoutStart: start,
            workoutEnd: end,
            durationSeconds: 3000,
            statisticsActiveKcal: 40,
            statisticsBasalKcal: nil,
            workoutTotalEnergyKcal: 40
        )
        #expect(mirroredBroken?.kind == .activePartial)
        #expect(mirroredBroken?.label == "Active calories (low)")

        // Case 4: Active + basal intervals spanning workout boundary prorate proportionally.
        let activeAndBasal = CardioCaloriesResolver.resolveAppleHealth(
            activity: .run,
            workoutStart: start,
            workoutEnd: end,
            durationSeconds: 3000,
            sourceBundleIdentifier: "com.onepeloton.callisto",
            statisticsActiveKcal: nil,
            statisticsBasalKcal: nil,
            workoutTotalEnergyKcal: nil,
            activeIntervalSamples: [
                EnergyIntervalSample(start: start, end: start.addingTimeInterval(300), kilocalories: 40, sourceIdentifier: "com.onepeloton.callisto"),
            ],
            basalIntervalSamples: [
                EnergyIntervalSample(start: start.addingTimeInterval(-600), end: end.addingTimeInterval(600), kilocalories: 805, sourceIdentifier: "com.onepeloton.callisto"),
            ]
        )
        // Basal prorated = 805 * 50/70 = 575; total = 40 + 575 = 615 kcal.
        #expect(activeAndBasal?.kind == .total)
        #expect(abs((activeAndBasal?.kilocalories ?? 0) - 615.0) < 0.05)
    }

    // MARK: - 3. HR Zones 1–5 & Max HR Resolution

    @Test("Max HR resolution respects custom override, 220-age, profile age band, and default")
    func maxHeartRateResolution() throws {
        // 1. Explicit override wins
        let custom = ResolvedMaxHeartRate.resolve(
            explicitMaxHR: 196,
            ageYears: 40,
            healthSettings: HealthSettings(maxHeartRateBpm: 185, ageYears: 35),
            strengthProfile: StrengthProfile(age: .middle)
        )
        #expect(custom.bpm == 196 && custom.source == .custom)

        // 2. Saved HealthSettings maxHeartRateBpm wins over age
        let fromSettingsMax = ResolvedMaxHeartRate.resolve(
            healthSettings: HealthSettings(maxHeartRateBpm: 188, ageYears: 35),
            strengthProfile: StrengthProfile(age: .older)
        )
        #expect(fromSettingsMax.bpm == 188 && fromSettingsMax.source == .custom)

        // 3. Explicit age uses 220 - age
        let fromAge = ResolvedMaxHeartRate.resolve(ageYears: 36)
        #expect(fromAge.bpm == 184 && fromAge.source == .ageFormula && fromAge.ageUsed == 36)

        // 4. Existing StrengthProfile age band fallback
        let fromProfile = ResolvedMaxHeartRate.resolve(strengthProfile: StrengthProfile(age: .middle))
        #expect(fromProfile.bpm == 170 && fromProfile.source == .profileAgeBand)

        // 5. Default fallback (220 - 30 = 190)
        let fallback = ResolvedMaxHeartRate.resolve()
        #expect(fallback.bpm == 190 && fallback.source == .defaultEstimate)

        // Backward-compatible HealthSettings decoding (legacy JSON without new keys)
        let legacyJson = Data(#"{"importWorkouts":true,"useForRecovery":true}"#.utf8)
        let decoded = try JSONDecoder().decode(HealthSettings.self, from: legacyJson)
        #expect(decoded.importWorkouts == true)
        #expect(decoded.maxHeartRateBpm == nil)
        #expect(decoded.ageYears == nil)
        #expect(decoded.distanceUnit == nil)
    }

    @Test("HR zone bucketing computes exact time in zones 1–5, peak HR, and ignores out-of-window samples")
    func heartRateZoneBucketing() {
        let start = Self.fitbitRunStart
        let end = start.addingTimeInterval(500) // 500s workout
        let maxHR = ResolvedMaxHeartRate.resolve(explicitMaxHR: 200)
        // For maxHR = 200: Z1 <120, Z2 120–139, Z3 140–159, Z4 160–179, Z5 >=180

        let samples = CardioWorkoutSamples(
            heartRateSamples: [
                // Out-of-window samples should be ignored completely
                HeartRateSample(timestamp: start.addingTimeInterval(-30), bpm: 210),
                HeartRateSample(timestamp: start.addingTimeInterval(0), bpm: 110),    // Z1 for 100s
                HeartRateSample(timestamp: start.addingTimeInterval(100), bpm: 130),  // Z2 for 100s
                HeartRateSample(timestamp: start.addingTimeInterval(200), bpm: 150),  // Z3 for 100s
                HeartRateSample(timestamp: start.addingTimeInterval(300), bpm: 170),  // Z4 for 100s
                HeartRateSample(timestamp: start.addingTimeInterval(400), bpm: 185),  // Z5 for 100s (tail)
                HeartRateSample(timestamp: end.addingTimeInterval(10), bpm: 215),
            ]
        )
        let workout = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            startedAt: start,
            endedAt: end,
            duration: 500
        )

        let detail = CardioWorkoutDetailBuilder.build(
            workout: workout,
            samples: samples,
            options: .init(unit: .miles, maxHeartRate: maxHR, now: end)
        )
        let hr = detail.heartRate
        #expect(hr != nil)
        #expect(hr?.peakBpm == 185)
        #expect(hr?.minBpm == 110)
        #expect(hr?.zones.count == 5)
        for bucket in hr?.zones ?? [] {
            #expect(abs(bucket.durationSeconds - 100.0) < 1e-6)
            #expect(abs(bucket.fraction - 0.20) < 1e-6)
        }
    }

    // MARK: - 4. Splits, Pace Series, Elevation & Cadence

    @Test("Splits and pace series follow miles vs kilometers and include elevation/cadence only when recorded")
    func splitsPaceSeriesAndSupplementalMetrics() {
        let start = Self.fitbitRunStart
        let end = Self.fitbitRunEnd // 3000s (50 min)
        // 50 uniform 1-min distance samples totaling 2.01 miles (3234.78144 m)
        let metersPerMinute = Self.fitbitRunDistanceMeters / 50.0
        let distanceSamples = (0..<50).map { minute in
            DistanceIntervalSample(
                start: start.addingTimeInterval(Double(minute) * 60),
                end: start.addingTimeInterval(Double(minute + 1) * 60),
                meters: metersPerMinute,
                sourceIdentifier: "com.fitbit.FitbitMobile"
            )
        }
        let hrSamples = (0..<50).map { minute in
            HeartRateSample(
                timestamp: start.addingTimeInterval(Double(minute) * 60 + 30),
                bpm: minute < 25 ? 148 : 162
            )
        }

        let workout = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: start,
            endedAt: end,
            duration: 3000,
            distanceMeters: Self.fitbitRunDistanceMeters
        )

        // Miles mode: 2 full miles + 1 partial 0.01 mi split, NO elevation/cadence -> supplementalMetrics == nil
        let milesDetail = CardioWorkoutDetailBuilder.build(
            workout: workout,
            samples: CardioWorkoutSamples(
                heartRateSamples: hrSamples,
                distanceSamples: distanceSamples
            ),
            options: .init(unit: .miles, now: end)
        )
        let milesSplits = milesDetail.paceAndSplits?.splits ?? []
        #expect(milesSplits.count == 3)
        #expect(milesSplits[0].isPartial == false && abs(milesSplits[0].distanceMeters - 1609.344) < 1e-6)
        #expect(milesSplits[1].isPartial == false && abs(milesSplits[1].distanceMeters - 1609.344) < 1e-6)
        #expect(milesSplits[2].isPartial == true && abs(milesSplits[2].distanceMeters - (0.01 * 1609.344)) < 0.01)
        let totalSplitDuration = milesSplits.reduce(0.0) { $0 + $1.durationSeconds }
        #expect(abs(totalSplitDuration - 3000.0) < 0.01)
        #expect(milesSplits[0].averageHeartRateBpm != nil)
        #expect(milesSplits[0].elevationGainMeters == nil)
        #expect(milesDetail.paceAndSplits?.paceSeries.count == 50)
        #expect(milesDetail.supplementalMetrics == nil)

        // Kilometers mode: 3.23478 km -> 3 full 1 km splits + 1 partial 0.23478 km split
        let kmDetail = CardioWorkoutDetailBuilder.build(
            workout: workout,
            samples: CardioWorkoutSamples(
                distanceSamples: distanceSamples,
                elevationSamples: [
                    ElevationIntervalSample(start: start, end: end, meters: 42.5, sourceIdentifier: "com.fitbit.FitbitMobile"),
                ],
                cadenceSamples: [
                    CadenceSample(timestamp: start.addingTimeInterval(600), value: 168, unit: .stepsPerMinute, sourceIdentifier: "com.fitbit.FitbitMobile"),
                    CadenceSample(timestamp: start.addingTimeInterval(1800), value: 176, unit: .stepsPerMinute, sourceIdentifier: "com.fitbit.FitbitMobile"),
                ]
            ),
            options: .init(unit: .kilometers, now: end)
        )
        let kmSplits = kmDetail.paceAndSplits?.splits ?? []
        #expect(kmSplits.count == 4)
        #expect(kmSplits[0].isPartial == false && abs(kmSplits[0].distanceMeters - 1000.0) < 1e-6)
        #expect(kmSplits[3].isPartial == true && abs(kmSplits[3].distanceMeters - 234.78144) < 0.1)
        #expect(abs((kmDetail.supplementalMetrics?.elevationGainMeters ?? 0) - 42.5) < 1e-6)
        #expect(kmDetail.supplementalMetrics?.cadence?.average == 172)
        #expect(kmDetail.supplementalMetrics?.cadence?.peak == 176)
        #expect(kmDetail.supplementalMetrics?.cadence?.unit == .stepsPerMinute)
    }

    // MARK: - 5. View-model hides empty sections instead of returning zeros

    @Test("View-model hides empty sections for HR-only run and bare strength workout")
    func hidesEmptySections() {
        let start = Self.fitbitRunStart
        let end = start.addingTimeInterval(1800)

        // HR-only run (no distance, no calories, no elevation, no cadence, no route)
        let hrOnlyRun = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Apple Watch",
            startedAt: start,
            endedAt: end,
            duration: 1800
        )
        let hrOnlyDetail = CardioWorkoutDetailBuilder.build(
            workout: hrOnlyRun,
            samples: CardioWorkoutSamples(
                heartRateSamples: [
                    HeartRateSample(timestamp: start, bpm: 145),
                    HeartRateSample(timestamp: start.addingTimeInterval(900), bpm: 158),
                ]
            ),
            options: .init(unit: .miles, now: end)
        )
        #expect(hrOnlyDetail.heartRate != nil)
        #expect(hrOnlyDetail.paceAndSplits == nil)
        #expect(hrOnlyDetail.supplementalMetrics == nil)
        #expect(hrOnlyDetail.route == nil)
        #expect(hrOnlyDetail.summary.distanceMeters == nil)
        #expect(hrOnlyDetail.summary.calories == nil)
        #expect(hrOnlyDetail.visibleSections == [.summary, .heartRate, .effort])

        // Bare strength workout with no telemetry
        let strength = HealthWorkout(
            id: UUID(),
            title: "Strength training",
            activity: .strength,
            source: "Apple Watch",
            startedAt: start,
            endedAt: end,
            duration: 1800
        )
        let strengthDetail = CardioWorkoutDetailBuilder.build(
            workout: strength,
            samples: CardioWorkoutSamples(),
            options: .init(unit: .miles, now: end)
        )
        #expect(strengthDetail.heartRate == nil)
        #expect(strengthDetail.paceAndSplits == nil)
        #expect(strengthDetail.supplementalMetrics == nil)
        #expect(strengthDetail.route == nil)
        #expect(strengthDetail.summary.calories == nil)
    }

    // MARK: - 6. Performance benchmark (2 h workout @ 1 Hz HR < 500 ms)

    @Test("Computing detail for a 2-hour workout with 7,200 1 Hz HR samples completes well under 500 ms")
    func twoHourOneHertzBenchmark() {
        let start = Self.fitbitRunStart
        let durationSeconds = 7200.0
        let end = start.addingTimeInterval(durationSeconds)

        var hrSamples: [HeartRateSample] = []
        hrSamples.reserveCapacity(7200)
        for sec in 0..<7200 {
            let bpm = 120.0 + Double((sec / 60) % 65)
            hrSamples.append(HeartRateSample(timestamp: start.addingTimeInterval(Double(sec)), bpm: bpm))
        }

        // 720 10-second distance intervals (~21.1 km half-marathon in 2 hours)
        var distanceSamples: [DistanceIntervalSample] = []
        distanceSamples.reserveCapacity(720)
        for i in 0..<720 {
            let s = start.addingTimeInterval(Double(i) * 10.0)
            distanceSamples.append(DistanceIntervalSample(
                start: s,
                end: s.addingTimeInterval(10.0),
                meters: 29.3
            ))
        }

        let workout = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Garmin",
            rawSource: "com.garmin.connect.mobile",
            startedAt: start,
            endedAt: end,
            duration: durationSeconds,
            distanceMeters: 21_096
        )
        let samples = CardioWorkoutSamples(
            heartRateSamples: hrSamples,
            distanceSamples: distanceSamples,
            activeCaloriesTotalKcal: 1320
        )

        let clock = ContinuousClock()
        var built: CardioWorkoutDetail?
        let elapsed = clock.measure {
            built = CardioWorkoutDetailBuilder.build(
                workout: workout,
                samples: samples,
                options: .init(unit: .miles, maxHeartRate: .resolve(ageYears: 32), now: end)
            )
        }

        let elapsedMs = Double(elapsed.components.seconds) * 1000.0
            + Double(elapsed.components.attoseconds) / 1e15
        #expect(elapsedMs < 500.0, "Expected < 500 ms for 2h 1Hz workout detail, took \(elapsedMs) ms")
        #expect(built?.heartRate?.zones.reduce(0.0) { $0 + $1.durationSeconds } == 7200.0)
        #expect((built?.heartRate?.series.count ?? 0) <= CardioWorkoutDetailBuilder.defaultMaxChartPoints)
        #expect((built?.paceAndSplits?.splits.count ?? 0) == 14) // 13.11 mi -> 13 full + 1 partial
    }
}
