import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class StubMorningClient: MorningNotificationClient {
    var status: MorningNotificationAuthorization
    var grantOnRequest: Bool
    var scheduledPayloads: [MorningNotificationPayload] = []

    init(status: MorningNotificationAuthorization = .notDetermined, grantOnRequest: Bool = true) {
        self.status = status
        self.grantOnRequest = grantOnRequest
    }

    func authorizationStatus() async -> MorningNotificationAuthorization { status }

    func requestAuthorization() async -> Bool {
        status = grantOnRequest ? .authorized : .denied
        return grantOnRequest
    }

    func schedule(_ payload: MorningNotificationPayload) async throws {
        scheduledPayloads.append(payload)
    }

    func cancel() async {}
}

@MainActor
struct TodayV5StoreTests {
    private func makeStore(
        file: LocalLog? = nil,
        now: @escaping () -> Date = { .now },
        setupGym: Bool = true
    ) -> WorkoutStore {
        let logFile = file ?? LocalLog(
            url: FileManager.default.temporaryDirectory
                .appendingPathComponent("today-v5-tests-\(UUID().uuidString).json")
        )
        let store = WorkoutStore(file: logFile, now: now)
        if setupGym {
            var setup = TrainingSetup(log: store.log)
            setup.days = 3
            setup.goal = .balanced
            setup.minutes = 45
            setup.gym = Gym(name: "Full gym", equipment: Set(Equipment.allCases), unit: .lb)
            _ = store.finishSetup(setup)
        }
        return store
    }

    @Test("Lighter plan from Health only applies on low readiness for unstarted today plan and undoes cleanly")
    func lighterPlanSwapAndUndo() {
        let store = makeStore()
        let today = store.coachDate
        #expect(store.canUseLighterPlan(readiness: 41, day: today))
        #expect(!store.canUseLighterPlan(readiness: 82, day: today))
        #expect(!store.canUseLighterPlan(readiness: nil, day: today))

        let originalSplit = store.split
        let originalExercises = store.exercises

        let applied = store.useLighterPlan(readiness: 41, day: today)
        #expect(applied)
        #expect(store.split == .light)
        #expect(!store.canUseLighterPlan(readiness: 41, day: today))
        #expect(store.canUndoLighterPlan)

        let undone = store.undoLighterPlan()
        #expect(undone)
        #expect(store.split == originalSplit)
        #expect(store.exercises == originalExercises)
        #expect(store.canUseLighterPlan(readiness: 41, day: today))
    }

    @Test("Lighter plan from Health refuses customized drafts, manual picks, active workouts, and future days")
    func lighterPlanGuards() {
        let customized = makeStore()
        if let first = customized.exercises.first {
            customized.toggleHold(first)
        }
        #expect(!customized.canUseLighterPlan(readiness: 41, day: customized.coachDate))
        #expect(!customized.useLighterPlan(readiness: 41, day: customized.coachDate))

        let manual = makeStore()
        manual.switchTo(.legs)
        #expect(!manual.canUseLighterPlan(readiness: 41, day: manual.coachDate))
        #expect(!manual.useLighterPlan(readiness: 41, day: manual.coachDate))

        let active = makeStore()
        active.start()
        #expect(active.log.active != nil)
        #expect(!active.canUseLighterPlan(readiness: 41, day: active.coachDate))
        #expect(!active.useLighterPlan(readiness: 41, day: active.coachDate))

        let future = makeStore()
        let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: future.coachDate)!
        #expect(!future.canUseLighterPlan(readiness: 41, day: tomorrow))
        #expect(!future.useLighterPlan(readiness: 41, day: tomorrow))
    }

    @Test("canMixUnpinnedLifts disables when all exercises are pinned and re-enables on release")
    func mixUnpinnedGuard() {
        let store = makeStore()
        #expect(!store.exercises.isEmpty)
        #expect(store.canMixUnpinnedLifts)

        for exercise in store.exercises {
            store.toggleHold(exercise)
        }
        #expect(!store.canMixUnpinnedLifts)

        if let first = store.exercises.first {
            store.toggleHold(first)
        }
        #expect(store.canMixUnpinnedLifts)
    }

    @Test("Cardio and Rest persist in TrainingLog JSON across reloads and sync, expire next day, and clear on strength split")
    func cardioAndRestPersistExpireClearAndSync() throws {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("today-v5-day-override-\(UUID().uuidString).json")
        let logFile = LocalLog(url: url)
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone.current
        let dayOne = calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 8))!
        let dayTwo = calendar.date(from: DateComponents(year: 2026, month: 6, day: 16, hour: 8))!

        let store = makeStore(file: logFile, now: { dayOne })
        #expect(store.activeDayPlanOverride == nil)

        // Select Cardio -> persists in TrainingLog JSON + matches cross-platform schema
        #expect(store.selectDayPlan(.cardio))
        #expect(store.activeDayPlanOverride == .cardio)
        #expect(store.realPlanTitle == "Cardio")
        #expect(store.realPlanTitle?.contains("30-min Tempo Run") == false)
        #expect(store.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))
        #expect(!store.canUseLighterPlan(readiness: 41, day: dayOne))
        #expect(!store.canMixUnpinnedLifts)

        // Survives reload from disk and JSON export/import round-trip
        let reloadedSameDay = WorkoutStore(file: logFile, now: { dayOne })
        #expect(reloadedSameDay.activeDayPlanOverride == .cardio)
        #expect(reloadedSameDay.realPlanTitle == "Cardio")

        let encoded = try Data(contentsOf: url)
        let rawJSON = String(decoding: encoded, as: UTF8.self)
        #expect(rawJSON.contains("\"dayPlanOverride\""))
        #expect(rawJSON.contains("\"cardio\""))
        #expect(rawJSON.contains("\"2026-06-15\""))
        let preview = try LogImportPreview.inspect(encoded, now: dayOne)
        #expect(preview.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))

        // Expires automatically on the next calendar day
        let nextDayStore = WorkoutStore(file: logFile, now: { dayTwo })
        #expect(nextDayStore.activeDayPlanOverride == nil)

        // Rest persists and clears when switching back to a strength split
        #expect(reloadedSameDay.selectDayPlan(.rest))
        #expect(reloadedSameDay.activeDayPlanOverride == .rest)
        #expect(reloadedSameDay.realPlanTitle == "Rest Day")

        let reloadedRest = WorkoutStore(file: logFile, now: { dayOne })
        #expect(reloadedRest.activeDayPlanOverride == .rest)

        reloadedRest.switchTo(.pull)
        #expect(reloadedRest.activeDayPlanOverride == nil)
        #expect(reloadedRest.log.dayPlanOverride == nil)
        let reloadedAfterStrength = WorkoutStore(file: logFile, now: { dayOne })
        #expect(reloadedAfterStrength.activeDayPlanOverride == nil)
        #expect(reloadedAfterStrength.log.dayPlanOverride == nil)
    }

    @Test("Release HealthV5Store shows first-morning reminder prompt until handled and persists across reloads")
    func releaseFirstMorningReminderPromptPersistence() async {
        let suiteName = "today-v5-reminder-test-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        // First launch: prompt visible before user handles it
        let firstLaunch = HealthV5Store(defaults: defaults)
        #expect(firstLaunch.reminderPromptVisible)
        #expect(!firstLaunch.reminderEnabled)

        // Second launch without handling: prompt stays visible
        let secondLaunch = HealthV5Store(defaults: defaults)
        #expect(secondLaunch.reminderPromptVisible)

        // Dismiss ("Not now"): hidden now and stays hidden on reload
        secondLaunch.dismissReminderPrompt()
        #expect(!secondLaunch.reminderPromptVisible)
        let afterDismiss = HealthV5Store(defaults: defaults)
        #expect(!afterDismiss.reminderPromptVisible)

        // Separate fresh suite: Enable reminder persists handled + enabled + backup time
        let suite2 = "today-v5-reminder-enable-\(UUID().uuidString)"
        let defaults2 = UserDefaults(suiteName: suite2)!
        defer { defaults2.removePersistentDomain(forName: suite2) }

        let enableStore = HealthV5Store(defaults: defaults2)
        #expect(enableStore.reminderPromptVisible)
        enableStore.reminderBackupTime = .t730
        let scheduler = MorningNotificationScheduler(client: StubMorningClient())
        let enabled = await enableStore.enableMorningReminder(using: scheduler)
        #expect(enabled)
        #expect(!enableStore.reminderPromptVisible)
        #expect(enableStore.reminderEnabled)

        let afterEnableReload = HealthV5Store(defaults: defaults2)
        #expect(!afterEnableReload.reminderPromptVisible)
        #expect(afterEnableReload.reminderEnabled)
        #expect(afterEnableReload.reminderBackupTime == .t730)
    }

    @Test("Real plan title has no forced A suffix, planned sets come from actual lifts, and Tomorrow derives from rotation")
    func realPlanTitleSetCountAndTomorrowWithoutEstimates() {
        // Without a gym: real title, set count, and tomorrow are all nil (UI renders "—")
        let unconfigured = makeStore(setupGym: false)
        #expect(unconfigured.realPlanTitle == nil)
        #expect(unconfigured.plannedWorkingSetCount == nil)
        #expect(unconfigured.realTomorrowPlan == nil)

        // Configured 3-day Push/Pull/Legs gym
        let store = makeStore()
        #expect(store.realPlanTitle == store.split.rawValue)
        #expect(store.realPlanTitle?.hasSuffix(" A") == false)

        // Light day uses 2 working sets per lift (NOT exercises.count * 3)
        store.switchTo(.light)
        let lightSets = store.plannedWorkingSetCount
        #expect(lightSets != nil)
        #expect(lightSets == store.exercises.count * 2)
        #expect(lightSets != store.exercises.count * 3)

        // Switch back to Push: Tomorrow derives from real Pull rotation (no forced "Pull A")
        store.switchTo(.push)
        let tomorrow = store.realTomorrowPlan
        #expect(tomorrow != nil)
        #expect(tomorrow?.title == Split.pull.rawValue)
        #expect(tomorrow?.title.hasSuffix(" A") == false)
        #expect((tomorrow?.totalSets ?? 0) > 0)
        #expect((tomorrow?.durationMinutes ?? 0) > 0)
        #expect(!(tomorrow?.openingSummary?.isEmpty ?? true))

        // When Cardio override is active, Tomorrow keeps the unperformed scheduled split in rotation
        #expect(store.selectDayPlan(.cardio))
        let tomorrowOnCardio = store.realTomorrowPlan
        #expect(tomorrowOnCardio?.title == store.nextDay.rawValue)
    }

    @Test("Cardio day blocks WorkoutStore.start(), reports Cardio merge copy for routine start, and blocks HealthV5 lighter-plan swap")
    func cardioBlocksStrengthStartAndLighterPlanSwap() {
        let store = makeStore()
        #expect(store.cardioStartBlockedMessage == nil)
        #expect(store.selectDayPlan(.cardio))
        #expect(store.activeDayPlanOverride == .cardio)
        #expect(store.cardioStartBlockedMessage == "Record it on your watch or Peloton — it'll merge here")
        #expect(store.cardioStartBlockedMessage != "Check the weights for this gym.")

        // Calling store.start() on a Cardio day returns early without creating an active strength session.
        store.start()
        #expect(store.log.active == nil)
        #expect(!store.canUseLighterPlan(readiness: 41, day: store.coachDate))

        // HealthV5Store also refuses lighter-plan swap on a Cardio or Rest day.
        var lowSnapshot = HealthV5Snapshot.empty
        lowSnapshot.connection = .linked
        lowSnapshot.readiness = HealthV5ReadinessInput(finalScore: 41, recordedNights: 28)
        lowSnapshot.lighterSwap = HealthV5LighterSwapState(isTodayAutoGeneratedUnstartedPlan: true)
        let healthStore = HealthV5Store(snapshot: lowSnapshot)
        #expect(!healthStore.applyLighterPlanSwap(dayPlanOverride: .cardio))
        #expect(!healthStore.applyLighterPlanSwap(dayPlanOverride: .rest))
        #expect(!healthStore.snapshot.lighterSwap.isApplied)

        // Switching back to a strength split clears Cardio and allows starting again.
        store.switchTo(.push)
        #expect(store.activeDayPlanOverride == nil)
        #expect(store.cardioStartBlockedMessage == nil)
        store.start()
        #expect(store.log.active != nil)
    }

    @Test("realTomorrowPlan returns nil sets, duration, and opening lift (all rendered as em-dash) when any planned lift fails to build")
    func tomorrowPlanReturnsNilSetCountWhenAnyLiftFailsToBuild() throws {
        let gym = Gym(name: "Full gym", equipment: Set(Equipment.allCases), unit: .lb)
        let sampleDate = Date(timeIntervalSince1970: 1_781_568_000)
        let exercises: [Exercise] = [.barbellRow, .pullUp, .facePull]

        // All lifts build -> exact working set count, duration, and opening lift
        let fullPlan = WorkoutStore.buildTomorrowPlan(
            exercises: exercises,
            split: .pull,
            date: sampleDate,
            minutes: 45
        ) { exercise in
            let load = gym.range(for: exercise)?.minimum
            return try? PlannedLift.build(exercise, in: gym, topLoad: load, light: false)
        }
        #expect(fullPlan != nil)
        #expect((fullPlan?.totalSets ?? 0) > 0)
        #expect((fullPlan?.durationMinutes ?? 0) > 0)
        #expect(!(fullPlan?.openingSummary?.isEmpty ?? true))
        #expect(fullPlan?.formattedSetCount == "\(fullPlan!.totalSets!) sets")
        #expect(fullPlan?.formattedDuration == "\(fullPlan!.durationMinutes!) min")

        // One lift fails to build (returns nil) -> sets, duration, AND opening lift MUST all be nil / "—"
        let partialPlan = WorkoutStore.buildTomorrowPlan(
            exercises: exercises,
            split: .pull,
            date: sampleDate,
            minutes: 45
        ) { exercise in
            if exercise == .facePull { return nil }
            let load = gym.range(for: exercise)?.minimum
            return try? PlannedLift.build(exercise, in: gym, topLoad: load, light: false)
        }
        #expect(partialPlan != nil)
        #expect(partialPlan?.totalSets == nil)
        #expect(partialPlan?.durationMinutes == nil)
        #expect(partialPlan?.openingSummary == nil)
        #expect(partialPlan?.formattedSetCount == "—")
        #expect(partialPlan?.formattedDuration == "—")
        #expect(partialPlan?.formattedMetricsSummary == "— · —")
        #expect(partialPlan?.formattedOpeningSummary == "—")
        let label = HealthV5Accessibility.tomorrowStopLabel(
            dayName: partialPlan!.dayFullName,
            planName: partialPlan!.title,
            durationMinutes: partialPlan!.durationMinutes,
            totalSets: partialPlan!.totalSets,
            openingSummary: partialPlan!.openingSummary
        )
        #expect(label.contains("duration unavailable"))
        #expect(label.contains("sets unavailable"))
        #expect(label.contains("Opening lift unavailable."))
    }

    @Test("Post-workout summary gating requires an actual completed workout")
    func postWorkoutSummaryGatingRequiresCompletedWorkout() throws {
        // 1. Fresh store has no completed workout today
        let store = makeStore()
        #expect(store.lastCompletedWorkout == nil)
        #expect(!HealthV5Snapshot.empty.hasRecordedCompletedWorkout)
        #expect(!HealthV5Snapshot.empty.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: false,
            hasLocalCompletedWorkout: false
        ))
        // Even if showingPostWorkoutSummary is forced on an empty snapshot, never treat empty as completed
        #expect(!HealthV5Snapshot.empty.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: true,
            hasLocalCompletedWorkout: false
        ))

        // 2. Discarding an active workout with 0 logged sets does NOT count as completed
        store.start()
        #expect(store.log.active != nil)
        store.end(showSummary: false)
        #expect(store.lastCompletedWorkout == nil)

        // 3. Real local completed workout (with logged work) unlocks summary even on empty HealthV5 snapshot
        store.start()
        let firstSet = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(firstSet, load: firstSet.target.load, reps: firstSet.target.reps) })
        store.end(showSummary: false)
        #expect(store.log.active == nil)
        #expect(store.lastCompletedWorkout != nil)
        #expect(HealthV5Snapshot.empty.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: false,
            hasLocalCompletedWorkout: store.lastCompletedWorkout != nil
        ))

        #if DEBUG
        // 3. Morning planned normal fixture is NOT completed yet
        let normal = HealthV5DebugFixtures.snapshot(for: .normal)
        #expect(!normal.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: false,
            hasLocalCompletedWorkout: false
        ))
        // Evening mode, explicit post-workout route, or two-workouts fixture ARE completed
        #expect(normal.hasCompletedWorkoutForTodaySummary(
            dayMode: .evening,
            showingPostWorkoutSummary: false,
            hasLocalCompletedWorkout: false
        ))
        #expect(normal.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: true,
            hasLocalCompletedWorkout: false
        ))
        let twoWorkouts = HealthV5DebugFixtures.snapshot(for: .edgeTwoWorkouts)
        #expect(twoWorkouts.hasCompletedWorkoutForTodaySummary(
            dayMode: .morning,
            showingPostWorkoutSummary: false,
            hasLocalCompletedWorkout: false
        ))
        #endif
    }
}

extension TodayV5StoreTests {
    @Test("Start sheet follows today's strength plan and excludes off days and external cardio")
    func workoutStartRouting() {
        let store = makeStore()
        let health = HealthV5Store(snapshot: .empty)
        #expect(store.plannedWorkoutTitle(for: health) == store.split.rawValue)
        #expect(store.selectDayPlan(.rest))
        #expect(store.plannedWorkoutTitle(for: health) == nil)
        #expect(store.selectDayPlan(.cardio))
        #expect(store.plannedWorkoutTitle(for: health) == nil)
        #expect(store.clearDayPlanOverride())
        health.snapshot.isScheduledDayOff = true
        #expect(store.plannedWorkoutTitle(for: health) == nil)
        #expect(store.log.active == nil)
    }

    @Test("An empty workout requires valid selections and never replaces an active session")
    func workoutStartCustom() throws {
        let store = makeStore()
        let initial = store.exercises
        store.startCustomWorkout([], weights: [:])
        store.startCustomWorkout([.pushUp, .pushUp], weights: [:])
        store.startCustomWorkout([.benchPress], weights: [:])
        #expect(store.log.active == nil)
        #expect(store.exercises == initial)
        let tapped = store.coachDate.addingTimeInterval(-50)
        store.startCustomWorkout([.pushUp, .squat], weights: [:], startedAt: tapped)
        let session = try #require(store.log.active)
        #expect(session.startedAt == tapped)
        #expect(session.plan.lifts.map(\.exercise) == [.pushUp, .squat])
        #expect(session.completed.isEmpty)
        store.startCustomWorkout([.crunch], weights: [:])
        store.start()
        #expect(store.log.active == session)
        #expect(store.exercises == initial)
        #expect(session.plan.isCustom == true)
        let first = try #require(session.next)
        #expect(store.save { try $0.record(first, load: 0, reps: 10) })
        store.end()
        #expect(store.plannedWorkoutTitle(for: HealthV5Store(snapshot: .empty)) == nil)
    }
}
