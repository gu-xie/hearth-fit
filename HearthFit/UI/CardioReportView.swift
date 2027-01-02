import HealthKit
import SwiftUI

@MainActor @Observable
final class CardioNavigation {
    var selection: HealthWorkout?
    var origin = "today"
    var deleted: HealthWorkout?
    func open(_ workout: HealthWorkout, from: String) {
        origin = from
        deleted = nil
        selection = workout
    }
}

struct CardioEntries: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(CardioNavigation.self) private var navigation
    let date: Date
    let origin: String

    var body: some View {
        ForEach(store.displayWorkouts.filter { $0.activity.isCardio && Calendar.current.isDate($0.startedAt, inSameDayAs: date) }) { w in
            Button {
                navigation.open(w, from: origin)
            } label: {
                HStack {
                    Image(systemName: w.activity.symbol).foregroundStyle(Brand.danger)
                    VStack(alignment: .leading) {
                        Text(w.title).font(.headline)
                        Text("\(w.startedAt.formatted(date: .omitted, time: .shortened)) · \(w.reportSource)")
                            .font(.caption).foregroundStyle(Brand.secondary)
                    }
                    Spacer()
                    Text("\(Int(w.duration / 60)) min").monospacedDigit()
                    Image(systemName: "chevron.right")
                }
                .padding(12).background(Brand.surface, in: RoundedRectangle(cornerRadius: 14))
            }.buttonStyle(.plain)
        }
    }
}

struct CardioHost: ViewModifier {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var navigation = CardioNavigation()

    func body(content: Content) -> some View {
        ZStack(alignment: .bottom) {
            content.environment(navigation)
                .accessibilityHidden(navigation.selection != nil)
                .allowsHitTesting(navigation.selection == nil)
            if let workout = navigation.selection {
                CardioScreen(workout: workout, navigation: navigation)
                    .background(Brand.canvas.ignoresSafeArea())
                    .transition(.move(edge: .trailing))
                    .id(workout.id)
            } else if let deleted = navigation.deleted {
                HStack {
                    Text("Workout deleted")
                    Spacer()
                    Button("Undo") {
                        if store.health.decide(deleted, deleted: false, store: store) { navigation.deleted = nil }
                    }
                    Button { navigation.deleted = nil } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44)
                    }.accessibilityLabel("Dismiss notification")
                }
                .padding(.horizontal).background(Brand.surface, in: RoundedRectangle(cornerRadius: 14))
                .padding().accessibilityElement(children: .contain)
                .onAppear { UIAccessibility.post(notification: .announcement, argument: "Workout deleted. Undo.") }
                .transition(.opacity)
            }
        }
        .animation(reduce ? nil : .timingCurve(0.2, 0, 0, 1, duration: navigation.selection == nil ? 0.16 : 0.18),
                   value: navigation.selection?.id)
        .animation(reduce ? nil : .easeOut(duration: 0.15), value: navigation.deleted?.id)
    }
}

private struct CardioScreen: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var health
    @Environment(\.calendar) private var calendar
    let workout: HealthWorkout
    let navigation: CardioNavigation
    @State private var data: CardioWorkoutSamples?
    @State private var offline: Date?
    @State private var refresh = 0
    @State private var error = 0
    @State private var report: Data?
    @State private var revision = 0

    // Tomorrow belongs to the current week, even when viewing an older workout.
    private func currentWeek() -> WeekActivitySummary {
        let now = health.resolvedLiveDate(timelineDate: .now)
        let today = calendar.startOfDay(for: now)
        let start = calendar.date(byAdding: .day, value: -WeekClassifier.historyDays, to: today) ?? today
        let repository = health.trendsRepository as? VaultBackedHealthV5TrendsRepository
        let records = (try? repository?.dailyReadings(from: start, through: today)) ?? [:]
        var readings = records.mapValues {
            WeekDayReadings(steps: $0.steps, sleepMinutes: $0.sleepMinutes, recovery: $0.readiness)
        }
        let state = health.snapshot
        readings[today] = WeekDayReadings(
            steps: records[today]?.steps ?? state.activityLoad.steps,
            sleepMinutes: state.primarySleepSelection?.primary.asleepMinutes ?? records[today]?.sleepMinutes,
            recovery: records[today]?.readiness ?? state.readiness.effectiveScore
        )
        let rotation = store.upcomingDays
        return WeekActivitySummary(at: now, now: now, sessions: store.displayLog.history, active: store.log.active,
                                   imports: store.displayWorkouts, readings: readings,
                                   nextSplit: rotation.dropFirst().first ?? rotation.first ?? .full,
                                   calendar: calendar)
    }

    private func update() {
        guard let data, let w = store.displayWorkout(workout.id) else { return }
        let settings = store.log.health ?? HealthSettings()
        guard w.canonicalID != nil || settings.importWorkouts else { return }
        let pair = store.health.reportPair(w, store: store)
        let timeline = TodayTimelineBuilder.build(now: w.startedAt, sessions: store.displayLog.history, importedWorkouts: store.displayWorkouts, calendar: calendar)
        let week = currentWeek()
        let snapshot = CardioReport(w, data: data, settings: settings, profile: store.log.strengthProfile,
                                    timeline: timeline, duplicate: pair.0, choice: pair.1, offline: offline,
                                    week: week)
        report = try? JSONEncoder().encode(snapshot)
        revision += 1
    }

    var body: some View {
        ReportDocument(payload: report, origin: navigation.origin, error: error, revision: revision, command: handle)
            .task(id: refresh) {
                do {
                    let samples = try await store.health.reportSamples(workout, metrics: store.log.health?.includeMetrics == true)
                    try Task.checkCancellation()
                    data = samples
                    offline = nil
                } catch {
                    guard !Task.isCancelled else { return }
                    if data == nil { data = CardioWorkoutSamples() }
                    offline = store.health.lastRead ?? workout.endedAt
                }
                update()
            }
            .onChange(of: store.pairedHistory?.projection?.revision) {
                guard let updated = store.displayWorkout(workout.id) else { navigation.selection = nil; return }
                if updated.id != workout.id { navigation.selection = updated }
                update()
            }
            .onChange(of: store.log.health?.includeMetrics) { navigation.selection = nil }
            .onChange(of: store.log.health?.importWorkouts) { navigation.selection = nil }
    }

    private func handle(_ action: String, _ value: String) {
        let health = store.health
        let success: Bool
        switch action {
        case "back": navigation.selection = nil; return
        case "retry": refresh += 1; return
        case "route":
            guard store.pairedHistory == nil, store.log.health?.includeMetrics == true else { return }
            Task {
                do {
                    try await HKHealthStore().requestAuthorization(toShare: [], read: [HKSeriesType.workoutRoute()])
                    refresh += 1
                } catch { self.error += 1 }
            }
            return
        case "delete":
            success = health.decide(workout, deleted: true, store: store)
            if success {
                navigation.deleted = workout
                navigation.selection = nil
                return
            }
        case "rate":
            guard let n = Int(value), (1...10).contains(n) else { return }
            var review = store.displayWorkout(workout.id)?.review ?? WorkoutReview()
            review.effort = n
            success = health.reviewWorkout(workout.id, review: review, in: store)
        case "max":
            guard let n = Int(value), n == 0 || ResolvedMaxHeartRate.validRange.contains(n) else { return }
            success = store.save { $0.health?.maxHeartRateBpm = n == 0 ? nil : n }
        case "resolve":
            guard let peer = health.reportPair(workout, store: store).0 else { return }
            let choice = ImportDecision.Choice(rawValue: value)
            guard value == "undo" || choice != nil else { return }
            success = health.decide(workout, peer: peer, choice: choice, store: store)
        default: return
        }
        if success { update() } else { error += 1 }
    }
}
