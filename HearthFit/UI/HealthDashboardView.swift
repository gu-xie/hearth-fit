import SwiftUI

struct HealthDashboardView: View {
    @State private var dashboard: HealthDashboard

    init(dashboard: HealthDashboard = HealthDashboard()) {
        _dashboard = State(initialValue: dashboard)
    }

    var body: some View {
        NavigationStack {
            List {
                if dashboard.offline {
                    Label("Offline · Showing saved data only", systemImage: "wifi.slash")
                        .foregroundStyle(Brand.caution)
                }
                switch dashboard.status {
                case .empty: Text("No health data yet")
                case .missingPermission: Text("Health access is required to show readings and workouts.")
                case .buildingBaseline(let days): Text("Building your baseline · \(days) of 7 days")
                case .ready: EmptyView()
                }
                ForEach(HealthDashboard.Metric.allCases, id: \.self) { metric in
                    Section(metric.rawValue) {
                        Text(dashboard.value(for: metric) ?? "Not available")
                            .foregroundStyle(dashboard.value(for: metric) == nil ? Brand.secondary : Brand.text)
                    }
                }
                if dashboard.hasPermission && !dashboard.workouts.isEmpty {
                    Section("Workouts") {
                        ForEach($dashboard.workouts) { $workout in
                            NavigationLink {
                                UnifiedWorkoutView(workout: $workout)
                            } label: {
                                VStack(alignment: .leading) {
                                    Text(workout.title)
                                    Text(workout.statusLabel).foregroundStyle(Brand.secondary)
                                }
                            }
                        }
                    }
                }
            }
            .formSurface()
            .navigationTitle("Health")
        }
    }
}

private extension UnifiedWorkout {
    var statusLabel: String {
        switch decision {
        case .pending: "Possible duplicate"
        case .merged: "Merged · 1 workout"
        case .separate: "Kept separate · \(recordings.count) workouts"
        }
    }
}

private struct UnifiedWorkoutView: View {
    @Binding var workout: UnifiedWorkout

    var body: some View {
        List {
            Section(workout.statusLabel) {
                ForEach(workout.recordings) { recording in
                    VStack(alignment: .leading) {
                        Text(recording.source)
                        Text(recording.summary).foregroundStyle(Brand.secondary)
                        if workout.decision == .merged(primary: recording.id) {
                            Label("Primary", systemImage: "checkmark.circle").foregroundStyle(Brand.success)
                        }
                    }
                }
            }
            NavigationLink("Review duplicates") {
                WorkoutDuplicateReview(workout: $workout)
            }
        }
        .formSurface()
        .navigationTitle(workout.title)
    }
}

private struct WorkoutDuplicateReview: View {
    @Binding var workout: UnifiedWorkout

    var body: some View {
        List {
            Section(workout.statusLabel) {
                ForEach(workout.recordings) { recording in
                    LabeledContent(recording.source, value: recording.summary)
                }
            }
            switch workout.decision {
            case .pending:
                Button("Merge") { workout.merge() }
                Button("Keep separate") { workout.keepSeparate() }
            case .merged(let primary):
                Section("Pick primary") {
                    ForEach(workout.recordings) { recording in
                        Button {
                            workout.pickPrimary(recording.id)
                        } label: {
                            HStack {
                                Text(recording.source)
                                Spacer()
                                if primary == recording.id { Image(systemName: "checkmark") }
                            }
                        }
                        .accessibilityAddTraits(primary == recording.id ? .isSelected : [])
                    }
                }
                Button("Split") { workout.split() }
            case .separate:
                EmptyView()
            }
            if workout.canUndo {
                Button("Undo") { workout.undo() }
            }
        }
        .formSurface()
        .navigationTitle("Review duplicates")
    }
}

#if DEBUG
private extension HealthDashboard {
    static func sample(days: Int = 7, offline: Bool = false) -> Self {
        let ride = UnifiedWorkout(id: "ride", title: "Indoor ride", recordings: [
            .init(id: "watch", source: "Apple Watch Ultra 3", summary: "7:00 AM · 45 min", richness: 94),
            .init(id: "bike", source: "Peloton", summary: "7:02 AM · 43 min", richness: 88),
            .init(id: "tracker", source: "Pixel / Fitbit", summary: "7:03 AM · 41 min", richness: 72),
            .init(id: "phone", source: "iPhone", summary: "7:12 AM · 32 min", richness: 41)
        ])
        return Self(offline: offline, baselineDays: days, readings: [
            .readiness: "82", .sleep: "7h 42m", .strain: "12.4", .hrv: "58 ms",
            .restingHR: "54 bpm", .activity: "4,320 steps"
        ], workouts: [ride])
    }
}

#Preview("Health · Empty") { HealthDashboardView() }
#Preview("Health · Baseline") { HealthDashboardView(dashboard: .sample(days: 4)) }
#Preview("Health · Permission") { HealthDashboardView(dashboard: .init(hasPermission: false)) }
#Preview("Health · Offline") { HealthDashboardView(dashboard: .sample(offline: true)) }
#Preview("Health · Review") { HealthDashboardView(dashboard: .sample()) }
#endif
