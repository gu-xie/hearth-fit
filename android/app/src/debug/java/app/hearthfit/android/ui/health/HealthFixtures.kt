package app.hearthfit.android.ui.health

import app.hearthfit.android.ui.health.RecordedField.ActiveEnergy
import app.hearthfit.android.ui.health.RecordedField.CompletedSets
import app.hearthfit.android.ui.health.RecordedField.Distance
import app.hearthfit.android.ui.health.RecordedField.HeartRateSeries
import app.hearthfit.android.ui.health.RecordedField.Pauses

// Debug only. No Health Connect records or local training log are read or modified.
internal enum class HealthFixture {
    Normal, Low, Triage, Building, Permission, Offline, Empty, Conflict;

    fun state(): HealthViewState {
        if (this == Empty) return HealthViewState()
        val low = this == Low
        val building = this == Building
        val permission = this == Permission
        val sleepMinutes = when (this) {
            Low -> 318
            Building -> 450
            else -> 462
        }
        val history = List(if (building) 5 else 28) { index ->
            val delta = listOf(-3, 0, 2, 0, -2, 3, 0)[index % 7]
            Night(450 + delta * 6, mapOf(HrvKey("watch", HrvMethod.SDNN) to 58 + delta, HrvKey("tracker", HrvMethod.RMSSD) to 66 + delta), 53 - delta)
        }
        val day = HealthDay(
            sleep = if (permission) emptyList() else listOf(
                SleepRecord("night", "Ultra 3", -94, 408, sleepMinutes, 4, watch = true),
                SleepRecord("tracker", "Fitbit Air", -90, 406, sleepMinutes - 5, 4),
                SleepRecord("nap", "Ultra 3", 852, 880, 28, watch = true),
            ),
            hrvMs = if (permission) emptyMap() else mapOf(
                HrvKey("watch", HrvMethod.SDNN) to when (this) {
                    Low -> 44
                    Building -> 61
                    else -> 64
                },
                HrvKey("tracker", HrvMethod.RMSSD) to 71,
            ),
            restingBpm = when (this) {
                Low -> 59
                Building, Permission -> 52
                else -> 51
            },
            readinessKey = HrvKey("watch", HrvMethod.SDNN),
            components = VaultReadinessComponents(
                hrvScores = if (permission || building) emptyMap() else mapOf(HrvKey("watch", HrvMethod.SDNN) to if (low) 30 else 80),
                restingScore = if (low) 30 else 70,
                sleepScore = if (low) 67 else 97,
                readiness = if (permission || building) null else if (low) 41 else 82,
            ),
            steps = when (this) {
                Low -> 5480
                Building -> 8140
                else -> 9420
            },
            distanceKm = if (low) 4.1 else if (building) 6.3 else 7.2,
            activeKcal = if (low) 410 else if (building) 540 else 680,
            history = history,
            previousLoads = listOf(80.0, 82.0, 86.0, 88.0, 84.0, 85.0, 83.0).take(history.size),
        )
        val workouts = buildList {
            add(push)
            add(ride)
            if (this@HealthFixture == Triage) addAll(listOf(cycling, strength))
            if (this@HealthFixture == Conflict) add(cycling.copy(conflict = offlineChoices))
        }
        return HealthViewState(day, missingPermission = permission, offline = this == Offline,
            route = WorkoutRoute(workouts))
    }
}

private val push = UnifiedWorkout("Push A", listOf(
    Recording("sets", "Hearth Fit", "52 min", 5, 52, mapOf(CompletedSets to "9 sets")),
    Recording("watch", "Ultra 3", "52 min", 5, 52,
        mapOf(HeartRateSeries to "124 bpm avg", ActiveEnergy to "312 kcal", Pauses to "2 pauses"), watch = true),
))
private val ride = UnifiedWorkout("30 min HIIT Ride", listOf(
    Recording("bike", "Peloton", "30 min", 6, 30,
        mapOf(HeartRateSeries to "154 bpm avg", Distance to "14.8 km", ActiveEnergy to "368 kcal")),
    Recording("pixel", "Pixel", "30 min", 3, 30, mapOf(Distance to "14.7 km", ActiveEnergy to "364 kcal")),
))
private val cycling = UnifiedWorkout("Indoor Cycling", listOf(
    ride.primary.copy(id = "cycle-bike", summary = "07:12–07:42", startMinute = 432),
    Recording("cycle-watch", "Ultra 3", "07:30–07:58", 4, 28,
        mapOf(HeartRateSeries to "152 bpm avg", ActiveEnergy to "305 kcal"), watch = true, startMinute = 450),
), needsReview = true, reason = "Start times differ by 18 minutes")
private val strength = UnifiedWorkout("Core & Strength", listOf(
    Recording("core-sets", "Hearth Fit", "17:05–17:50", 5, 45, mapOf(CompletedSets to "8 sets")),
    Recording("core-pixel", "Pixel", "17:10–17:48", 2, 38, mapOf(ActiveEnergy to "192 kcal")),
), needsReview = true, reason = "Core training and strength require review")
private val offlineChoices = Conflict(listOf(
    DeviceChoice("iPhone", "08:10", Decision.Merge("cycle-bike")),
    DeviceChoice("Pixel", "08:24", Decision.Separate),
))

internal val syntheticVault = VaultHealthRepository { from, through ->
    generateSequence(from) { it.plusDays(1) }.takeWhile { it <= through }.associateWith {
        val offset = it.dayOfYear % 7
        VaultTrendDay(76 + offset, 440 + offset, 84.0 + offset,
            mapOf(HrvKey("watch", HrvMethod.SDNN) to 58 + offset, HrvKey("tracker", HrvMethod.RMSSD) to 66 + offset),
            53 - offset, 8000 + offset * 100, 6.0 + offset / 10.0, 620 + offset)
    }
}
