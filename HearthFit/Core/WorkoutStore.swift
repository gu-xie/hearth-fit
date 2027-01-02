import Foundation
import Observation

/// Drafts stay in memory. Starting freezes an exact plan, including the gym,
/// so later profile edits cannot reinterpret the weights in a saved session.
@MainActor @Observable
final class WorkoutStore {
    private let file: LocalLog
    private let now: () -> Date
    let health: HealthSync
    weak var pairedHistory: VaultHistoryStore?
    var displayWorkouts: [HealthWorkout] { pairedHistory?.workouts ?? health.workouts }
    func displayWorkout(_ id: UUID) -> HealthWorkout? {
        let resolved = pairedHistory?.selection(id) ?? id
        return displayWorkouts.first { $0.id == resolved }
    }
    var displayLog: TrainingLog {
        guard let pairedHistory else { return log }
        var copy = log
        copy.replaceSyncedSessions(active: log.active, history: pairedHistory.sessions)
        return copy
    }
    let restActivity: RestActivityCoordinator
    let restAlerts: RestAlertCoordinator
    var logURL: URL { file.url }
    private(set) var log = TrainingLog()
    private(set) var loadFailed = false
    private(set) var split: Split = .full
    private(set) var isReplay = false
    private(set) var activeRoutineName: String?
    private var replaySourceID: UUID?
    private var priorGym: (id: UUID, original: SavedRoutine, adapted: SavedRoutine)?
    private var routineSets: [Exercise: [SetTarget]] = [:]
    private var routineUnconfirmed: Set<Exercise> = []
    private(set) var draftSupersets: [Exercise: UUID] = [:]
    private(set) var completedSummarySessionID: UUID?
    private(set) var minutes = 30
    private(set) var held: Set<Exercise> = []
    private(set) var exercises: [Exercise] = []
    private(set) var loads: [Exercise: Double] = [:]
    private(set) var suggestions: [Exercise: WeightSuggestion] = [:]
    private var variation = 0
    private var draftCustomized = false
    private var followsRotation = true
    private var draftSheetCount = 0
    private var pendingHealthReplan = false
    var message: String?
    /// Callback invoked whenever a local user action updates or clears today's `dayPlanOverride`.
    /// Not invoked when applying remote synced snapshots to avoid echo loops.
    var onDayPlanOverrideChange: ((DayPlanOverrideChange) -> Void)?
    /// Callback invoked synchronously right after a local user commit succeeds on disk.
    /// Not invoked when applying remote synced snapshots to avoid echo loops.
    var onTrainingLogCommitted: ((_ before: TrainingLog, _ after: TrainingLog) -> Void)?
    private var isApplyingRemoteSync = false
    private var isApplyingFreshInstallDefaults = false
    private(set) var restExpiryIssue: String?

    init(
        file: LocalLog = .application,
        healthClient: (any WorkoutHealthClient)? = nil,
        restActivityClient: (any RestActivityClient)? = nil,
        restAlertClient: (any RestAlertClient)? = nil,
        now: @escaping () -> Date = { .now }
    ) {
        self.file = file
        self.now = now
        health = HealthSync(client: healthClient)
        restActivity = RestActivityCoordinator(client: restActivityClient)
        restAlerts = RestAlertCoordinator(client: restAlertClient, now: now)
        reload()
    }

    func syncRestActivity() {
        guard !loadFailed else { return }
        let timestamp = now()
        restActivity.reconcile(session: log.active, at: timestamp)
        restAlerts.reconcile(
            session: log.active,
            enabled: log.effectiveRestAlertsEnabled,
            at: timestamp
        )
    }

    var completedSummarySession: TrainingSession? {
        completedSummarySessionID.flatMap { id in log.history.first { $0.id == id } }
    }

    /// Most recent finished workout logged on the current day, if any.
    var lastCompletedWorkout: TrainingSession? {
        if let summary = completedSummarySession {
            return summary
        }
        let today = coachDate
        return log.history
            .filter { session in
                let stamp = session.finishedAt ?? session.startedAt
                return Calendar.current.isDate(stamp, inSameDayAs: today)
            }
            .max { ($0.finishedAt ?? $0.startedAt) < ($1.finishedAt ?? $1.startedAt) }
    }

    func dismissCompletedSummary() {
        completedSummarySessionID = nil
    }

    func reload() {
        do {
            log = try file.load()
            loadFailed = false
            message = nil
            completedSummarySessionID = nil
            resetDraft()
            syncRestActivity()
        } catch {
            loadFailed = true
        }
    }

    @discardableResult
    func save(_ update: (inout TrainingLog) throws -> Void) -> Bool {
        commit(update) { message = $0 }
    }

    /// Saves onboarding v2 fresh-install defaults (Full gym, 30 min, balanced goal) marked as
    /// untouched so enrolling with an existing vault never overwrites vault data or settings.
    @discardableResult
    func applyFreshInstallDefaults() -> Bool {
        guard !loadFailed else { return false }
        guard log.selectedGymID == nil else { return true }
        isApplyingFreshInstallDefaults = true
        defer { isApplyingFreshInstallDefaults = false }
        guard save({ $0.applyFreshInstallDefaults() }) else { return false }
        resetDraft()
        return true
    }

    /// Candidate for the two-tap Today quick-log action (`+ Log a set` -> `Save set`).
    /// Never invents lifting weights: on a fresh install with no confirmed weights, falls back
    /// to a bodyweight movement (`load == 0`).
    struct QuickLogSetCandidate: Equatable, Sendable {
        let exercise: Exercise
        let load: Double
        let reps: Int
        let isBodyweight: Bool
        let isFromActiveSession: Bool
    }

    private static let preferredQuickLogBodyweightExercises: [Exercise] = [
        .pushUp, .squat, .lunge, .pikePushUp, .closeGripPushUp, .gluteBridge, .kneePushUp, .wallPushUp
    ]

    var quickLogCandidate: QuickLogSetCandidate? {
        if let active = log.active, let next = active.next {
            let load = active.preparedSet?.load ?? next.target.load
            let reps = active.preparedSet?.reps ?? next.target.reps
            let isBW = active.plan.gym.range(for: next.exercise) == nil && next.exercise.gear.isEmpty
            return QuickLogSetCandidate(
                exercise: next.exercise,
                load: load,
                reps: reps,
                isBodyweight: isBW,
                isFromActiveSession: true
            )
        }
        guard let gym = log.gym else { return nil }

        // If today's draft already has a lift with a real confirmed/suggested load (or bodyweight),
        // use the opening ready lift without ever inventing a lifting weight.
        if !needsWeights {
            for lift in exercises {
                let isWeighted = gym.range(for: lift) != nil
                if isWeighted && proposedLoad(for: lift) == nil { continue }
                if let planned = preview(lift),
                   let firstSet = planned.sets.first(where: { !$0.isWarmup }) ?? planned.sets.first {
                    return QuickLogSetCandidate(
                        exercise: lift,
                        load: firstSet.load,
                        reps: firstSet.reps,
                        isBodyweight: !isWeighted && lift.gear.isEmpty,
                        isFromActiveSession: false
                    )
                }
            }
        }

        // Fresh install (or draft with unconfirmed weights): pick a bodyweight movement (load == 0).
        let isEligibleBodyweight: (Exercise) -> Bool = { lift in
            lift.gear.isEmpty
                && gym.range(for: lift) == nil
                && gym.supports(lift)
                && self.log.preferences[lift] != .excluded
                && (self.split != .light || !lift.heavy)
        }
        let bodyweightExercise = exercises.first(where: isEligibleBodyweight)
            ?? Self.preferredQuickLogBodyweightExercises.first(where: isEligibleBodyweight)
            ?? Exercise.allCases.first(where: isEligibleBodyweight)
        guard let bw = bodyweightExercise else { return nil }
        let planned = try? PlannedLift.build(
            bw,
            in: gym,
            topLoad: 0,
            light: split == .light,
            scheme: log.loadingScheme(for: bw),
            history: log.history,
            goal: log.effectiveGoal
        )
        let firstSet = planned?.sets.first(where: { !$0.isWarmup }) ?? planned?.sets.first
        return QuickLogSetCandidate(
            exercise: bw,
            load: 0,
            reps: firstSet?.reps ?? 10,
            isBodyweight: true,
            isFromActiveSession: false
        )
    }

    /// Logs a single quick set from Today in one atomic commit.
    /// - If a workout is active, records its next set.
    /// - If no workout is active, starts a focused session for `quickLogCandidate` (a bodyweight
    ///   movement on fresh installs, or the opening prefilled lift when weights exist) and records
    ///   its first set immediately. Never invents a weight for a weighted lift, and preserves
    ///   `usesUntouchedDefaults` so later vault enrollment won't overwrite vault settings.
    @discardableResult
    func quickLogSet(reps: Int? = nil, load: Double? = nil, effort: Int? = nil) -> Bool {
        guard !loadFailed, let candidate = quickLogCandidate else { return false }
        let resolvedReps = reps ?? candidate.reps
        let resolvedLoad = load ?? candidate.load
        guard resolvedReps > 0, resolvedLoad >= 0 else { return false }
        let timestamp = now()

        if let active = log.active, let next = active.next {
            return save {
                try $0.record(next, load: resolvedLoad, reps: resolvedReps, effort: effort, at: timestamp)
            }
        }

        guard let gym = log.gym else { return false }
        let isWeighted = gym.range(for: candidate.exercise) != nil
        if isWeighted {
            guard load != nil || proposedLoad(for: candidate.exercise) != nil,
                  resolvedLoad > 0,
                  gym.allowsLoad(resolvedLoad, for: candidate.exercise) else {
                message = TrainingError.invalidLoad.errorDescription
                return false
            }
        } else if !gym.allowsLoad(resolvedLoad, for: candidate.exercise) {
            message = TrainingError.invalidLoad.errorDescription
            return false
        }

        do {
            let plannedLift = try PlannedLift.build(
                candidate.exercise,
                in: gym,
                topLoad: resolvedLoad,
                light: split == .light,
                scheme: log.loadingScheme(for: candidate.exercise),
                history: log.history,
                goal: log.effectiveGoal
            )
            let plan = WorkoutPlan(
                gym: gym,
                split: split,
                minutes: minutes,
                lifts: [plannedLift],
                isCustom: true
            )
            let succeeded = save { nextLog in
                try nextLog.begin(plan, at: timestamp)
                guard let firstPos = nextLog.active?.next else {
                    throw TrainingError.staleSet
                }
                try nextLog.record(firstPos, load: resolvedLoad, reps: resolvedReps, effort: effort, at: timestamp)
            }
            if succeeded {
                completedSummarySessionID = nil
                draftSheetCount = 0
                pendingHealthReplan = false
            }
            return succeeded
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    private func commit(_ update: (inout TrainingLog) throws -> Void, onFailure: (String) -> Void) -> Bool {
        guard !loadFailed else { return false }
        let before = log
        do {
            try file.commit(&log) { next in
                try update(&next)
                if !isApplyingRemoteSync && !isApplyingFreshInstallDefaults,
                   before.hasUntouchedDefaults,
                   next.hasUntouchedDefaults,
                   next.didCustomizeTrainingSettings(from: before) {
                    next.usesUntouchedDefaults = nil
                }
                next.ensureAllLoggedSetsHaveIDs()
            }
            if log.active?.restUntil == nil { restExpiryIssue = nil }
            syncRestActivity()
            if !isApplyingRemoteSync && !isApplyingFreshInstallDefaults {
                onTrainingLogCommitted?(before, log)
                if before.history != log.history {
                    pairedHistory?.changedSessions(before.history, log.history)
                }
            }
            return true
        } catch {
            onFailure(error.localizedDescription)
            return false
        }
    }

    @discardableResult
    func adjustRest(by deltaSeconds: Int) -> Bool {
        let timestamp = now()
        return save { $0.adjustRest(by: deltaSeconds, at: timestamp) }
    }

    @discardableResult
    func skipRest() -> Bool {
        save { $0.skipRest() }
    }

    /// Read the live deadline so an old timer tick can't clear an extension or a new rest.
    @discardableResult
    func expireRestIfNeeded() -> Bool {
        guard let deadline = log.active?.restUntil, deadline <= now() else { return false }
        // Expiration can run during launch. Keep a failed automatic save inline.
        return commit({ $0.skipRest() }) { restExpiryIssue = $0 }
    }

    func adjustRestFromIntent(by deltaSeconds: Int, sessionID: String, restToken: String) async {
        guard !loadFailed,
              let active = log.active,
              active.id.uuidString == sessionID,
              active.currentRestToken == restToken,
              adjustRest(by: deltaSeconds)
        else { return }
        await restActivity.flush()
        await restAlerts.flush()
    }

    func skipRestFromIntent(sessionID: String, restToken: String) async {
        guard !loadFailed,
              let active = log.active,
              active.id.uuidString == sessionID,
              active.currentRestToken == restToken
        else { return }
        guard save({ $0.skipRest() }) else { return }
        await restActivity.flush()
        await restAlerts.flush()
    }

    @discardableResult
    func setRestAlertsEnabled(_ enabled: Bool) -> Bool {
        save { $0.restAlertsEnabled = enabled ? nil : false }
    }

    var canRequestRestNotifications: Bool {
        log.effectiveRestAlertsEnabled && restAlerts.status == .notDetermined
    }

    // A tap on the notification control is the only way to trigger the iOS prompt.
    // Logging, adjusting a timer and foreground haptics work without it.
    func requestRestNotifications() {
        guard !loadFailed, canRequestRestNotifications else { return }
        restAlerts.reconcile(session: log.active, enabled: true, at: now(), requestPermissionIfNeeded: true)
    }

    var healthMatches: HealthMatches {
        HealthMatches(sessions: displayLog.history, imports: displayWorkouts)
    }

    /// Setup can offer the newest independent strength session. A linked
    /// record already has a local log and is reviewed from Journal instead.
    var setupStrengthWorkout: HealthWorkout? {
        guard health.reviewIssue == nil, !recoveryActivities.isEmpty else { return nil }
        return healthMatches.standalone.lazy.filter { $0.activity == .strength }
            .max { $0.endedAt < $1.endedAt }
    }

    @discardableResult
    func reviewSession(_ id: UUID, review: WorkoutReview?) -> Bool {
        guard save({ try $0.setReview(review, for: id) }) else { return false }
        if log.active == nil, !isReplay { updateSuggestions() }
        replanForHealth()
        return true
    }

    var fitnessReminder: Bool { health.available && log.health?.remindToTrack != false }

    var recoveryActivities: [HealthWorkout] {
        if let pairedHistory {
            return ReplicaSelection(pairedHistory.projection, screen: .muscles, through: now(),
                                    sessions: pairedHistory.sessions, workouts: pairedHistory.workouts).workouts
        }
        guard let settings = log.health, settings.importWorkouts, settings.useForRecovery,
              health.readingIssue == nil else { return [] }
        return health.workouts
    }

    func rotation(for method: TrainingMethod) -> TrainingRotation? {
        log.reviewedRotation(for: method, at: now(), including: recoveryActivities)
    }

    func nextDay(for method: TrainingMethod) -> Split {
        rotation(for: method)?.next ?? log.nextDay(for: method)
    }

    var nextDay: Split { nextDay(for: log.method) }

    var hasCustomizedDraft: Bool {
        draftCustomized || isReplay || !held.isEmpty || !loads.isEmpty || variation != 0
    }

    /// A late query must never rewrite a replay, manual swap, confirmed
    /// weight, mixed plan, an in-progress session, or an open editing sheet.
    var canReplanForHealth: Bool {
        log.active == nil && !hasCustomizedDraft && draftSheetCount == 0
    }

    func beginDraftSheet() {
        draftSheetCount += 1
    }

    func endDraftSheet() {
        draftSheetCount = max(0, draftSheetCount - 1)
        if draftSheetCount == 0 && pendingHealthReplan {
            pendingHealthReplan = false
            replanForHealth()
        }
    }

    func replanForHealth() {
        guard log.active == nil && !hasCustomizedDraft else { return }
        if draftSheetCount > 0 {
            pendingHealthReplan = true
            return
        }
        if followsRotation {
            let day = nextDay
            if day != split {
                split = day
                refresh()
                return
            }
        }
        let target = plannedLineup
        if target != exercises { refresh() }
    }

    var planner: Planner? {
        guard let gym = log.gym else { return nil }
        return log.planner(for: gym, split: split, minutes: minutes, at: now(), including: recoveryActivities)
    }

    func setupPlan(for setup: TrainingSetup) -> SetupPlan? {
        SetupPlan(setup: setup, log: log, date: now(), activities: recoveryActivities)
    }

    @discardableResult
    func finishSetup(_ setup: TrainingSetup) -> Bool {
        guard save({ try setup.apply(to: &$0) }) else { return false }
        resetDraft()
        return true
    }

    @discardableResult
    func setTrainingDays(_ days: Int) -> Bool {
        let previous = log.method
        guard save({ try $0.setTrainingDays(days) }) else { return false }
        if log.method != previous { resumeRotation() }
        return true
    }

    var strengthScores: StrengthScores {
        StrengthAnalytics.scores(from: displayLog.history, unit: log.gym?.unit ?? .lb)
    }

    func recap(for session: TrainingSession) -> SessionRecap {
        SessionRecap.build(for: session, in: log, at: now())
    }

    @discardableResult
    func setRecoveryOverride(_ value: Int?, for muscle: Muscle) -> Bool {
        guard save({ $0.setRecoveryOverride(value, for: muscle, at: now()) }) else { return false }
        replanForHealth()
        return true
    }

    @discardableResult
    func setVariability(_ value: GenerationVariability) -> Bool {
        guard save({ $0.variability = value == .balanced ? nil : value }) else { return false }
        if log.active == nil && !isReplay && !draftCustomized {
            refresh()
        }
        return true
    }

    @discardableResult
    func setAnchorHeavyBarbellFirst(_ enabled: Bool) -> Bool {
        guard save({ $0.anchorHeavyBarbellFirst = enabled ? nil : false }) else { return false }
        if log.active == nil && !isReplay && !draftCustomized {
            refresh()
        }
        return true
    }

    /// Show this session and the days that will follow it if it's saved.
    /// A replay or a lighter day sits in front of the regular rotation.
    var upcomingDays: [Split] {
        let current = log.active?.plan.split ?? split
        let extra = (log.active?.plan.isReplay ?? isReplay) || current.method != log.method
        var day = extra ? nextDay : current
        var days: [Split] = extra ? [current] : []
        for _ in log.method.days {
            days.append(day)
            day = log.method.after(day)
        }
        return days
    }

    /// The Start button confirms only the values shown on Today. Never
    /// infer added bodyweight loads, fill gaps in replays or override edits.
    func proposedLoad(for lift: Exercise) -> Double? {
        if let edited = loads[lift] { return edited }
        guard log.startWithSuggestions == true, !isReplay, routineSets[lift] == nil, log.gym?.range(for: lift) != nil else { return nil }
        return suggestions[lift]?.load
    }

    var needsWeights: Bool {
        guard let gym = log.gym else { return false }
        return exercises.contains { gym.range(for: $0) != nil && proposedLoad(for: $0) == nil }
    }

    var savedRoutines: [SavedRoutine] { log.savedRoutines }

    var canSaveCurrentDraftAsRoutine: Bool {
        log.gym != nil && !exercises.isEmpty
    }

    func preview(_ exercise: Exercise) -> PlannedLift? {
        preview(exercise, includeHeroWarmup: true)
    }

    private func preview(_ exercise: Exercise, includeHeroWarmup: Bool) -> PlannedLift? {
        guard let gym = log.gym else { return nil }
        let heroWarmup = includeHeroWarmup && Planner.usesDumbbellHeroWarmup(exercise, in: exercises, split: split)
        if let custom = routineSets[exercise] {
            guard gym.supports(exercise), split != .light || !exercise.heavy else { return nil }
            let requestedScheme = routineUnconfirmed.contains(exercise) ? log.loadingScheme(for: exercise) : nil
            if let range = gym.range(for: exercise) {
                guard let top = loads[exercise], range.contains(top) else { return nil }
                return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                    custom, for: exercise, to: top, in: gym, scheme: requestedScheme,
                    heroWarmup: heroWarmup
                ))
            }
            let top = loads[exercise] ?? (custom.filter { !$0.isWarmup }.map(\.load).max() ?? 0)
            return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                custom, for: exercise, to: top, in: gym, scheme: requestedScheme,
                heroWarmup: heroWarmup
            ))
        }
        return try? PlannedLift.build(
            exercise, in: gym, topLoad: proposedLoad(for: exercise), light: split == .light,
            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
            heroWarmup: heroWarmup
        )
    }

    func preview(_ exercise: Exercise, topLoad: Double) -> PlannedLift? {
        guard let gym = log.gym, gym.supports(exercise), split != .light || !exercise.heavy else { return nil }
        if let custom = routineSets[exercise] {
            if !gym.allowsLoad(topLoad, for: exercise) { return nil }
            let requestedScheme = routineUnconfirmed.contains(exercise) ? log.loadingScheme(for: exercise) : nil
            return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                custom, for: exercise, to: topLoad, in: gym, scheme: requestedScheme,
                heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: exercises, split: split)
            ))
        }
        return try? PlannedLift.build(
            exercise, in: gym, topLoad: topLoad, light: split == .light,
            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
            heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: exercises, split: split)
        )
    }

    private var draftLifts: [PlannedLift] {
        guard let gym = log.gym else { return [] }
        return exercises.compactMap { lift -> PlannedLift? in
            if let exact = preview(lift) { return exact }
            guard let range = gym.range(for: lift) else { return nil }
            // Reserve a full ramp while the weight is unknown. This value is
            // used for time only and is never a suggested or confirmed load.
            let estimate = suggestions[lift]?.load ?? range.load(at: range.lastIndex)
            if let custom = routineSets[lift] {
                let requestedScheme = routineUnconfirmed.contains(lift) ? log.loadingScheme(for: lift) : nil
                return PlannedLift(exercise: lift, sets: PlannedLift.retarget(
                    custom, for: lift, to: estimate, in: gym, scheme: requestedScheme,
                    heroWarmup: Planner.usesDumbbellHeroWarmup(lift, in: exercises, split: split)
                ))
            }
            return try? PlannedLift.build(
                lift, in: gym, topLoad: estimate, light: split == .light,
                scheme: log.loadingScheme(for: lift), history: log.history, goal: log.effectiveGoal,
                heroWarmup: Planner.usesDumbbellHeroWarmup(lift, in: exercises, split: split)
            )
        }
    }

    var timing: WorkoutTiming? {
        guard log.gym != nil, !exercises.isEmpty else { return nil }
        return WorkoutTiming(lifts: draftLifts, minutes: minutes)
    }

    func movementRoutine(focus: Exercise? = nil) -> MovementRoutine? {
        guard let gym = log.gym else { return nil }
        let unresolved = Set(exercises.filter {
            gym.range(for: $0) != nil && loads[$0] == nil && suggestions[$0]?.load == nil
        })
        return MovementRoutine(lifts: draftLifts, split: split, minutes: minutes, focus: focus,
                               unit: gym.unit, unresolved: unresolved)
    }

    @discardableResult
    func setStrengthProfile(_ profile: StrengthProfile?) -> Bool {
        guard save({ $0.strengthProfile = profile?.normalized }) else { return false }
        updateSuggestions()
        return true
    }

    private static func hasSameCapabilities(_ lhs: Gym, _ rhs: Gym) -> Bool {
        var normalized = lhs
        normalized.id = rhs.id
        normalized.name = rhs.name
        return normalized == rhs
    }

    /// Capture today's actual edits, including pins and supersets. No gym or
    /// workout state changes while the lifter reviews the proposed lineup.
    func gymChange(to gym: Gym) -> GymChange? {
        guard let current = log.gym, log.active == nil, hasCustomizedDraft,
              current.id != gym.id || !Self.hasSameCapabilities(current, gym),
              let draft = draftRoutine(name: activeRoutineName ?? split.rawValue)
        else { return nil }
        var proposal = draft
        // A return trip can restore the original lineup. Never discard edits made
        // since adapting it, and keep any new time limit.
        if let priorGym, priorGym.id == gym.id, current.id != gym.id, draft.hasSameLineup(as: priorGym.adapted) {
            proposal = priorGym.original
            proposal.minutes = minutes
        } else if let replaySourceID, let session = log.history.first(where: { $0.id == replaySourceID }),
           session.plan.gym.unit == current.unit {
            // A partial Journal replay can regain missing superset partners.
            let original = SessionReplay(session: session, gym: current, preferences: log.preferences)
            let restored = SessionReplay(session: session, gym: gym, preferences: log.preferences)
            if exercises == original.exercises, Set(exercises).isStrictSubset(of: Set(restored.exercises)) {
                let performed = SavedRoutine.from(name: draft.name, session: session)
                proposal.lifts = restored.exercises.compactMap { exercise in
                    var row = draft.lifts.first { $0.exercise == exercise }
                        ?? performed.lifts.first { $0.exercise == exercise }
                    row?.supersetID = restored.supersetIDs[exercise]
                    return row
                }
            }
        }
        return GymChange(source: current, target: gym, original: draft, draft: proposal, recovery: recoverySnapshot())
    }

    @discardableResult
    func choose(_ gym: Gym) -> Bool {
        let previous = log.gym
        let sameGym = previous?.id == gym.id && previous?.unit == gym.unit
        let unchanged = sameGym && previous.map { Self.hasSameCapabilities($0, gym) } == true
        // A replay must go through the change preview, never fall back to the rotation.
        guard log.active == nil, !isReplay || unchanged, save({ try $0.saveGym(gym) }) else { return false }
        if unchanged { return true }
        loads = sameGym ? loads.filter { gym.supports($0.key) && gym.allowsLoad($0.value, for: $0.key) } : [:]
        draftCustomized = !loads.isEmpty
        refresh()
        return true
    }

    @discardableResult
    func chooseMethod(_ value: TrainingMethod) -> Bool {
        guard log.active == nil, save({ $0.chooseMethod(value) }) else { return false }
        resumeRotation()
        return true
    }

    private struct LighterSwap {
        let day: Date
        let split: Split
        let lifts: [Exercise]
        let minutes: Int
    }

    private var lighterSwap: LighterSwap?

    var activeDayPlanOverride: DayPlanKind? {
        guard let override = log.dayPlanOverride,
              override.date == DayPlanOverride.dateKey(for: now()) else {
            return nil
        }
        return override.kind
    }

    @discardableResult
    func selectDayPlan(_ kind: DayPlanKind) -> Bool {
        guard !loadFailed, log.active == nil else { return false }
        let override = DayPlanOverride(date: DayPlanOverride.dateKey(for: now()), kind: kind)
        guard save({ $0.dayPlanOverride = override }) else { return false }
        lighterSwap = nil
        onDayPlanOverrideChange?(.upsert(override))
        return true
    }

    @discardableResult
    func clearDayPlanOverride() -> Bool {
        guard let previous = log.dayPlanOverride else { return true }
        guard save({ $0.dayPlanOverride = nil }) else { return false }
        if previous.date == DayPlanOverride.dateKey(for: now()) {
            onDayPlanOverrideChange?(.clear(date: previous.date))
        }
        return true
    }

    @discardableResult
    func recordTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: TriageDecisionKind
    ) -> Bool {
        let entry = TriageDecisionEntry(
            iosWorkoutId: iosWorkoutId,
            androidWorkoutId: androidWorkoutId,
            decision: decision
        )
        guard entry.isValid else { return false }
        return save { try $0.setTriageDecision(entry) }
    }

    func triageDecision(iosWorkoutId: String, androidWorkoutId: String) -> TriageDecisionKind? {
        log.triageDecisions?["\(iosWorkoutId)::\(androidWorkoutId)"]?.decision
    }

    func triageDecision(pairKey: String) -> TriageDecisionEntry? {
        log.triageDecisions?[pairKey]
    }

    /// Applies day-plan override records and tombstones from a decrypted Vault training sync pull payload.
    /// Does not emit `onDayPlanOverrideChange` so pulled state never echoes back to the Vault.
    @discardableResult
    func applySyncedDayPlanPull(
        _ payload: TrainingSyncPullPayload,
        knownDateRevisions: [String: Int64] = [:],
        skipDates: Set<String> = []
    ) throws -> [String: Int64] {
        guard payload.currentRevision >= payload.sinceRevision else {
            throw ReplicaError.invalid
        }

        enum ResolvedState {
            case live(kind: DayPlanKind, revision: Int64)
            case tombstoned(revision: Int64)

            var revision: Int64 {
                switch self {
                case .live(_, let rev), .tombstoned(let rev): rev
                }
            }
        }

        var resolvedByDate: [String: ResolvedState] = [:]

        for record in payload.dayPlanOverrides {
            guard DayPlanOverride.isValidDateKey(record.date),
                  record.revision > 0,
                  record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            if let existing = resolvedByDate[record.date] {
                if record.revision > existing.revision {
                    resolvedByDate[record.date] = .live(kind: record.kind, revision: record.revision)
                }
            } else {
                resolvedByDate[record.date] = .live(kind: record.kind, revision: record.revision)
            }
        }

        for marker in payload.tombstones where marker.entityType == "day_plan_override" {
            guard DayPlanOverride.isValidDateKey(marker.entityId),
                  marker.deletedRevision > 0,
                  marker.deletedRevision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            if let existing = resolvedByDate[marker.entityId] {
                // Tombstone wins same-revision or newer ties.
                if marker.deletedRevision >= existing.revision {
                    resolvedByDate[marker.entityId] = .tombstoned(revision: marker.deletedRevision)
                }
            } else {
                resolvedByDate[marker.entityId] = .tombstoned(revision: marker.deletedRevision)
            }
        }

        let todayKey = DayPlanOverride.dateKey(for: now())
        if !loadFailed {
            if let todayState = resolvedByDate[todayKey], !skipDates.contains(todayKey) {
                let knownRev = knownDateRevisions[todayKey] ?? 0
                if todayState.revision >= knownRev {
                    switch todayState {
                    case .live(let kind, _):
                        let incoming = DayPlanOverride(date: todayKey, kind: kind)
                        if log.dayPlanOverride != incoming {
                            _ = save { $0.dayPlanOverride = incoming }
                        }
                        lighterSwap = nil
                    case .tombstoned:
                        if log.dayPlanOverride?.date == todayKey {
                            _ = save { $0.dayPlanOverride = nil }
                        }
                    }
                }
            } else if let existingDate = log.dayPlanOverride?.date,
                      existingDate != todayKey,
                      !skipDates.contains(existingDate),
                      case .tombstoned(let deletedRev) = resolvedByDate[existingDate],
                      deletedRev >= (knownDateRevisions[existingDate] ?? 0) {
                _ = save { $0.dayPlanOverride = nil }
            }
        }

        return resolvedByDate.mapValues(\.revision)
    }

    @discardableResult
    func applySyncedDayPlanPull(data: Data) throws -> Int64 {
        let payload = try JSONDecoder().decode(TrainingSyncPullPayload.self, from: data)
        _ = try applySyncedDayPlanPull(payload)
        return payload.currentRevision
    }

    /// Applies a full decrypted Vault training sync pull payload (`gyms`, `routines`, `workouts`,
    /// `sets` unioned by stable `set.id`, `reviews`, `preferences`, `day_plan_overrides`, and
    /// `tombstones`) without emitting local commit hooks (`isApplyingRemoteSync = true`).
    @discardableResult
    func applySyncedTrainingPull(
        _ payload: TrainingSyncPullPayload,
        knownEntityRevisions: [String: Int64] = [:],
        skipEntityKeys: Set<String> = []
    ) throws -> [String: Int64] {
        guard payload.currentRevision >= payload.sinceRevision else {
            throw ReplicaError.invalid
        }

        isApplyingRemoteSync = true
        defer { isApplyingRemoteSync = false }

        var updatedRevisions: [String: Int64] = [:]

        // 1. Apply day-plan overrides & tombstones via the existing validated path.
        let knownDayPlanRevs: [String: Int64] = Dictionary(
            uniqueKeysWithValues: knownEntityRevisions.compactMap { key, rev in
                guard key.hasPrefix("day_plan_override:") else { return nil }
                return (String(key.dropFirst("day_plan_override:".count)), rev)
            }
        )
        let skipDayPlanDates: Set<String> = Set(
            skipEntityKeys.compactMap { key in
                guard key.hasPrefix("day_plan_override:") else { return nil }
                return String(key.dropFirst("day_plan_override:".count))
            }
        )
        let dayPlanRevs = try applySyncedDayPlanPull(
            payload,
            knownDateRevisions: knownDayPlanRevs,
            skipDates: skipDayPlanDates
        )
        for (date, rev) in dayPlanRevs {
            updatedRevisions["day_plan_override:\(date)"] = rev
        }

        // Index tombstones by entity_key for non-day-plan entities (retaining highest deleted_revision & snapshot).
        var tombstonesByKey: [String: SyncedTombstoneRecord] = [:]
        var tombstoneRevisionsByKey: [String: Int64] = [:]
        for marker in payload.tombstones {
            guard marker.deletedRevision > 0, marker.deletedRevision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            if marker.entityType == "day_plan_override" { continue }
            let key = "\(marker.entityType):\(marker.entityId)"
            if let existing = tombstonesByKey[key] {
                if marker.deletedRevision >= existing.deletedRevision {
                    tombstonesByKey[key] = marker
                }
            } else {
                tombstonesByKey[key] = marker
            }
            tombstoneRevisionsByKey[key] = max(tombstoneRevisionsByKey[key] ?? 0, marker.deletedRevision)
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, marker.deletedRevision)
        }

        // Index live record revisions so a newer re-upsert in the same pull (e.g. preferences)
        // is not wiped out by an older tombstone from the same full pull.
        var liveRevisionsByKey: [String: Int64] = [:]
        for record in payload.gyms {
            let key = "gym:\(record.id)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.routines {
            let key = "routine:\(record.id)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.workouts {
            let key = "workout:\(record.id)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.sets {
            let key = "set:\(record.id)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.reviews {
            let key = "review:\(record.reviewId)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.preferences {
            let key = "preference:\(record.scope):\(record.prefKey)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.revision)
        }
        for record in payload.triageDecisions {
            let pairKey = record.pairKey.isEmpty
                ? "\(record.iosWorkoutId)::\(record.androidWorkoutId)"
                : record.pairKey
            let key = "triage_decision:\(pairKey)"
            liveRevisionsByKey[key] = max(liveRevisionsByKey[key] ?? 0, record.vaultRevision)
        }

        let hasOtherEntities = !payload.gyms.isEmpty
            || !payload.routines.isEmpty
            || !payload.workouts.isEmpty
            || !payload.sets.isEmpty
            || !payload.reviews.isEmpty
            || !payload.preferences.isEmpty
            || !payload.triageDecisions.isEmpty
            || !tombstonesByKey.isEmpty

        guard !loadFailed, hasOtherEntities else {
            return updatedRevisions
        }

        var nextLog = log
        var didMutate = false
        var tombstonedWorkoutIDs: Set<UUID> = []

        // 2. Gyms
        var pulledGymIDs: [UUID] = []
        for record in payload.gyms {
            let key = "gym:\(record.id)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }
            if let gym = Self.decodeSyncedGym(record), gym.isValid {
                pulledGymIDs.append(gym.id)
                if let idx = nextLog.gyms.firstIndex(where: { $0.id == gym.id }) {
                    if nextLog.gyms[idx] != gym {
                        nextLog.gyms[idx] = gym
                        didMutate = true
                    }
                } else {
                    nextLog.gyms.append(gym)
                    didMutate = true
                }
            }
        }

        // 3. Saved routines
        for record in payload.routines {
            let key = "routine:\(record.id)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }
            if let routine = Self.decodeSyncedRoutine(record), routine.isValid {
                var list = nextLog.routines ?? []
                if let idx = list.firstIndex(where: { $0.id == routine.id }) {
                    if list[idx] != routine {
                        list[idx] = routine
                        nextLog.routines = list
                        didMutate = true
                    }
                } else {
                    list.insert(routine, at: 0)
                    nextLog.routines = list
                    didMutate = true
                }
            }
        }

        // 4. Collect sets grouped by lowercased workout_id
        var pulledSetsByWorkout: [String: [SyncedSetRecord]] = [:]
        for record in payload.sets {
            let key = "set:\(record.id)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }
            pulledSetsByWorkout[record.workoutId.lowercased(), default: []].append(record)
        }

        // Build mutable session map from existing active + history
        var activeSession = nextLog.active
        var historySessions = nextLog.history
        var sessionsChanged = false

        // 5. Workouts
        for record in payload.workouts {
            let key = "workout:\(record.id)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }

            guard let workoutUUID = UUID(uuidString: record.id) else { continue }
            let existingSession: TrainingSession? = {
                if activeSession?.id == workoutUUID { return activeSession }
                return historySessions.first { $0.id == workoutUUID }
            }()

            let incomingSets = pulledSetsByWorkout.removeValue(forKey: record.id.lowercased()) ?? []
            guard let mergedSession = Self.reconstructSyncedSession(
                record: record,
                workoutUUID: workoutUUID,
                existing: existingSession,
                incomingSets: incomingSets,
                tombstonedSetKeys: tombstoneRevisionsByKey,
                skipEntityKeys: skipEntityKeys,
                availableGyms: nextLog.gyms
            ), mergedSession.isValid else {
                continue
            }

            if mergedSession.finishedAt != nil {
                if activeSession?.id == workoutUUID {
                    activeSession = nil
                }
                if let idx = historySessions.firstIndex(where: { $0.id == workoutUUID }) {
                    if historySessions[idx] != mergedSession {
                        historySessions[idx] = mergedSession
                        sessionsChanged = true
                    }
                } else {
                    historySessions.append(mergedSession)
                    sessionsChanged = true
                }
            } else {
                // Active workout (only replace if matching current active or no active locally)
                if activeSession == nil || activeSession?.id == workoutUUID {
                    if activeSession != mergedSession {
                        activeSession = mergedSession
                        sessionsChanged = true
                    }
                    // Ensure active workout's gym is selected so TrainingLog.isValid passes
                    if nextLog.selectedGymID == nil || nextLog.gym != mergedSession.plan.gym {
                        if !nextLog.gyms.contains(where: { $0.id == mergedSession.plan.gym.id }) {
                            nextLog.gyms.append(mergedSession.plan.gym)
                        }
                        nextLog.selectedGymID = mergedSession.plan.gym.id
                        didMutate = true
                    }
                }
            }
        }

        // 6. Standalone sets belonging to already-known workouts (offline set union across phones!)
        for (workoutIDKey, incomingSets) in pulledSetsByWorkout {
            guard let workoutUUID = UUID(uuidString: workoutIDKey) else { continue }
            if let currentActive = activeSession, currentActive.id == workoutUUID {
                if let updated = Self.mergeSetsIntoSession(
                    currentActive,
                    incomingSets: incomingSets,
                    tombstonedSetKeys: tombstoneRevisionsByKey,
                    skipEntityKeys: skipEntityKeys
                ), updated != currentActive, updated.isValid {
                    activeSession = updated
                    sessionsChanged = true
                }
            } else if let idx = historySessions.firstIndex(where: { $0.id == workoutUUID }) {
                if let updated = Self.mergeSetsIntoSession(
                    historySessions[idx],
                    incomingSets: incomingSets,
                    tombstonedSetKeys: tombstoneRevisionsByKey,
                    skipEntityKeys: skipEntityKeys
                ), updated != historySessions[idx], updated.isValid {
                    historySessions[idx] = updated
                    sessionsChanged = true
                }
            }
        }

        // 7. Apply tombstones for ALL entity types (workout, set, review, routine, gym, preference, triage_decision).
        // Process workouts before gyms so deleting both an active workout and its gym stays valid.
        let orderedTombstones = tombstonesByKey.values.sorted { lhs, rhs in
            Self.tombstoneApplyRank(lhs.entityType) < Self.tombstoneApplyRank(rhs.entityType)
        }
        for marker in orderedTombstones {
            let key = "\(marker.entityType):\(marker.entityId)"
            let tombRev = marker.deletedRevision
            if skipEntityKeys.contains(key) { continue }
            if tombRev < (knownEntityRevisions[key] ?? 0) { continue }
            if let liveRev = liveRevisionsByKey[key], liveRev > tombRev { continue }

            let entityType = marker.entityType
            let entityId = marker.entityId
            switch entityType {
            case "workout":
                if let uuid = UUID(uuidString: entityId) {
                    tombstonedWorkoutIDs.insert(uuid)
                    if activeSession?.id == uuid {
                        activeSession = nil
                        sessionsChanged = true
                    }
                    let beforeCount = historySessions.count
                    historySessions.removeAll { $0.id == uuid }
                    if historySessions.count != beforeCount {
                        sessionsChanged = true
                    }
                }
            case "set":
                if let setUUID = UUID(uuidString: entityId) {
                    if let currentActive = activeSession,
                       Self.sessionContainsSet(currentActive, setID: setUUID) {
                        let filtered = Self.removingSet(setUUID, from: currentActive)
                        let updated = Self.sessionWithAlignedPlan(currentActive, completed: filtered)
                        if updated.isValid {
                            activeSession = updated
                            sessionsChanged = true
                        }
                    }
                    for idx in historySessions.indices where Self.sessionContainsSet(historySessions[idx], setID: setUUID) {
                        let filtered = Self.removingSet(setUUID, from: historySessions[idx])
                        let updated = Self.sessionWithAlignedPlan(historySessions[idx], completed: filtered)
                        if updated.isValid {
                            historySessions[idx] = updated
                            sessionsChanged = true
                        }
                    }
                }
            case "review":
                let normalizedReviewID = entityId.lowercased()
                let resolvedIndex: Int? = {
                    if let workoutUUID = Self.resolveReviewWorkoutUUID(entityId: entityId, snapshot: marker.preDeleteSnapshot),
                       let idx = historySessions.firstIndex(where: { $0.id == workoutUUID }) {
                        return idx
                    }
                    return historySessions.firstIndex {
                        TrainingLogSyncMapper.deterministicReviewID(workoutID: $0.id) == normalizedReviewID
                    }
                }()
                if let idx = resolvedIndex, historySessions[idx].review != nil {
                    historySessions[idx].review = nil
                    sessionsChanged = true
                }
            case "routine":
                if let uuid = UUID(uuidString: entityId), var list = nextLog.routines {
                    let beforeCount = list.count
                    list.removeAll { $0.id == uuid }
                    if list.count != beforeCount {
                        nextLog.routines = list.isEmpty ? nil : list
                        didMutate = true
                    }
                }
            case "gym":
                if let uuid = UUID(uuidString: entityId),
                   nextLog.gyms.contains(where: { $0.id == uuid }),
                   activeSession?.plan.gym.id != uuid {
                    nextLog.gyms.removeAll { $0.id == uuid }
                    if nextLog.gyms.isEmpty {
                        nextLog.gyms = Gym.starters.filter { $0.id != uuid }
                        nextLog.selectedGymID = nil
                    } else if nextLog.selectedGymID == uuid {
                        nextLog.selectedGymID = nextLog.gyms.first?.id
                    }
                    nextLog.clearSetupGymIDIfMatching(uuid)
                    if nextLog.temporaryGymReturnID == uuid {
                        nextLog.temporaryGymReturnID = nil
                    }
                    didMutate = true
                }
            case "preference":
                let parts = entityId.split(separator: ":", maxSplits: 1)
                if parts.count == 2 {
                    let scope = String(parts[0])
                    let prefKey = String(parts[1])
                    if scope == "setting" {
                        switch prefKey {
                        case "goal":
                            if nextLog.goal != nil {
                                nextLog.goal = nil
                                didMutate = true
                            }
                        case "defaultSplit", "default_split":
                            if nextLog.defaultSplit != .full {
                                nextLog.defaultSplit = .full
                                didMutate = true
                            }
                        case "minutes":
                            if nextLog.minutes != 30 {
                                nextLog.minutes = 30
                                didMutate = true
                            }
                        default:
                            break
                        }
                    } else if (scope == "exercise_pref" || scope == "exercise"),
                              let exercise = Exercise(rawValue: prefKey) {
                        if nextLog.preferences.removeValue(forKey: exercise) != nil {
                            didMutate = true
                        }
                    }
                }
            case "triage_decision":
                if nextLog.triageDecisions?[entityId] != nil {
                    nextLog.removeTriageDecision(pairKey: entityId)
                    didMutate = true
                }
            default:
                break
            }
        }

        // 8. Native workout reviews
        for record in payload.reviews where record.targetKind == "training_workout" {
            let key = "review:\(record.reviewId)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }
            guard let widString = record.trainingWorkoutId,
                  let wid = UUID(uuidString: widString),
                  let idx = historySessions.firstIndex(where: { $0.id == wid }) else {
                continue
            }
            let review = Self.decodeSyncedReview(record)
            if review.isValid, historySessions[idx].review != (review.isEmpty ? nil : review) {
                historySessions[idx].review = review.isEmpty ? nil : review
                sessionsChanged = true
            }
        }

        if sessionsChanged {
            historySessions.sort { $0.startedAt > $1.startedAt }
            nextLog.replaceSyncedSessions(active: activeSession, history: historySessions)
            didMutate = true
        }

        // 9. Preferences
        var pulledSelectedGymID: UUID?
        for record in payload.preferences {
            let key = "preference:\(record.scope):\(record.prefKey)"
            guard record.revision > 0, record.revision <= payload.currentRevision else {
                throw ReplicaError.invalid
            }
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.revision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.revision { continue }
            if record.revision < (knownEntityRevisions[key] ?? 0) { continue }
            if record.scope == "setting" {
                switch record.prefKey {
                case "selectedGymID":
                    if let raw = record.value.stringValue, let gymUUID = UUID(uuidString: raw) {
                        pulledSelectedGymID = gymUUID
                        if nextLog.active == nil,
                           nextLog.gyms.contains(where: { $0.id == gymUUID }),
                           nextLog.selectedGymID != gymUUID {
                            nextLog.selectedGymID = gymUUID
                            nextLog.clearSetupGymIDIfMatching(gymUUID)
                            didMutate = true
                        }
                    }
                case "defaultSplit", "default_split":
                    if let raw = record.value.stringValue, let parsed = Split(rawValue: raw),
                       nextLog.defaultSplit != parsed {
                        nextLog.defaultSplit = parsed
                        didMutate = true
                    }
                case "minutes":
                    if let mins = record.value.intValue.map(Int.init),
                       [20, 30, 45, 60].contains(mins),
                       nextLog.minutes != mins {
                        nextLog.minutes = mins
                        didMutate = true
                    }
                case "goal":
                    if let raw = record.value.stringValue, let parsed = TrainingGoal(rawValue: raw) {
                        let normalized: TrainingGoal? = (parsed == .balanced) ? nil : parsed
                        if nextLog.goal != normalized {
                            nextLog.goal = normalized
                            didMutate = true
                        }
                    }
                case "trainingDaysPerWeek":
                    if let days = record.value.intValue.map(Int.init),
                       TrainingSetup.dayOptions.contains(days),
                       nextLog.trainingDaysPerWeek != days {
                        nextLog.trainingDaysPerWeek = days
                        didMutate = true
                    }
                case "variability":
                    if let parsed = try? record.value.decode(GenerationVariability.self) {
                        let normalized: GenerationVariability? = (parsed == .balanced) ? nil : parsed
                        if nextLog.variability != normalized {
                            nextLog.variability = normalized
                            didMutate = true
                        }
                    }
                case "startWithSuggestions":
                    if let flag = record.value.boolValue, nextLog.startWithSuggestions != flag {
                        nextLog.startWithSuggestions = flag
                        didMutate = true
                    }
                case "restAlertsEnabled":
                    if let flag = record.value.boolValue {
                        let normalized: Bool? = flag ? nil : false
                        if nextLog.restAlertsEnabled != normalized {
                            nextLog.restAlertsEnabled = normalized
                            didMutate = true
                        }
                    }
                case "anchorHeavyBarbellFirst":
                    if let flag = record.value.boolValue {
                        let normalized: Bool? = flag ? nil : false
                        if nextLog.anchorHeavyBarbellFirst != normalized {
                            nextLog.anchorHeavyBarbellFirst = normalized
                            didMutate = true
                        }
                    }
                default:
                    break
                }
            } else if record.scope == "strength_profile" {
                if let profile = try? record.value.decode(StrengthProfile.self),
                   profile.isValid,
                   nextLog.strengthProfile != profile {
                    nextLog.strengthProfile = profile
                    didMutate = true
                }
            } else if record.scope == "weekly_goal" {
                if let group = TrainingGroup(rawValue: record.prefKey),
                   TrainingGroup.splitGroups.contains(group),
                   let target = record.value.intValue.map(Int.init),
                   (1...100).contains(target),
                   nextLog.weeklyGoal[group] != target {
                    nextLog.weeklyGoal[group] = target
                    didMutate = true
                }
            } else if record.scope == "exercise_pref" || record.scope == "exercise" {
                if let exercise = Exercise(rawValue: record.prefKey),
                   let rawPref = record.value.stringValue,
                   let parsed = Preference(rawValue: rawPref) {
                    if parsed == .neutral {
                        if nextLog.preferences.removeValue(forKey: exercise) != nil {
                            didMutate = true
                        }
                    } else if nextLog.preferences[exercise] != parsed {
                        nextLog.preferences[exercise] = parsed
                        didMutate = true
                    }
                }
            }
        }

        // If this phone had untouched fresh-install defaults and the vault supplied existing
        // gym/settings state, adopt the vault's gym (when no local active workout would be
        // interrupted) and clear the untouched-defaults marker.
        if nextLog.hasUntouchedDefaults && (!pulledGymIDs.isEmpty || !payload.preferences.isEmpty || !payload.workouts.isEmpty) {
            if nextLog.active == nil {
                if let preferredGymID = pulledSelectedGymID,
                   nextLog.gyms.contains(where: { $0.id == preferredGymID }) {
                    if nextLog.selectedGymID != preferredGymID {
                        nextLog.selectedGymID = preferredGymID
                        didMutate = true
                    }
                } else if let firstVaultGymID = pulledGymIDs.first,
                          nextLog.gyms.contains(where: { $0.id == firstVaultGymID }),
                          nextLog.selectedGymID != firstVaultGymID {
                    nextLog.selectedGymID = firstVaultGymID
                    didMutate = true
                }
            }
            nextLog.usesUntouchedDefaults = nil
            didMutate = true
        }

        // 10. Triage decisions (Merge / Keep separate / Undo)
        for record in payload.triageDecisions {
            guard record.vaultRevision > 0, record.vaultRevision <= payload.currentRevision,
                  let parsedDecision = TriageDecisionKind(rawValue: record.decision) else {
                throw ReplicaError.invalid
            }
            let entry = TriageDecisionEntry(
                iosWorkoutId: record.iosWorkoutId,
                androidWorkoutId: record.androidWorkoutId,
                decision: parsedDecision
            )
            guard entry.isValid else {
                throw ReplicaError.invalid
            }
            let pairKey = record.pairKey.isEmpty ? entry.pairKey : record.pairKey
            guard pairKey == entry.pairKey else {
                throw ReplicaError.invalid
            }
            let key = "triage_decision:\(pairKey)"
            updatedRevisions[key] = max(updatedRevisions[key] ?? 0, record.vaultRevision)
            if skipEntityKeys.contains(key) { continue }
            if let tombRev = tombstoneRevisionsByKey[key], tombRev >= record.vaultRevision { continue }
            if record.vaultRevision < (knownEntityRevisions[key] ?? 0) { continue }

            if nextLog.triageDecisions?[pairKey] != entry {
                try nextLog.setTriageDecision(entry)
                didMutate = true
            }
        }

        if didMutate && nextLog.isValid {
            let committed = nextLog
            _ = save { $0 = committed }
            if let summaryID = completedSummarySessionID, tombstonedWorkoutIDs.contains(summaryID) {
                completedSummarySessionID = nil
            }
            if log.active == nil {
                resetDraft()
            }
        }

        return updatedRevisions
    }

    private static func tombstoneApplyRank(_ entityType: String) -> Int {
        switch entityType {
        case "workout": 0
        case "set": 1
        case "review": 2
        case "routine": 3
        case "gym": 4
        case "preference": 5
        case "triage_decision": 6
        default: 7
        }
    }

    private static func sessionContainsSet(_ session: TrainingSession, setID: UUID) -> Bool {
        for (idx, set) in session.completed.enumerated() {
            let resolvedID = set.id ?? TrainingLogSyncMapper.deterministicFallbackSetID(
                workoutID: session.id,
                index: idx,
                set: set
            )
            if resolvedID == setID {
                return true
            }
        }
        return false
    }

    private static func removingSet(_ setID: UUID, from session: TrainingSession) -> [LoggedSet] {
        session.completed.enumerated().compactMap { idx, set in
            let resolvedID = set.id ?? TrainingLogSyncMapper.deterministicFallbackSetID(
                workoutID: session.id,
                index: idx,
                set: set
            )
            return resolvedID == setID ? nil : set
        }
    }

    private static func resolveReviewWorkoutUUID(
        entityId: String,
        snapshot: TrainingJSONValue?
    ) -> UUID? {
        if case .object(let dict) = snapshot,
           let workoutIdStr = dict["training_workout_id"]?.stringValue,
           let uuid = UUID(uuidString: workoutIdStr) {
            return uuid
        }
        if entityId.hasPrefix("review-"),
           let uuid = UUID(uuidString: String(entityId.dropFirst("review-".count))) {
            return uuid
        }
        return UUID(uuidString: entityId)
    }

    private static func decodeSyncedGym(_ record: SyncedGymRecord) -> Gym? {
        guard let uuid = UUID(uuidString: record.id),
              let unit = WeightUnit(rawValue: record.unit),
              let bar = try? record.barRange.decode(LoadRange.self),
              let dumbbell = try? record.dumbbellRange.decode(LoadRange.self) else {
            return nil
        }
        let equipmentRaw: [String] = (try? record.equipment.decode([String].self)) ?? []
        let equipment = Set(equipmentRaw.compactMap(Equipment.init(rawValue:)))
        var gym = Gym(name: record.name, equipment: equipment, unit: unit)
        gym.id = uuid
        gym.bar = bar
        gym.dumbbell = dumbbell
        gym.singleDumbbell = record.singleDumbbell
        if let platesVal = record.barPlates, let plates = try? platesVal.decode([Double].self) {
            gym.barPlates = plates
        }
        if let pairsVal = record.barPlatePairs, case .object(let dict) = pairsVal {
            var pairs: [Double: Int] = [:]
            for (k, v) in dict {
                if let d = Double(k), let c = v.intValue {
                    pairs[d] = Int(c)
                }
            }
            gym.barPlatePairs = pairs.isEmpty ? nil : pairs
        }
        gym.usePlateIncrements = record.usePlateIncrements
        if let customVal = record.customRanges, case .object(let dict) = customVal {
            for (k, v) in dict {
                if let eq = Equipment(rawValue: k), let range = try? v.decode(LoadRange.self) {
                    gym.setInventory(range, for: eq)
                }
            }
        }
        return gym
    }

    private static func decodeSyncedRoutine(_ record: SyncedRoutineRecord) -> SavedRoutine? {
        guard let uuid = UUID(uuidString: record.id),
              let split = Split(rawValue: record.split),
              let unit = WeightUnit(rawValue: record.unit),
              let lifts = try? record.lifts.decode([SavedRoutineLift].self) else {
            return nil
        }
        let mode = RoutineReloadMode(rawValue: record.defaultMode) ?? .adapt
        let updatedAt = record.updatedAt.flatMap(TrainingSyncTimestamp.parse) ?? .now
        return SavedRoutine(
            id: uuid,
            name: record.name,
            split: split,
            minutes: Int(record.minutes),
            unit: unit,
            sourceGymName: record.sourceGymName,
            defaultMode: mode,
            lifts: lifts,
            updatedAt: updatedAt
        )
    }

    private static func decodeSyncedReview(_ record: SyncedReviewRecord) -> WorkoutReview {
        var review = WorkoutReview()
        review.split = record.split.flatMap(Split.init(rawValue:))
        if let musclesRaw = try? record.customMuscles.decode([String].self) {
            review.customMuscles = Set(musclesRaw.compactMap(Muscle.init(rawValue:)))
        }
        review.effort = record.effort.map(Int.init)
        if case .object(let dict) = record.feelings {
            var feelings: [Muscle: WorkoutReview.Feeling] = [:]
            for (k, v) in dict {
                if let m = Muscle(rawValue: k),
                   let rawFeeling = v.stringValue,
                   let f = WorkoutReview.Feeling(rawValue: rawFeeling) {
                    feelings[m] = f
                }
            }
            review.feelings = feelings
        }
        review.notes = record.notes
        return review
    }

    private static func decodeSyncedSet(_ record: SyncedSetRecord) -> LoggedSet? {
        guard let setUUID = UUID(uuidString: record.id),
              let exercise = Exercise(rawValue: record.exercise),
              let loggedAt = TrainingSyncTimestamp.parse(record.loggedAt) else {
            return nil
        }
        return LoggedSet(
            id: setUUID,
            exercise: exercise,
            actual: SetTarget(load: record.load, reps: Int(record.reps), isWarmup: record.isWarmup),
            repsInReserve: record.repsInReserve.map(Int.init),
            loggedAt: loggedAt
        )
    }

    private static func reconstructSyncedSession(
        record: SyncedWorkoutRecord,
        workoutUUID: UUID,
        existing: TrainingSession?,
        incomingSets: [SyncedSetRecord],
        tombstonedSetKeys: [String: Int64],
        skipEntityKeys: Set<String>,
        availableGyms: [Gym]
    ) -> TrainingSession? {
        guard let startedAt = TrainingSyncTimestamp.parse(record.startedAt) else { return nil }
        let finishedAt = record.finishedAt.flatMap(TrainingSyncTimestamp.parse)
        let restStartedAt = record.restStartedAt.flatMap(TrainingSyncTimestamp.parse)
        let restUntil = record.restUntil.flatMap(TrainingSyncTimestamp.parse)
        let preparedSet = record.preparedSet.flatMap { try? $0.decode(SetAdjustment.self) }

        var plan: WorkoutPlan
        if let decodedPlan = try? record.plan.decode(WorkoutPlan.self) {
            plan = decodedPlan
        } else if let existing {
            plan = existing.plan
        } else {
            let gymUUID = UUID(uuidString: record.gymId)
            let gym = availableGyms.first(where: { $0.id == gymUUID })
                ?? Gym(name: "Synced Gym", equipment: Set(Equipment.allCases), unit: .lb)
            let split = Split(rawValue: record.split) ?? .full
            let minutes = [20, 30, 45, 60].contains(Int(record.minutes)) ? Int(record.minutes) : 45
            plan = WorkoutPlan(gym: gym, split: split, minutes: minutes, lifts: [])
        }

        let baseSession = TrainingSession(
            syncedID: workoutUUID,
            plan: plan,
            startedAt: startedAt,
            completed: existing?.completed ?? [],
            preparedSet: preparedSet,
            restStartedAt: restStartedAt,
            restUntil: restUntil,
            finishedAt: finishedAt,
            review: existing?.review
        )

        return mergeSetsIntoSession(
            baseSession,
            incomingSets: incomingSets,
            tombstonedSetKeys: tombstonedSetKeys,
            skipEntityKeys: skipEntityKeys
        )
    }

    /// Unions local and remote sets by lowercase UUID (zero duplicates!), respects tombstones
    /// and local pending keys, and keeps `plan.lifts` aligned so `TrainingSession.isValid` holds.
    private static func mergeSetsIntoSession(
        _ session: TrainingSession,
        incomingSets: [SyncedSetRecord],
        tombstonedSetKeys: [String: Int64],
        skipEntityKeys: Set<String>
    ) -> TrainingSession? {
        struct Entry {
            let order: Int64
            let set: LoggedSet
        }

        var byID: [UUID: Entry] = [:]
        for (idx, set) in session.completed.enumerated() {
            let sid = set.id ?? TrainingLogSyncMapper.deterministicFallbackSetID(
                workoutID: session.id,
                index: idx,
                set: set
            )
            let key = "set:\(sid.uuidString.lowercased())"
            if tombstonedSetKeys[key] != nil && !skipEntityKeys.contains(key) {
                continue
            }
            var normalized = set
            normalized.id = sid
            byID[sid] = Entry(order: Int64(idx), set: normalized)
        }

        for record in incomingSets {
            guard let decoded = decodeSyncedSet(record), let sid = decoded.id else { continue }
            byID[sid] = Entry(order: record.completedIndex, set: decoded)
        }

        let mergedSets = byID.values
            .sorted { lhs, rhs in
                if lhs.order != rhs.order { return lhs.order < rhs.order }
                if lhs.set.loggedAt != rhs.set.loggedAt { return lhs.set.loggedAt < rhs.set.loggedAt }
                return (lhs.set.id?.uuidString ?? "") < (rhs.set.id?.uuidString ?? "")
            }
            .map(\.set)

        return sessionWithAlignedPlan(session, completed: mergedSets)
    }

    /// Ensures `session.plan` has valid gym/lift slots covering `completed` so cross-device
    /// offline set unions always satisfy `TrainingSession.isValid`.
    private static func sessionWithAlignedPlan(
        _ session: TrainingSession,
        completed: [LoggedSet]
    ) -> TrainingSession {
        var plan = session.plan

        // Check whether existing plan already validates every completed slot cleanly.
        let candidate = TrainingSession(
            syncedID: session.id,
            plan: plan,
            startedAt: session.startedAt,
            completed: completed,
            preparedSet: session.preparedSet,
            restStartedAt: session.restStartedAt,
            restUntil: session.restUntil,
            finishedAt: session.finishedAt,
            review: session.review
        )
        if candidate.isValid {
            return candidate
        }

        // Rebuild lifts preserving existing exercises + extending for any cross-device offline sets.
        var gym = plan.gym
        for set in completed {
            gym.equipment.formUnion(set.exercise.gear)
            if set.exercise.gear.contains(.barbell), !gym.allowsLoad(set.actual.load, for: set.exercise) {
                gym.barPlates = nil
                gym.barPlatePairs = nil
                gym.usePlateIncrements = nil
                let lo = min(gym.bar.minimum, max(0.25, set.actual.load))
                let hi = max(gym.bar.maximum, set.actual.load)
                gym.bar = LoadRange(minimum: lo, increment: 0.25, maximum: hi)
            } else if set.exercise.gear.contains(.dumbbells), !gym.allowsLoad(set.actual.load, for: set.exercise) {
                let lo = min(gym.dumbbell.minimum, max(0.25, set.actual.load))
                let hi = max(gym.dumbbell.maximum, set.actual.load)
                gym.dumbbell = LoadRange(minimum: lo, increment: 0.25, maximum: hi)
            }
        }

        // Build contiguous lift list matching completed order (grouping consecutive sets by exercise).
        var rebuiltLifts: [PlannedLift] = []
        var usedExercises: Set<Exercise> = []
        var index = 0
        while index < completed.count {
            let ex = completed[index].exercise
            var targets: [SetTarget] = []
            while index < completed.count && completed[index].exercise == ex {
                targets.append(completed[index].actual)
                index += 1
            }
            if usedExercises.insert(ex).inserted {
                rebuiltLifts.append(PlannedLift(exercise: ex, sets: targets, supersetID: nil))
            }
        }
        // Preserve any remaining unstarted lifts from the original plan.
        for lift in plan.lifts where !usedExercises.contains(lift.exercise) {
            if gym.supports(lift.exercise) {
                var clean = lift
                clean.supersetID = nil
                rebuiltLifts.append(clean)
            }
        }
        if rebuiltLifts.isEmpty {
            rebuiltLifts = plan.lifts
        }
        plan = WorkoutPlan(
            gym: gym,
            split: plan.split,
            minutes: [20, 30, 45, 60].contains(plan.minutes) ? plan.minutes : 45,
            lifts: rebuiltLifts,
            isReplay: plan.isReplay,
            isCustom: true
        )
        return TrainingSession(
            syncedID: session.id,
            plan: plan,
            startedAt: session.startedAt,
            completed: completed,
            preparedSet: nil,
            restStartedAt: session.restStartedAt,
            restUntil: session.restUntil,
            finishedAt: session.finishedAt,
            review: session.review
        )
    }

    /// Real planned working set count computed from the actual draft lifts (never an estimate).
    var plannedWorkingSetCount: Int? {
        guard log.gym != nil, !exercises.isEmpty else { return nil }
        let lifts = draftLifts
        guard lifts.count == exercises.count else { return nil }
        return lifts.reduce(0) { $0 + $1.workingSets }
    }

    /// Real plan title for Today (no forced suffix; nil when no active gym/plan exists).
    var realPlanTitle: String? {
        if let override = activeDayPlanOverride {
            return override == .rest ? "Rest Day" : "Cardio"
        }
        if let routineName = activeRoutineName, !routineName.isEmpty {
            return routineName
        }
        guard log.gym != nil, !exercises.isEmpty else { return nil }
        return split.rawValue
    }

    /// Tomorrow's real plan derived from the active rotation and planner (nil when unavailable).
    var realTomorrowPlan: HealthV5TomorrowPlan? {
        guard let gym = log.gym else { return nil }
        let currentDate = now()
        let tomorrowDate = Calendar.current.date(byAdding: .day, value: 1, to: currentDate) ?? currentDate
        let tomorrowSplit: Split = activeDayPlanOverride != nil
            ? nextDay
            : (upcomingDays.dropFirst().first ?? log.method.after(split))
        let tomorrowPlanner = log.planner(
            for: gym,
            split: tomorrowSplit,
            minutes: log.minutes,
            at: tomorrowDate,
            including: recoveryActivities
        )
        let tomorrowExercises = tomorrowPlanner.exercises()
        return Self.buildTomorrowPlan(
            exercises: tomorrowExercises,
            split: tomorrowSplit,
            date: tomorrowDate,
            minutes: log.minutes
        ) { lift in
            let suggestion = log.suggestion(for: lift, in: gym, light: tomorrowSplit == .light, at: tomorrowDate)
            let load = suggestion?.load ?? gym.range(for: lift)?.minimum
            return try? PlannedLift.build(
                lift,
                in: gym,
                topLoad: load,
                light: tomorrowSplit == .light,
                scheme: log.loadingScheme(for: lift),
                history: log.history,
                goal: log.effectiveGoal,
                heroWarmup: Planner.usesDumbbellHeroWarmup(lift, in: tomorrowExercises, split: tomorrowSplit)
            )
        }
    }

    static func buildTomorrowPlan(
        exercises tomorrowExercises: [Exercise],
        split tomorrowSplit: Split,
        date tomorrowDate: Date,
        minutes: Int,
        liftBuilder: (Exercise) -> PlannedLift?
    ) -> HealthV5TomorrowPlan? {
        guard !tomorrowExercises.isEmpty else { return nil }
        let builtLifts = tomorrowExercises.map(liftBuilder)
        let lifts = builtLifts.compactMap { $0 }
        let allLiftsBuilt = lifts.count == tomorrowExercises.count

        let totalSets: Int?
        let estimatedMinutes: Int?
        let openingSummary: String?
        if allLiftsBuilt, let opening = lifts.first {
            totalSets = lifts.reduce(0) { $0 + $1.workingSets }
            estimatedMinutes = WorkoutTiming(lifts: lifts, minutes: minutes).estimatedMinutes
            let working = opening.sets.filter { !$0.isWarmup }
            let repsList = working.map(\.reps)
            if let firstRep = repsList.first, !repsList.isEmpty, repsList.allSatisfy({ $0 == firstRep }) {
                openingSummary = "\(opening.exercise.title) \(working.count)×\(firstRep)"
            } else {
                openingSummary = "\(opening.exercise.title) · \(opening.workingSets) sets"
            }
        } else {
            // Never return partial/undercounted sets, duration, or opening lift if any lift failed to build.
            totalSets = nil
            estimatedMinutes = nil
            openingSummary = nil
        }

        let abbrFormatter = DateFormatter()
        abbrFormatter.locale = Locale(identifier: "en_US_POSIX")
        abbrFormatter.dateFormat = "EEE"
        let fullFormatter = DateFormatter()
        fullFormatter.locale = Locale(identifier: "en_US_POSIX")
        fullFormatter.dateFormat = "EEEE"

        return HealthV5TomorrowPlan(
            dayAbbreviation: abbrFormatter.string(from: tomorrowDate),
            dayFullName: fullFormatter.string(from: tomorrowDate),
            title: tomorrowSplit.rawValue,
            durationMinutes: estimatedMinutes,
            totalSets: totalSets,
            openingSummary: openingSummary
        )
    }

    func canUseLighterPlan(readiness: Int?, day: Date) -> Bool {
        guard let readiness, (0..<55).contains(readiness) else { return false }
        return Calendar.current.isDate(day, inSameDayAs: now()) && followsRotation && canReplanForHealth
            && activeDayPlanOverride == nil
            && !loadFailed && completedSummarySessionID == nil && split != .light && !exercises.isEmpty
    }

    /// Recheck eligibility on tap because the user may have edited or started since preview.
    @discardableResult
    func useLighterPlan(readiness: Int?, day: Date) -> Bool {
        guard canUseLighterPlan(readiness: readiness, day: day), let gym = log.gym,
              !log.planner(for: gym, split: .light, minutes: minutes, at: now(),
                           including: recoveryActivities).exercises().isEmpty else { return false }
        let original = LighterSwap(day: day, split: split, lifts: exercises, minutes: minutes)
        switchTo(.light)
        lighterSwap = original
        return true
    }

    var canUndoLighterPlan: Bool {
        guard let lighterSwap else { return false }
        return Calendar.current.isDate(lighterSwap.day, inSameDayAs: now()) && split == .light && canReplanForHealth
    }

    @discardableResult
    func undoLighterPlan() -> Bool {
        guard canUndoLighterPlan, let original = lighterSwap else { return false }
        lighterSwap = nil
        split = original.split
        exercises = original.lifts
        minutes = original.minutes
        followsRotation = true
        updateSuggestions()
        return true
    }

    func expireLighterPlan() {
        guard let lighterSwap, !Calendar.current.isDate(lighterSwap.day, inSameDayAs: now()),
              canReplanForHealth else { return }
        resetDraft()
    }

    func resumeRotation() {
        switchTo(nextDay)
        followsRotation = true
    }

    func switchTo(_ value: Split) {
        if log.dayPlanOverride != nil && log.active == nil && !loadFailed {
            _ = clearDayPlanOverride()
        }
        lighterSwap = nil
        completedSummarySessionID = nil
        followsRotation = false
        minutes = log.minutes
        if isReplay || (value == .light) != (split == .light) { loads = [:] }
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
        routineUnconfirmed = []
        draftSupersets = [:]
        draftCustomized = false
        split = value
        held = []
        refresh()
    }

    func timing(for minutes: Int) -> WorkoutTiming {
        WorkoutTiming(lifts: draftLifts, minutes: minutes)
    }

    func setDuration(_ minutes: Int) {
        guard log.active == nil, [20, 30, 45, 60].contains(minutes), minutes != self.minutes else { return }
        previousLineup = nil
        if hasCustomizedDraft {
            // A time limit can change rest, never the chosen lifts or rotation.
            self.minutes = minutes
            draftCustomized = true
        } else if save({ $0.minutes = minutes }) {
            self.minutes = minutes
            refresh()
        }
    }

    @discardableResult
    func setLoadingScheme(_ scheme: LoadingScheme, for exercise: Exercise) -> Bool {
        guard save({ $0.setLoadingScheme(scheme, for: exercise) }) else { return false }
        previousLineup = nil
        routineSets[exercise] = nil
        routineUnconfirmed.remove(exercise)
        updateSuggestions()
        return true
    }

    @discardableResult
    func setGoal(_ goal: TrainingGoal) -> Bool {
        guard save({ $0.setGoal(goal) }) else { return false }
        updateSuggestions()
        return true
    }

    @discardableResult
    func setPreference(
        _ preference: Preference, for exercise: Exercise, note: String? = nil, keepOrder: Bool = false
    ) -> Bool {
        let previous = log.preferences[exercise] ?? .neutral
        guard save({ try $0.setPreference(preference, for: exercise, note: note) }) else { return false }
        guard previous != preference, log.active == nil else { return true }
        if hasCustomizedDraft {
            // Ratings affect the next plan. Excluding a lift removes only that
            // lift, and Undo must never bring it back into a different lineup.
            guard preference == .excluded else { return true }
            previousLineup = nil
            guard exercises.contains(exercise) else { return true }
            if exercises.count > 1 { return removeDraftExercise(exercise) }
            if isReplay {
                resetDraft()
                return true
            }
        }
        if !keepOrder || preference == .excluded || previous == .excluded { refresh() }
        return true
    }

    /// Lineup changes are reversible until the next edit. The original set
    /// templates and pairing must come back with the exercises.
    private struct LineupChange {
        let label: String
        let minutes: Int
        let exercises: [Exercise]
        let held: Set<Exercise>
        let variation: Int
        let customized: Bool
        let sets: [Exercise: [SetTarget]]
        let unconfirmed: Set<Exercise>
        let supersets: [Exercise: UUID]
    }

    private var previousLineup: LineupChange?
    var lineupChangeLabel: String? { previousLineup?.label }

    private func rememberLineup(_ label: String) {
        previousLineup = LineupChange(
            label: label, minutes: minutes, exercises: exercises, held: held, variation: variation,
            customized: draftCustomized, sets: routineSets, unconfirmed: routineUnconfirmed,
            supersets: draftSupersets
        )
    }

    func undoLineupChange() {
        guard let previousLineup, log.active == nil else { return }
        minutes = previousLineup.minutes
        exercises = previousLineup.exercises
        held = previousLineup.held
        variation = previousLineup.variation
        draftCustomized = previousLineup.customized
        routineSets = previousLineup.sets
        routineUnconfirmed = previousLineup.unconfirmed
        draftSupersets = previousLineup.supersets
        self.previousLineup = nil
        updateSuggestions()
    }

    var canMixUnpinnedLifts: Bool {
        guard log.active == nil, activeDayPlanOverride == nil, let planner, !exercises.isEmpty, held.count < exercises.count else {
            return false
        }
        let fixed = keptSlots
        var nextVariation = variation
        for _ in planner.candidates {
            nextVariation += 1
            if planner.exercises(variation: nextVariation, keeping: fixed) != exercises {
                return true
            }
        }
        return exercises.contains { lift in
            !held.contains(lift) && !planner.replacements(for: lift, in: exercises).isEmpty
        }
    }

    func replace(_ old: Exercise, with alternative: Exercise) {
        guard let index = exercises.firstIndex(of: old),
              planner?.replacements(for: old, in: exercises).contains(alternative) == true
        else { return }
        rememberLineup("Swapped for today")
        exercises[index] = alternative
        routineSets[old] = nil
        routineUnconfirmed.remove(old)
        if let id = draftSupersets.removeValue(forKey: old) {
            draftSupersets = draftSupersets.filter { $0.value != id }
        }
        draftCustomized = true
        if held.remove(old) != nil { held.insert(alternative) }
        updateSuggestions()
    }

    func toggleHold(_ lift: Exercise) {
        guard exercises.contains(lift) else { return }
        previousLineup = nil
        if !held.insert(lift).inserted { held.remove(lift) }
    }

    private var keptSlots: [Int: Exercise] {
        Dictionary(uniqueKeysWithValues: exercises.enumerated().compactMap { index, lift in
            held.contains(lift) ? (index, lift) : nil
        })
    }

    func shuffle() {
        guard let planner else { return }
        let fixed = keptSlots
        var nextVariation = variation
        for _ in planner.candidates {
            nextVariation += 1
            let candidates = planner.exercises(variation: nextVariation, keeping: fixed)
            if candidates != exercises {
                rememberLineup(held.isEmpty ? "New mix for today" : "Kept your pinned lifts")
                variation = nextVariation
                exercises = candidates
                held.formIntersection(exercises)
                draftSupersets = [:]
                draftCustomized = true
                updateSuggestions()
                return
            }
        }
        // A strong preference or recent training can otherwise make every
        // rotation identical. Let the explicit Mix action change an open slot.
        for lift in exercises.reversed() where !held.contains(lift) {
            if let other = planner.replacements(for: lift, in: exercises).first {
                replace(lift, with: other)
                return
            }
        }
        message = held.isEmpty ? "No other combination fits this gym and split." : "Release a held lift to mix in another exercise."
    }

    private func refresh() {
        previousLineup = nil
        priorGym = nil
        variation = 0
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
        routineUnconfirmed = []
        draftSupersets = [:]
        pendingHealthReplan = false
        exercises = plannedLineup
        held.formIntersection(exercises)
        updateSuggestions()
    }

    private func resetDraft() {
        lighterSwap = nil
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
        routineUnconfirmed = []
        draftSupersets = [:]
        draftCustomized = false
        pendingHealthReplan = false
        loads = [:]
        held = []
        minutes = log.minutes
        followsRotation = true
        split = nextDay
        refresh()
    }

    private func updateSuggestions() {
        suggestions = [:]
        guard let gym = log.gym else { return }
        for lift in exercises {
            suggestions[lift] = log.suggestion(for: lift, in: gym, light: split == .light,
                                               preserving: routineSets[lift], at: now())
        }
    }

    func useWeights(_ values: [Exercise: Double]) {
        guard let gym = log.gym else { return }
        for (exercise, value) in values where gym.allowsLoad(value, for: exercise) {
            previousLineup = nil
            loads[exercise] = value
            draftCustomized = true
        }
    }

    /// Only stage a draft. The current gym, saved split, original session and
    /// defaults stay untouched, even when this is a partial workout.
    func replay(_ session: TrainingSession) -> Bool {
        guard log.active == nil, let gym = log.gym,
              log.history.contains(where: { $0.id == session.id }) else { return false }
        let draft = SessionReplay(session: session, gym: gym, preferences: log.preferences)
        guard !draft.exercises.isEmpty else { return false }
        completedSummarySessionID = nil
        exercises = draft.exercises
        loads = draft.loads
        isReplay = true
        activeRoutineName = nil
        previousLineup = nil
        priorGym = nil
        replaySourceID = session.id
        routineSets = [:]
        routineUnconfirmed = []
        draftSupersets = draft.supersetIDs
        draftCustomized = true
        split = session.plan.split
        minutes = session.plan.minutes
        held = []
        variation = 0
        updateSuggestions()
        return true
    }

    @discardableResult
    func saveCurrentDraftAsRoutine(
        name: String,
        pinned: Set<Exercise>? = nil,
        defaultMode: RoutineReloadMode = .adapt
    ) -> Bool {
        guard let routine = draftRoutine(name: name, pinned: pinned, defaultMode: defaultMode) else { return false }
        return save { try $0.saveRoutine(routine) }
    }

    private func draftRoutine(
        name: String, pinned: Set<Exercise>? = nil, defaultMode: RoutineReloadMode = .adapt
    ) -> SavedRoutine? {
        guard let gym = log.gym, !exercises.isEmpty else { return nil }
        var unconfirmed: Set<Exercise> = []
        var lifts: [PlannedLift] = exercises.compactMap { exercise in
            var lift: PlannedLift?
            // Omit automatically generated dumbbell hero warm-ups when saving base
            // routine sets (preserving intentionally authored warm-ups in routineSets);
            // hero warm-ups are regenerated during adaptation/preview based on Slot 1.
            if let exact = preview(exercise, includeHeroWarmup: false) {
                lift = exact
            } else if let range = gym.range(for: exercise) {
                unconfirmed.insert(exercise)
                if let custom = routineSets[exercise] {
                    lift = PlannedLift(exercise: exercise, sets: custom.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) })
                } else {
                    let fallback = try? PlannedLift.build(
                        exercise, in: gym, topLoad: range.minimum, light: split == .light,
                        scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
                        heroWarmup: false
                    )
                    let template = fallback?.sets ?? [SetTarget(load: 0, reps: split == .light ? 6 : 10)]
                    lift = PlannedLift(exercise: exercise, sets: template.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) })
                }
            } else {
                lift = try? PlannedLift.build(
                    exercise, in: gym, topLoad: nil, light: split == .light,
                    scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
                )
            }
            lift?.supersetID = draftSupersets[exercise]
            return lift
        }
        lifts.clearInvalidSupersets()
        guard lifts.count == exercises.count else { return nil }
        return SavedRoutine.from(
            name: name,
            lifts: lifts,
            gym: gym,
            split: split,
            minutes: minutes,
            pinned: pinned ?? held,
            unconfirmedWeights: unconfirmed,
            defaultMode: defaultMode,
            updatedAt: now()
        )
    }

    @discardableResult
    func saveSessionAsRoutine(
        _ session: TrainingSession,
        name: String,
        pinned: Set<Exercise> = [],
        defaultMode: RoutineReloadMode = .adapt
    ) -> Bool {
        guard log.history.contains(where: { $0.id == session.id }) else { return false }
        let routine = SavedRoutine.from(
            name: name,
            session: session,
            pinned: pinned,
            defaultMode: defaultMode,
            updatedAt: now()
        )
        return save { try $0.saveRoutine(routine) }
    }

    @discardableResult
    func updateRoutine(_ routine: SavedRoutine) -> Bool {
        var updated = routine
        updated.updatedAt = now()
        return save { try $0.saveRoutine(updated) }
    }

    @discardableResult
    func deleteRoutine(id: UUID) -> Bool {
        save { $0.deleteRoutine(id: id) }
    }

    func recoverySnapshot() -> [Muscle: Int] {
        log.recovery(at: now(), including: recoveryActivities)
    }

    func adaptRoutine(
        _ routine: SavedRoutine,
        mode: RoutineReloadMode,
        overrides: [UUID: Exercise] = [:],
        recovery: [Muscle: Int]? = nil
    ) -> RoutineAdaptation? {
        guard let gym = log.gym else { return nil }
        return RoutineAdapter.adapt(
            routine,
            to: gym,
            log: log,
            mode: mode,
            overrides: overrides,
            recovery: recovery ?? recoverySnapshot()
        )
    }

    /// Stage an approved routine adaptation onto Today without modifying the saved routine,
    /// active workout, training split rotation, or workout history.
    @discardableResult
    func applyRoutine(_ adaptation: RoutineAdaptation) -> Bool {
        guard adaptation.targetGym == log.gym else { return false }
        return stage(adaptation, changingGym: false)
    }

    @discardableResult
    func applyGymChange(_ change: GymChange, adaptation: RoutineAdaptation) -> Bool {
        guard change.source == log.gym, change.target == adaptation.targetGym,
              change.draft == adaptation.routine, split == change.draft.split, minutes == change.draft.minutes,
              let current = draftRoutine(name: activeRoutineName ?? split.rawValue),
              current.hasSameLineup(as: change.original),
              stage(adaptation, changingGym: true) else { return false }
        if let adapted = draftRoutine(name: change.original.name) {
            priorGym = (change.source.id, change.original, adapted)
        }
        return true
    }

    private func stage(_ adaptation: RoutineAdaptation, changingGym: Bool) -> Bool {
        guard log.active == nil else { return false }
        let gym = adaptation.targetGym
        var seen: Set<Exercise> = []
        var planned: [PlannedLift] = []
        var confirmedLoads: [Exercise: Double] = [:]
        var unconfirmed: Set<Exercise> = []
        var baseRoutineSets: [Exercise: [SetTarget]] = [:]
        for lift in adaptation.lifts {
            guard let exercise = lift.exercise else {
                guard lift.sets.isEmpty && lift.topLoad == nil else { return false }
                continue
            }
            guard !lift.sets.isEmpty,
                  seen.insert(exercise).inserted,
                  gym.supports(exercise),
                  log.preferences[exercise] != .excluded,
                  adaptation.routine.split != .light || !exercise.heavy
            else { return false }
            for set in lift.sets {
                guard (1...999).contains(set.reps),
                      gym.allowsLoad(set.load, for: exercise)
                else { return false }
            }
            if let load = lift.topLoad {
                guard gym.allowsLoad(load, for: exercise) else { return false }
                confirmedLoads[exercise] = load
            } else if lift.original.weightUnconfirmed == true {
                unconfirmed.insert(exercise)
            }
            // Keep base sets without an auto-generated dumbbell hero warm-up so
            // hero warm-ups reconcile cleanly in both directions on reorder, while
            // preserving intentionally saved warm-ups verbatim.
            let wasGeneratedHeroWarmup = exercise.isDumbbellHero
                && lift.original.sets.allSatisfy { !$0.isWarmup }
                && lift.sets.contains(where: \.isWarmup)
            baseRoutineSets[exercise] = wasGeneratedHeroWarmup
                ? lift.sets.filter { !$0.isWarmup }
                : lift.sets
            planned.append(PlannedLift(exercise: exercise, sets: lift.sets, supersetID: lift.original.supersetID))
        }
        guard !planned.isEmpty else { return false }
        planned.clearInvalidSupersets()
        // Validate every row before persisting a gym. A failed write leaves the draft alone.
        if changingGym, !save({ try $0.saveGym(gym) }) { return false }
        completedSummarySessionID = nil
        exercises = planned.map(\.exercise)
        loads = confirmedLoads
        routineSets = baseRoutineSets
        routineUnconfirmed = unconfirmed
        draftSupersets = Dictionary(uniqueKeysWithValues: planned.compactMap { lift in
            lift.supersetID.map { (lift.exercise, $0) }
        })
        held = adaptation.keptPinned
        previousLineup = nil
        priorGym = nil
        if !changingGym {
            isReplay = true
            activeRoutineName = adaptation.routine.name
            replaySourceID = nil
        }
        draftCustomized = true
        split = adaptation.routine.split
        minutes = adaptation.routine.minutes
        variation = 0
        updateSuggestions()
        return true
    }

    var eligibleDraftAdditions: [Exercise] {
        guard let gym = log.gym else { return [] }
        let existing = Set(exercises)
        return Exercise.allCases.filter { lift in
            !existing.contains(lift)
                && gym.supports(lift)
                && log.preferences[lift] != .excluded
                && !(split == .light && lift.heavy)
        }
    }

    @discardableResult
    func addDraftExercise(_ exercise: Exercise, topLoad: Double? = nil) -> Bool {
        guard log.active == nil, let gym = log.gym, eligibleDraftAdditions.contains(exercise) else {
            return false
        }
        if let topLoad {
            guard gym.allowsLoad(topLoad, for: exercise) else {
                message = TrainingError.invalidLoad.errorDescription
                return false
            }
            loads[exercise] = topLoad
        }
        previousLineup = nil
        exercises.append(exercise)
        draftCustomized = true
        updateSuggestions()
        return true
    }

    @discardableResult
    func removeDraftExercise(_ exercise: Exercise) -> Bool {
        guard log.active == nil, exercises.count > 1, let index = exercises.firstIndex(of: exercise) else {
            return false
        }
        previousLineup = nil
        exercises.remove(at: index)
        routineSets.removeValue(forKey: exercise)
        routineUnconfirmed.remove(exercise)
        loads.removeValue(forKey: exercise)
        held.remove(exercise)
        if let id = draftSupersets.removeValue(forKey: exercise) {
            draftSupersets = draftSupersets.filter { $0.value != id }
        }
        draftCustomized = true
        updateSuggestions()
        return true
    }

    /// A pair moves as one block, even when the lifter taps its second row.
    func draftGroup(containing exercise: Exercise) -> [Exercise] {
        guard let id = draftSupersets[exercise] else { return [exercise] }
        return exercises.filter { draftSupersets[$0] == id }
    }

    @discardableResult
    func moveDraftExercise(from source: Int, to destination: Int) -> Bool {
        guard log.active == nil,
              exercises.indices.contains(source),
              exercises.indices.contains(destination),
              source != destination
        else { return false }
        let moving = draftGroup(containing: exercises[source])
        let target = draftGroup(containing: exercises[destination])
        var remaining = exercises.filter { !moving.contains($0) }
        guard let anchor = remaining.firstIndex(where: target.contains) else { return false }
        let insertion = source < destination ? anchor + target.count : anchor
        remaining.insert(contentsOf: moving, at: insertion)
        let label = moving.count == 2 ? "Superset moved to the top" : "\(exercises[source].title) is first"
        rememberLineup(insertion == 0 ? label : "Reordered lifts")
        exercises = remaining
        draftCustomized = true
        return true
    }

    @discardableResult
    func saveCustomRoutine(
        name: String,
        split: Split,
        minutes: Int,
        exercises chosen: [Exercise],
        pinned: Set<Exercise> = [],
        defaultMode: RoutineReloadMode = .adapt
    ) -> SavedRoutine? {
        guard let gym = log.gym,
              !chosen.isEmpty,
              Set(chosen).count == chosen.count,
              chosen.allSatisfy({ gym.supports($0) && !(split == .light && $0.heavy) })
        else { return nil }
        let light = split == .light
        var unconfirmed: Set<Exercise> = []
        let lifts: [PlannedLift] = chosen.compactMap { exercise in
            if let range = gym.range(for: exercise) {
                unconfirmed.insert(exercise)
                let fallback = try? PlannedLift.build(
                    exercise, in: gym, topLoad: range.minimum, light: light,
                    scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
                    heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: chosen, split: split)
                )
                let template = fallback?.sets ?? [SetTarget(load: 0, reps: light ? 6 : 10)]
                return PlannedLift(
                    exercise: exercise,
                    sets: template.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
                )
            }
            return try? PlannedLift.build(
                exercise, in: gym, topLoad: nil, light: light,
                scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
            )
        }
        guard lifts.count == chosen.count else { return nil }
        let routine = SavedRoutine.from(
            name: name,
            lifts: lifts,
            gym: gym,
            split: split,
            minutes: minutes,
            pinned: pinned.intersection(Set(chosen)),
            unconfirmedWeights: unconfirmed,
            defaultMode: defaultMode,
            updatedAt: now()
        )
        guard routine.isValid, save({ try $0.saveRoutine(routine) }) else { return nil }
        return routine
    }

    var cardioStartBlockedMessage: String? {
        activeDayPlanOverride == .cardio ? HealthV5Copy.cardioRecordNotice : nil
    }

    /// Only a startable strength draft belongs on the confirmation screen.
    /// Rest, external cardio and completed days can still offer a new workout.
    func plannedWorkoutTitle(for health: HealthV5Store) -> String? {
        let snapshot = health.snapshot
        let rail = snapshot.railWorkout
        guard log.active == nil, !exercises.isEmpty, activeDayPlanOverride == nil,
              !snapshot.isEffectiveRestDay(dayPlanOverride: activeDayPlanOverride),
              rail?.modeLabel.lowercased() != "cardio", rail?.movedToTomorrow != true,
              rail?.secondWorkout == nil,
              !snapshot.hasCompletedWorkoutForTodaySummary(
                dayMode: health.effectiveDayMode(),
                showingPostWorkoutSummary: health.showingPostWorkoutSummary,
                hasLocalCompletedWorkout: lastCompletedWorkout != nil
              ) else { return nil }
        return rail?.title ?? realPlanTitle
    }

    var fullBodyPlanner: Planner? {
        guard let gym = log.gym else { return nil }
        return log.planner(for: gym, split: .full, minutes: log.minutes, at: now(), including: recoveryActivities)
    }

    /// Build from the picker's selections only after confirmation. Invalid
    /// selections and failed writes leave the existing Today draft intact.
    func startCustomWorkout(_ selection: [Exercise], weights: [Exercise: Double], startedAt: Date? = nil) {
        guard log.active == nil, activeDayPlanOverride != .cardio, let fullBodyPlanner else { return }
        do {
            var plan = try fullBodyPlanner.makePlan(
                exercises: selection, loads: weights, schemes: log.loadingSchemes ?? [:],
                history: log.history, goal: log.effectiveGoal
            )
            plan.isCustom = true
            beginWorkout(plan, startedAt: startedAt)
        } catch {
            message = error.localizedDescription
        }
    }

    func start() {
        guard log.active == nil, activeDayPlanOverride != .cardio else { return }
        if let lighterSwap, !Calendar.current.isDate(lighterSwap.day, inSameDayAs: now()), canReplanForHealth {
            expireLighterPlan()
            return
        }
        guard let planner, let gym = log.gym else { return }
        do {
            let hasOutOfSplit = !Set(exercises).isSubset(of: Set(planner.candidates))
            let plan: WorkoutPlan
            if routineSets.isEmpty && !isReplay && !hasOutOfSplit && draftSupersets.isEmpty {
                plan = try planner.makePlan(
                    exercises: exercises,
                    loads: Dictionary(uniqueKeysWithValues: exercises.compactMap { lift in
                        proposedLoad(for: lift).map { (lift, $0) }
                    }),
                    schemes: log.loadingSchemes ?? [:],
                    history: log.history,
                    goal: log.effectiveGoal
                )
            } else {
                var lifts: [PlannedLift] = try exercises.map { exercise in
                    guard gym.supports(exercise),
                          log.preferences[exercise] != .excluded,
                          split != .light || !exercise.heavy
                    else { throw TrainingError.unsupported }
                    var lift: PlannedLift
                    if let exact = preview(exercise) {
                        lift = exact
                    } else {
                        lift = try PlannedLift.build(
                            exercise, in: gym, topLoad: proposedLoad(for: exercise), light: split == .light,
                            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
                            heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: exercises, split: split)
                        )
                    }
                    lift.supersetID = draftSupersets[exercise]
                    return lift
                }
                guard !lifts.isEmpty else { throw TrainingError.emptyPlan }
                lifts.clearInvalidSupersets()
                let isCustom = !isReplay && (hasOutOfSplit || !routineSets.isEmpty || !draftSupersets.isEmpty)
                plan = WorkoutPlan(
                    gym: gym,
                    split: split,
                    minutes: minutes,
                    lifts: lifts,
                    isReplay: isReplay ? true : nil,
                    isCustom: isCustom ? true : nil
                )
            }
            beginWorkout(plan)
        } catch {
            message = error.localizedDescription
        }
    }

    private func beginWorkout(_ plan: WorkoutPlan, startedAt: Date? = nil) {
        if save({ try $0.begin(plan, at: startedAt ?? now()) }) {
            // Starting from a guide can remove Today and its sheet together.
            completedSummarySessionID = nil
            draftSheetCount = 0
            pendingHealthReplan = false
        }
    }

    func end(showSummary: Bool = false) {
        let activeID = log.active?.id
        let hasLogged = !(log.active?.completed.isEmpty ?? true)
        if save({ try $0.end(at: now()) }) {
            resetDraft()
            if showSummary, hasLogged, let activeID, log.history.contains(where: { $0.id == activeID }) {
                completedSummarySessionID = activeID
            }
        }
    }

    var eligibleActiveAdditions: [Exercise] {
        guard let active = log.active else { return [] }
        let existing = Set(active.plan.lifts.map(\.exercise))
        return Exercise.allCases.filter { lift in
            !existing.contains(lift)
                && active.plan.gym.supports(lift)
                && log.preferences[lift] != .excluded
                && !(active.plan.split == .light && lift.heavy)
        }
    }

    func eligibleActiveReplacements(for original: Exercise) -> [Exercise] {
        let eligible = eligibleActiveAdditions
        func similarityRank(_ lift: Exercise) -> Int {
            if lift.isCore != original.isCore { return 3 }
            if lift.movement == original.movement { return 0 }
            if lift.muscle == original.muscle { return 1 }
            if lift.muscle.group == original.muscle.group { return 2 }
            return 3
        }
        return eligible.sorted { lhs, rhs in
            let leftKey = (similarityRank(lhs), (log.preferences[lhs] ?? .neutral).rank)
            let rightKey = (similarityRank(rhs), (log.preferences[rhs] ?? .neutral).rank)
            return leftKey < rightKey
        }
    }

    @discardableResult
    func addActiveLift(_ exercise: Exercise, topLoad: Double? = nil) -> Bool {
        guard let active = log.active else { return false }
        let gym = active.plan.gym
        let resolvedLoad: Double?
        if gym.range(for: exercise) != nil {
            guard let topLoad else {
                message = TrainingError.invalidLoad.errorDescription
                return false
            }
            resolvedLoad = topLoad
        } else {
            resolvedLoad = topLoad ?? 0
        }
        do {
            let lift = try PlannedLift.build(
                exercise, in: gym, topLoad: resolvedLoad,
                light: active.plan.split == .light,
                scheme: log.loadingScheme(for: exercise),
                history: log.history,
                goal: log.effectiveGoal
            )
            return save { try $0.addActiveLift(lift) }
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    @discardableResult
    func swapActiveLift(_ original: Exercise, with exercise: Exercise, topLoad: Double? = nil) -> Bool {
        guard let active = log.active else { return false }
        let gym = active.plan.gym
        guard gym.supports(exercise),
              active.plan.split != .light || !exercise.heavy,
              log.preferences[exercise] != .excluded
        else {
            message = TrainingError.unsupported.errorDescription
            return false
        }
        let resolvedLoad: Double?
        if gym.range(for: exercise) != nil {
            guard let topLoad else {
                message = TrainingError.invalidLoad.errorDescription
                return false
            }
            resolvedLoad = topLoad
        } else {
            resolvedLoad = topLoad ?? 0
        }
        do {
            let lift = try PlannedLift.build(
                exercise, in: gym, topLoad: resolvedLoad,
                light: active.plan.split == .light,
                scheme: log.loadingScheme(for: exercise),
                history: log.history,
                goal: log.effectiveGoal
            )
            return save { try $0.swapActiveLift(original, with: lift) }
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    @discardableResult
    func removeActiveLift(at index: Int) -> Bool {
        save { try $0.removeActiveLift(at: index) }
    }

    @discardableResult
    func moveActiveLift(from source: Int, to destination: Int) -> Bool {
        save { try $0.moveActiveLift(from: source, to: destination) }
    }

    @discardableResult
    func toggleActiveSuperset(at index: Int) -> Bool {
        save { try $0.toggleActiveSuperset(at: index) }
    }

    var csvExport: String {
        CSVExporter.export(log)
    }

    func inspectImport(from url: URL) throws -> LogImportPreview {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let values = try url.resourceValues(forKeys: [.fileSizeKey])
        if let size = values.fileSize, size > LogImportPreview.maxImportBytes {
            throw TrainingError.incompatibleFile
        }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let data = try handle.read(upToCount: LogImportPreview.maxImportBytes + 1) ?? Data()
        guard data.count <= LogImportPreview.maxImportBytes else {
            throw TrainingError.incompatibleFile
        }
        return try LogImportPreview.inspect(data)
    }

    @discardableResult
    func applyImport(_ preview: LogImportPreview) -> Bool {
        guard log.active == nil else {
            message = TrainingError.active.errorDescription
            return false
        }
        // Restoring a backup must never opt this device into Health access.
        var imported = preview.log
        imported.health = nil
        guard save({ $0 = imported }) else { return false }
        completedSummarySessionID = nil
        clearHealthData()
        resetDraft()
        return true
    }

    @discardableResult
    func replayOnboarding() -> Bool {
        guard log.active == nil else {
            message = TrainingError.active.errorDescription
            return false
        }
        guard save({ try $0.beginSetup() }) else { return false }
        completedSummarySessionID = nil
        resetDraft()
        return true
    }

    private func clearHealthData() {
        health.invalidateForLogReplacement()
        do {
            try ImportedReviews.erase(for: logURL)
        } catch {
            message = "The log was replaced, but the old Apple Health reviews couldn’t be erased. Unlock your iPhone and try again."
        }
    }

    @discardableResult
    func resetAllLocalData() -> Bool {
        guard log.active == nil else {
            message = TrainingError.active.errorDescription
            return false
        }
        guard save({ $0 = TrainingLog() }) else { return false }
        completedSummarySessionID = nil
        clearHealthData()
        resetDraft()
        return true
    }
}

extension WorkoutStore {
    var coachDate: Date { now() }

    private var plannedLineup: [Exercise] {
        guard let planner else { return [] }
        let generated = planner.exercises(keeping: keptSlots)
        guard let priority = log.coachPriority, priority.split == split, !held.contains(priority.exercise),
              planner.candidates.contains(priority.exercise), generated.first != priority.exercise,
              let slot = generated.indices.first(where: { $0 > 0 && keptSlots[$0] == nil })
        else { return generated }
        // Leave the opening lift and pins in place. Move a later accessory
        // forward without reranking the rest of the session.
        if let from = generated.firstIndex(of: priority.exercise) {
            var reordered = generated
            let free = Array((slot...from).filter { keptSlots[$0] == nil })
            for (a, b) in zip(free, free.dropFirst()).reversed() { reordered.swapAt(a, b) }
            return reordered
        }
        var fixed = keptSlots
        fixed[0] = generated.first
        fixed[slot] = priority.exercise
        return planner.exercises(keeping: fixed)
    }

    @discardableResult
    func savePriority(_ priority: CoachPriority?) -> Bool {
        if let priority {
            guard priority.isValid, log.preferences[priority.exercise] != .excluded else { return false }
        }
        guard save({ $0.coachPriority = priority }) else { return false }
        if log.active == nil, !hasCustomizedDraft { refresh() }
        return true
    }

    func applyCoachPlan(_ reviewed: CoachPlan) throws {
        guard try coachPlan(reviewed.request) == reviewed, routineSets.isEmpty else { throw TrainingError.staleSet }
        rememberLineup("Adjusted for today")
        exercises = reviewed.exercises
        minutes = reviewed.request.minutes
        draftCustomized = true
        updateSuggestions()
    }

    func startTravel(_ draft: TravelDraft) throws -> Bool {
        guard split == draft.planner.split, minutes == draft.planner.minutes else { throw TrainingError.staleSet }
        let plan = try draft.plan(using: log)
        guard save({ try $0.beginTravel(plan, from: draft.home, at: now()) }) else { return false }
        completedSummarySessionID = nil
        draftSheetCount = 0
        pendingHealthReplan = false
        return true
    }
}
