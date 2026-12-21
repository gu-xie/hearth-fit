import Foundation
import Observation

/// Drafts stay in memory. Starting freezes an exact plan, including the gym,
/// so later profile edits cannot reinterpret the weights in a saved session.
@MainActor @Observable
final class WorkoutStore {
    private let file: LocalLog
    private let now: () -> Date
    let health: HealthSync
    let restActivity: RestActivityCoordinator
    let restAlerts: RestAlertCoordinator
    var logURL: URL { file.url }
    private(set) var log = TrainingLog()
    private(set) var loadFailed = false
    private(set) var split: Split = .full
    private(set) var isReplay = false
    private(set) var activeRoutineName: String?
    private var replaySourceID: UUID?
    private var routineSets: [Exercise: [SetTarget]] = [:]
    private(set) var draftSupersets: [Exercise: UUID] = [:]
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

    func syncRestActivity(requestAlertPermission: Bool = false) {
        guard !loadFailed else { return }
        let timestamp = now()
        restActivity.reconcile(session: log.active, at: timestamp)
        restAlerts.reconcile(
            session: log.active,
            enabled: log.effectiveRestAlertsEnabled,
            at: timestamp,
            requestPermissionIfNeeded: requestAlertPermission
        )
    }

    func reload() {
        do {
            log = try file.load()
            loadFailed = false
            message = nil
            resetDraft()
            syncRestActivity()
        } catch {
            loadFailed = true
        }
    }

    @discardableResult
    func save(requestAlertPermission: Bool = false, _ update: (inout TrainingLog) throws -> Void) -> Bool {
        guard !loadFailed else { return false }
        do {
            try file.commit(&log, update)
            syncRestActivity(requestAlertPermission: requestAlertPermission)
            return true
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    @discardableResult
    func adjustRest(by deltaSeconds: Int) -> Bool {
        save(requestAlertPermission: deltaSeconds > 0) { $0.adjustRest(by: deltaSeconds, at: now()) }
    }

    @discardableResult
    func skipRest() -> Bool {
        save { $0.skipRest() }
    }

    func adjustRestFromIntent(by deltaSeconds: Int, sessionID: String, restToken: String) async {
        guard !loadFailed,
              let active = log.active,
              active.id.uuidString == sessionID,
              active.currentRestToken == restToken
        else { return }
        guard save(requestAlertPermission: deltaSeconds > 0, { $0.adjustRest(by: deltaSeconds, at: now()) }) else {
            return
        }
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
        save(requestAlertPermission: enabled) { $0.restAlertsEnabled = enabled ? nil : false }
    }

    var healthMatches: HealthMatches {
        HealthMatches(sessions: log.history, imports: health.workouts)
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
        let target = planner?.exercises(keeping: keptSlots) ?? []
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
        StrengthAnalytics.scores(from: log.history, unit: log.gym?.unit ?? .lb)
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
        guard log.startWithSuggestions == true, !isReplay, log.gym?.range(for: lift) != nil else { return nil }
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
        guard let gym = log.gym else { return nil }
        if let custom = routineSets[exercise] {
            guard gym.supports(exercise), split != .light || !exercise.heavy else { return nil }
            if let range = gym.range(for: exercise) {
                guard let top = loads[exercise], range.contains(top) else { return nil }
                return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                    custom, for: exercise, to: top, in: gym, scheme: log.loadingScheme(for: exercise)
                ))
            }
            let top = loads[exercise] ?? (custom.filter { !$0.isWarmup }.map(\.load).max() ?? 0)
            return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                custom, for: exercise, to: top, in: gym, scheme: log.loadingScheme(for: exercise)
            ))
        }
        return try? PlannedLift.build(
            exercise, in: gym, topLoad: proposedLoad(for: exercise), light: split == .light,
            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
        )
    }

    func preview(_ exercise: Exercise, topLoad: Double) -> PlannedLift? {
        guard let gym = log.gym, gym.supports(exercise), split != .light || !exercise.heavy else { return nil }
        if let custom = routineSets[exercise] {
            if !gym.allowsLoad(topLoad, for: exercise) { return nil }
            return PlannedLift(exercise: exercise, sets: PlannedLift.retarget(
                custom, for: exercise, to: topLoad, in: gym, scheme: log.loadingScheme(for: exercise)
            ))
        }
        return try? PlannedLift.build(
            exercise, in: gym, topLoad: topLoad, light: split == .light,
            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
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
                return PlannedLift(exercise: lift, sets: PlannedLift.retarget(
                    custom, for: lift, to: estimate, in: gym, scheme: log.loadingScheme(for: lift)
                ))
            }
            return try? PlannedLift.build(
                lift, in: gym, topLoad: estimate, light: split == .light,
                scheme: log.loadingScheme(for: lift), history: log.history, goal: log.effectiveGoal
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

    @discardableResult
    func choose(_ gym: Gym) -> Bool {
        let previous = log.gym
        let sameGym = previous?.id == gym.id && previous?.unit == gym.unit
        guard log.active == nil, save({ try $0.saveGym(gym) }) else { return false }
        if let previous, previous.id == gym.id, Self.hasSameCapabilities(previous, gym) {
            return true
        }
        let compatibleReviewed = sameGym
            ? loads.filter { gym.supports($0.key) && gym.allowsLoad($0.value, for: $0.key) }
            : [:]
        if isReplay {
            if let sourceID = replaySourceID,
               let source = log.history.first(where: { $0.id == sourceID }) {
                let rebuilt = SessionReplay(session: source, gym: gym, preferences: log.preferences)
                if !rebuilt.exercises.isEmpty {
                    exercises = rebuilt.exercises
                    loads = rebuilt.loads
                    draftSupersets = rebuilt.supersetIDs
                    for (exercise, value) in compatibleReviewed where rebuilt.exercises.contains(exercise) {
                        loads[exercise] = value
                    }
                    held.formIntersection(exercises)
                    variation = 0
                    updateSuggestions()
                    return true
                }
            }
            resetDraft()
            return true
        }
        loads = compatibleReviewed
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

    func resumeRotation() {
        switchTo(nextDay)
        followsRotation = true
    }

    func switchTo(_ value: Split) {
        followsRotation = false
        if isReplay { minutes = log.minutes }
        if isReplay || (value == .light) != (split == .light) { loads = [:] }
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
        draftSupersets = [:]
        draftCustomized = false
        split = value
        held = []
        refresh()
    }

    func setDuration(_ minutes: Int) {
        if save({ $0.minutes = minutes }) {
            if isReplay {
                resetDraft()
            } else {
                draftCustomized = false
                self.minutes = minutes
                refresh()
            }
        }
    }

    @discardableResult
    func setLoadingScheme(_ scheme: LoadingScheme, for exercise: Exercise) -> Bool {
        guard save({ $0.setLoadingScheme(scheme, for: exercise) }) else { return false }
        routineSets[exercise] = nil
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
        if previous != preference, !keepOrder || preference == .excluded || previous == .excluded {
            if isReplay {
                resetDraft()
            } else {
                refresh()
            }
        }
        return true
    }

    func replace(_ old: Exercise, with alternative: Exercise) {
        guard let index = exercises.firstIndex(of: old),
              planner?.replacements(for: old, in: exercises).contains(alternative) == true
        else { return }
        exercises[index] = alternative
        routineSets[old] = nil
        if let id = draftSupersets.removeValue(forKey: old) {
            draftSupersets = draftSupersets.filter { $0.value != id }
        }
        draftCustomized = true
        if held.remove(old) != nil { held.insert(alternative) }
        updateSuggestions()
    }

    func toggleHold(_ lift: Exercise) {
        guard exercises.contains(lift) else { return }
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
        for _ in planner.candidates {
            variation += 1
            let candidates = planner.exercises(variation: variation, keeping: fixed)
            if candidates != exercises {
                exercises = candidates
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
        variation = 0
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
        draftSupersets = [:]
        pendingHealthReplan = false
        exercises = planner?.exercises(keeping: keptSlots) ?? []
        held.formIntersection(exercises)
        updateSuggestions()
    }

    private func resetDraft() {
        isReplay = false
        activeRoutineName = nil
        replaySourceID = nil
        routineSets = [:]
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
        exercises = draft.exercises
        loads = draft.loads
        isReplay = true
        activeRoutineName = nil
        replaySourceID = session.id
        routineSets = [:]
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
        guard let gym = log.gym, !exercises.isEmpty else { return false }
        var unconfirmed: Set<Exercise> = []
        var lifts: [PlannedLift] = exercises.compactMap { exercise in
            var lift: PlannedLift?
            if let exact = preview(exercise) {
                lift = exact
            } else if let range = gym.range(for: exercise) {
                unconfirmed.insert(exercise)
                if let custom = routineSets[exercise] {
                    lift = PlannedLift(exercise: exercise, sets: custom.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) })
                } else {
                    let fallback = try? PlannedLift.build(
                        exercise, in: gym, topLoad: range.minimum, light: split == .light,
                        scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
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
        guard !lifts.isEmpty else { return false }
        let routine = SavedRoutine.from(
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
        return save { try $0.saveRoutine(routine) }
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
        guard log.active == nil, let gym = log.gym,
              adaptation.targetGym == gym else { return false }
        var seen: Set<Exercise> = []
        var planned: [PlannedLift] = []
        var confirmedLoads: [Exercise: Double] = [:]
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
            }
            planned.append(PlannedLift(exercise: exercise, sets: lift.sets, supersetID: lift.original.supersetID))
        }
        guard !planned.isEmpty else { return false }
        planned.clearInvalidSupersets()
        exercises = planned.map(\.exercise)
        loads = confirmedLoads
        routineSets = Dictionary(uniqueKeysWithValues: planned.map { ($0.exercise, $0.sets) })
        draftSupersets = Dictionary(uniqueKeysWithValues: planned.compactMap { lift in
            lift.supersetID.map { (lift.exercise, $0) }
        })
        held = adaptation.keptPinned
        isReplay = true
        activeRoutineName = adaptation.routine.name
        replaySourceID = nil
        draftCustomized = true
        split = adaptation.routine.split
        minutes = adaptation.routine.minutes
        variation = 0
        updateSuggestions()
        return true
    }

    func start() {
        guard let planner, let gym = log.gym else { return }
        do {
            var plan: WorkoutPlan
            if routineSets.isEmpty && !isReplay {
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
                            scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal
                        )
                    }
                    lift.supersetID = draftSupersets[exercise]
                    return lift
                }
                guard !lifts.isEmpty else { throw TrainingError.emptyPlan }
                lifts.clearInvalidSupersets()
                plan = WorkoutPlan(gym: gym, split: split, minutes: minutes, lifts: lifts, isReplay: true)
            }
            if isReplay { plan.isReplay = true }
            if save({ try $0.begin(plan, at: now()) }) {
                // Starting from a guide can remove Today and its sheet together.
                draftSheetCount = 0
                pendingHealthReplan = false
            }
        } catch {
            message = error.localizedDescription
        }
    }

    func end() {
        if save({ try $0.end(at: now()) }) { resetDraft() }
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
        clearHealthData()
        resetDraft()
        return true
    }
}
