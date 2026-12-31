package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

class CardioWorkoutDetailTests {

    // Dec 31, 2026 3:39 PM – 4:29 PM CT (UTC-6) = 21:39:00Z – 22:29:00Z (50 min)
    private val fitbitRunStart = Instant.parse("2026-12-31T21:39:00Z")
    private val fitbitRunEnd = Instant.parse("2026-12-31T22:29:00Z")
    private val fitbitRunDistanceMeters = 2.01 * 1609.344

    @Test
    fun sourceNameMappingResolvesKnownAppsAppleHealthMetadataAndUnknownFallbacks() {
        val cases = listOf(
            "com.fitbit.FitbitMobile" to "Fitbit",
            "com.fitbit.Fitbit" to "Fitbit",
            "com.google.android.wearable.fitbit" to "Pixel Watch",
            "com.google.android.apps.wear.companion" to "Pixel Watch",
            "com.onepeloton.callisto" to "Peloton",
            "com.onepeloton.peloton" to "Peloton",
            "com.apple.SessionTrackerApp" to "Apple Watch",
            "com.garmin.android.apps.connectmobile" to "Garmin",
            "com.garmin.connect.mobile" to "Garmin",
            "com.strava" to "Strava",
            "com.strava.stravaride" to "Strava",
            "com.sec.android.app.shealth" to "Samsung Health",
            "com.google.android.apps.fitness" to "Google Fit",
            "com.ouraring.oura" to "Oura",
            "com.whoop.android" to "Whoop",
            "com.whoop.whoop" to "Whoop",
            "fi.polar.polarflow" to "Polar",
            "com.coros.coros" to "Coros",
            "com.wahoofitness.fitness" to "Wahoo",
            "com.zwift.zwiftgame" to "Zwift",
            "app.hearthfit.android" to "Hearth Fit",
        )
        for ((id, expected) in cases) {
            assertEquals(expected, WorkoutSourceName.resolve(id))
        }

        assertEquals(
            "Apple Watch",
            WorkoutSourceName.resolve(
                identifier = "com.apple.health.12345678-ABCD",
                hkSourceName = "Watch",
                deviceName = "Apple Watch",
                deviceModel = "Watch",
                productType = "Watch7,5",
            ),
        )
        assertEquals(
            "Apple Fitness",
            WorkoutSourceName.resolve(
                identifier = "com.apple.Fitness",
                hkSourceName = "Fitness",
                deviceName = "iPhone",
                deviceModel = "iPhone",
                productType = "iPhone17,1",
            ),
        )
        assertEquals(
            "Peloton",
            WorkoutSourceName.resolve(
                identifier = "com.onepeloton.callisto",
                hkSourceName = "Peloton",
                deviceName = "Apple Watch",
                deviceModel = "Watch",
                productType = "Watch7,5",
            ),
        )
        assertEquals(
            "WorkOutDoors",
            WorkoutSourceName.resolve(
                identifier = "com.custom.runningtracker",
                hkSourceName = "WorkOutDoors",
            ),
        )
        assertEquals(
            "com.example.unknownfitness",
            WorkoutSourceName.resolve("com.example.unknownfitness"),
        )
    }

    @Test
    fun fitbitRun615TotalVs40ActiveRegression() {
        val workout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "com.fitbit.FitbitMobile",
            startedAt = fitbitRunStart,
            endedAt = fitbitRunEnd,
            duration = 3000.0,
            distanceMeters = fitbitRunDistanceMeters,
            kilocalories = 40.0,
            rawSource = "com.fitbit.FitbitMobile",
        )

        val samples = CardioWorkoutSamples(
            activeEnergySamples = listOf(
                EnergyIntervalSample(
                    start = fitbitRunStart.plusSeconds(600),
                    end = fitbitRunStart.plusSeconds(900),
                    kilocalories = 40.0,
                    sourceIdentifier = "com.fitbit.FitbitMobile",
                ),
            ),
            totalEnergySamples = listOf(
                EnergyIntervalSample(
                    start = fitbitRunStart,
                    end = fitbitRunEnd,
                    kilocalories = 615.0,
                    sourceIdentifier = "com.fitbit.FitbitMobile",
                ),
            ),
        )

        val detail = CardioWorkoutDetailBuilder.build(workout = workout, samples = samples)
        assertEquals("Fitbit", detail.source.displayName)
        val calories = detail.summary.calories
        assertNotNull(calories)
        assertEquals(CaloriesKind.total, calories!!.kind)
        assertEquals("Total calories", calories.label)
        assertTrue(
            "Expected calories within 5% of 615 kcal, got ${calories.kilocalories}",
            abs(calories.kilocalories - 615.0) <= 615.0 * 0.05,
        )
    }

    @Test
    fun proportionalBoundaryEnergySlicing() {
        // 70-min record spanning 10 min before and 10 min after the 50-min run:
        // 861 * 50/70 = 615.0 kcal exact
        val summary = CardioCaloriesResolver.summarizeIntervals(
            samples = listOf(
                EnergyIntervalSample(
                    start = fitbitRunStart.minusSeconds(600),
                    end = fitbitRunEnd.plusSeconds(600),
                    kilocalories = 861.0,
                    sourceIdentifier = "com.fitbit.FitbitMobile",
                ),
            ),
            workoutStart = fitbitRunStart,
            workoutEnd = fitbitRunEnd,
            preferredSourceIdentifier = "com.fitbit.FitbitMobile",
        )
        assertNotNull(summary)
        assertEquals(615.0, summary!!.kilocalories, 0.01)
        assertEquals(1.0, summary.coverageRatio, 1e-6)
    }

    @Test
    fun caloriesThresholdsCoverageAndNone() {
        assertEquals(2.0, CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(HealthWorkout.Activity.run), 1e-9)
        assertEquals(1.5, CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(HealthWorkout.Activity.ride), 1e-9)
        assertEquals(1.0, CardioCaloriesResolver.minimumPlausibleActiveKcalPerMinute(HealthWorkout.Activity.walk), 1e-9)

        val goodRun = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.run,
            durationSeconds = 3000.0,
            activeKilocalories = 450.0,
            activeCoverageRatio = 0.95,
            totalKilocalories = 530.0,
        )
        assertEquals(CaloriesKind.active, goodRun?.kind)
        assertEquals("Active calories", goodRun?.label)
        assertEquals(450.0, goodRun?.kilocalories)
        assertNull(goodRun?.fallbackReason)

        val lowCoverage = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.run,
            durationSeconds = 3000.0,
            activeKilocalories = 150.0,
            activeCoverageRatio = 0.40,
            totalKilocalories = 615.0,
        )
        assertEquals(CaloriesKind.total, lowCoverage?.kind)
        assertEquals("Total calories", lowCoverage?.label)
        assertEquals(615.0, lowCoverage?.kilocalories)
        assertEquals(CaloriesFallbackReason.incompleteActiveCoverage, lowCoverage?.fallbackReason)

        val badRide = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.ride,
            durationSeconds = 3600.0,
            activeKilocalories = 60.0,
            activeCoverageRatio = 1.0,
            totalKilocalories = 510.0,
        )
        assertEquals(CaloriesKind.total, badRide?.kind)
        assertEquals(510.0, badRide?.kilocalories)
        assertEquals(CaloriesFallbackReason.implausibleActiveRate, badRide?.fallbackReason)

        val easyWalk = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.walk,
            durationSeconds = 1800.0,
            activeKilocalories = 36.0,
            activeCoverageRatio = 1.0,
            totalKilocalories = 90.0,
        )
        assertEquals(CaloriesKind.active, easyWalk?.kind)
        assertEquals(36.0, easyWalk?.kilocalories)

        val badWalk = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.walk,
            durationSeconds = 1800.0,
            activeKilocalories = 20.0,
            activeCoverageRatio = 1.0,
            totalKilocalories = 95.0,
        )
        assertEquals(CaloriesKind.total, badWalk?.kind)
        assertEquals(95.0, badWalk?.kilocalories)

        assertNull(
            CardioCaloriesResolver.resolve(
                activity = HealthWorkout.Activity.run,
                durationSeconds = 3000.0,
                activeKilocalories = null,
                activeCoverageRatio = null,
                totalKilocalories = null,
            ),
        )

        val activeOnlySuspect = CardioCaloriesResolver.resolve(
            activity = HealthWorkout.Activity.run,
            durationSeconds = 3000.0,
            activeKilocalories = 40.0,
            activeCoverageRatio = 0.10,
            totalKilocalories = null,
        )
        assertEquals(CaloriesKind.activePartial, activeOnlySuspect?.kind)
        assertEquals("Active calories (partial)", activeOnlySuspect?.label)
        assertEquals(40.0, activeOnlySuspect?.kilocalories)
    }

    @Test
    fun maxHeartRateResolutionAndLegacySettingsDecode() {
        val custom = ResolvedMaxHeartRate.resolve(
            explicitMaxHR = 196,
            ageYears = 40,
            healthSettings = HealthSettings(maxHeartRateBpm = 185, ageYears = 35),
            strengthProfile = StrengthProfile(age = StrengthProfile.AgeBand.middle),
        )
        assertEquals(196, custom.bpm)
        assertEquals(MaxHeartRateSource.custom, custom.source)

        val fromSettingsMax = ResolvedMaxHeartRate.resolve(
            healthSettings = HealthSettings(maxHeartRateBpm = 188, ageYears = 35),
            strengthProfile = StrengthProfile(age = StrengthProfile.AgeBand.older),
        )
        assertEquals(188, fromSettingsMax.bpm)
        assertEquals(MaxHeartRateSource.custom, fromSettingsMax.source)

        val fromAge = ResolvedMaxHeartRate.resolve(ageYears = 36)
        assertEquals(184, fromAge.bpm)
        assertEquals(MaxHeartRateSource.ageFormula, fromAge.source)
        assertEquals(36, fromAge.ageUsed)

        val fromProfile = ResolvedMaxHeartRate.resolve(
            strengthProfile = StrengthProfile(age = StrengthProfile.AgeBand.middle),
        )
        assertEquals(170, fromProfile.bpm)
        assertEquals(MaxHeartRateSource.profileAgeBand, fromProfile.source)

        val fallback = ResolvedMaxHeartRate.resolve()
        assertEquals(190, fallback.bpm)
        assertEquals(MaxHeartRateSource.defaultEstimate, fallback.source)

        val legacyDecoded = HearthJson.decodeFromString<HealthSettings>(
            """{"importWorkouts":true,"useForRecovery":true}""",
        )
        assertTrue(legacyDecoded.importWorkouts)
        assertNull(legacyDecoded.maxHeartRateBpm)
        assertNull(legacyDecoded.ageYears)
        assertNull(legacyDecoded.distanceUnit)
    }

    @Test
    fun heartRateZoneBucketingAndOutOfWindowFiltering() {
        val start = fitbitRunStart
        val end = start.plusSeconds(500)
        val maxHR = ResolvedMaxHeartRate.resolve(explicitMaxHR = 200)

        val samples = CardioWorkoutSamples(
            heartRateSamples = listOf(
                HeartRateSample(start.minusSeconds(30), 210.0),
                HeartRateSample(start.plusSeconds(0), 110.0),
                HeartRateSample(start.plusSeconds(100), 130.0),
                HeartRateSample(start.plusSeconds(200), 150.0),
                HeartRateSample(start.plusSeconds(300), 170.0),
                HeartRateSample(start.plusSeconds(400), 185.0),
                HeartRateSample(end.plusSeconds(10), 215.0),
            ),
        )
        val workout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = start,
            endedAt = end,
            duration = 500.0,
        )

        val detail = CardioWorkoutDetailBuilder.build(
            workout = workout,
            samples = samples,
            options = CardioWorkoutDetailBuilder.Options(
                unit = DistanceUnit.miles,
                maxHeartRate = maxHR,
                now = end,
            ),
        )
        val hr = detail.heartRate
        assertNotNull(hr)
        assertEquals(185.0, hr!!.peakBpm, 1e-6)
        assertEquals(110.0, hr.minBpm!!, 1e-6)
        assertEquals(5, hr.zones.size)
        for (bucket in hr.zones) {
            assertEquals(100.0, bucket.durationSeconds, 1e-6)
            assertEquals(0.20, bucket.fraction, 1e-6)
        }
    }

    @Test
    fun splitsPaceSeriesAndSupplementalMetrics() {
        val start = fitbitRunStart
        val end = fitbitRunEnd
        val metersPerMinute = fitbitRunDistanceMeters / 50.0
        val distanceSamples = (0 until 50).map { minute ->
            DistanceIntervalSample(
                start = start.plusSeconds(minute * 60L),
                end = start.plusSeconds((minute + 1) * 60L),
                meters = metersPerMinute,
                sourceIdentifier = "com.fitbit.FitbitMobile",
            )
        }
        val hrSamples = (0 until 50).map { minute ->
            HeartRateSample(
                timestamp = start.plusSeconds(minute * 60L + 30L),
                bpm = if (minute < 25) 148.0 else 162.0,
            )
        }

        val workout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = start,
            endedAt = end,
            duration = 3000.0,
            distanceMeters = fitbitRunDistanceMeters,
            rawSource = "com.fitbit.FitbitMobile",
        )

        val milesDetail = CardioWorkoutDetailBuilder.build(
            workout = workout,
            samples = CardioWorkoutSamples(
                heartRateSamples = hrSamples,
                distanceSamples = distanceSamples,
            ),
            options = CardioWorkoutDetailBuilder.Options(unit = DistanceUnit.miles, now = end),
        )
        val milesSplits = milesDetail.paceAndSplits?.splits.orEmpty()
        assertEquals(3, milesSplits.size)
        assertFalse(milesSplits[0].isPartial)
        assertEquals(1609.344, milesSplits[0].distanceMeters, 1e-6)
        assertFalse(milesSplits[1].isPartial)
        assertTrue(milesSplits[2].isPartial)
        assertEquals(0.01 * 1609.344, milesSplits[2].distanceMeters, 0.01)
        assertEquals(3000.0, milesSplits.sumOf { it.durationSeconds }, 0.01)
        assertNotNull(milesSplits[0].averageHeartRateBpm)
        assertNull(milesSplits[0].elevationGainMeters)
        assertEquals(50, milesDetail.paceAndSplits?.paceSeries?.size)
        assertNull(milesDetail.supplementalMetrics)

        val kmDetail = CardioWorkoutDetailBuilder.build(
            workout = workout,
            samples = CardioWorkoutSamples(
                distanceSamples = distanceSamples,
                elevationSamples = listOf(
                    ElevationIntervalSample(start, end, 42.5, "com.fitbit.FitbitMobile"),
                ),
                cadenceSamples = listOf(
                    CadenceSample(start.plusSeconds(600), 168.0, CadenceUnit.stepsPerMinute, "com.fitbit.FitbitMobile"),
                    CadenceSample(start.plusSeconds(1800), 176.0, CadenceUnit.stepsPerMinute, "com.fitbit.FitbitMobile"),
                ),
            ),
            options = CardioWorkoutDetailBuilder.Options(unit = DistanceUnit.kilometers, now = end),
        )
        val kmSplits = kmDetail.paceAndSplits?.splits.orEmpty()
        assertEquals(4, kmSplits.size)
        assertEquals(1000.0, kmSplits[0].distanceMeters, 1e-6)
        assertTrue(kmSplits[3].isPartial)
        assertEquals(234.78144, kmSplits[3].distanceMeters, 0.1)
        assertEquals(42.5, kmDetail.supplementalMetrics?.elevationGainMeters!!, 1e-6)
        assertEquals(172.0, kmDetail.supplementalMetrics?.cadence?.average!!, 1e-6)
        assertEquals(176.0, kmDetail.supplementalMetrics?.cadence?.peak!!, 1e-6)
        assertEquals(CadenceUnit.stepsPerMinute, kmDetail.supplementalMetrics?.cadence?.unit)
    }

    @Test
    fun viewModelHidesEmptySectionsInsteadOfReturningZeros() {
        val start = fitbitRunStart
        val end = start.plusSeconds(1800)

        val hrOnlyRun = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Apple Watch",
            startedAt = start,
            endedAt = end,
            duration = 1800.0,
        )
        val hrOnlyDetail = CardioWorkoutDetailBuilder.build(
            workout = hrOnlyRun,
            samples = CardioWorkoutSamples(
                heartRateSamples = listOf(
                    HeartRateSample(start, 145.0),
                    HeartRateSample(start.plusSeconds(900), 158.0),
                ),
            ),
            options = CardioWorkoutDetailBuilder.Options(unit = DistanceUnit.miles, now = end),
        )
        assertNotNull(hrOnlyDetail.heartRate)
        assertNull(hrOnlyDetail.paceAndSplits)
        assertNull(hrOnlyDetail.supplementalMetrics)
        assertNull(hrOnlyDetail.route)
        assertNull(hrOnlyDetail.summary.distanceMeters)
        assertNull(hrOnlyDetail.summary.calories)
        assertEquals(
            listOf(
                CardioWorkoutDetail.SectionKind.summary,
                CardioWorkoutDetail.SectionKind.heartRate,
                CardioWorkoutDetail.SectionKind.effort,
            ),
            hrOnlyDetail.visibleSections,
        )

        val strength = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Strength training",
            activity = HealthWorkout.Activity.strength,
            source = "Apple Watch",
            startedAt = start,
            endedAt = end,
            duration = 1800.0,
        )
        val strengthDetail = CardioWorkoutDetailBuilder.build(
            workout = strength,
            samples = CardioWorkoutSamples(),
            options = CardioWorkoutDetailBuilder.Options(unit = DistanceUnit.miles, now = end),
        )
        assertNull(strengthDetail.heartRate)
        assertNull(strengthDetail.paceAndSplits)
        assertNull(strengthDetail.supplementalMetrics)
        assertNull(strengthDetail.route)
        assertNull(strengthDetail.summary.calories)
    }

    @Test
    fun twoHourOneHertzBenchmarkCompletesWellUnder500Ms() {
        val start = fitbitRunStart
        val durationSeconds = 7200.0
        val end = start.plusSeconds(7200L)

        val hrSamples = List(7200) { sec ->
            HeartRateSample(
                timestamp = start.plusSeconds(sec.toLong()),
                bpm = 120.0 + ((sec / 60) % 65).toDouble(),
            )
        }
        val distanceSamples = List(720) { i ->
            val s = start.plusSeconds(i * 10L)
            DistanceIntervalSample(
                start = s,
                end = s.plusSeconds(10L),
                meters = 29.3,
            )
        }

        val workout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Garmin",
            startedAt = start,
            endedAt = end,
            duration = durationSeconds,
            distanceMeters = 21_096.0,
            rawSource = "com.garmin.connect.mobile",
        )
        val samples = CardioWorkoutSamples(
            heartRateSamples = hrSamples,
            distanceSamples = distanceSamples,
            activeCaloriesTotalKcal = 1320.0,
        )

        val t0 = System.nanoTime()
        val detail = CardioWorkoutDetailBuilder.build(
            workout = workout,
            samples = samples,
            options = CardioWorkoutDetailBuilder.Options(
                unit = DistanceUnit.miles,
                maxHeartRate = ResolvedMaxHeartRate.resolve(ageYears = 32),
                now = end,
            ),
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        assertTrue("Expected < 500 ms for 2h 1Hz workout detail, took $elapsedMs ms", elapsedMs < 500.0)
        assertEquals(7200.0, detail.heartRate!!.zones.sumOf { it.durationSeconds }, 1e-6)
        assertTrue(detail.heartRate!!.series.size <= CardioWorkoutDetailBuilder.defaultMaxChartPoints)
        assertEquals(14, detail.paceAndSplits!!.splits.size)
    }
}
