import SwiftUI

struct HistorySyncStatus: View {
    @Environment(AppleHealthImport.self) private var importer

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            if let message = importer.relayMessage {
                Label(message, systemImage: "wifi.exclamationmark")
                    .fixedSize(horizontal: false, vertical: true)
                if let progress = importer.progress {
                    Text("\(progress.completed) records · \(progress.percent ?? 0)% of windows")
                        .font(.caption).monospacedDigit()
                }
            } else if let progress = importer.progress {
                if progress.finished {
                    Label("History synced", systemImage: "checkmark.circle")
                        .foregroundStyle(HealthV5Colors.success)
                } else {
                    let percent = progress.percent ?? 0
                    let title = progress.phase?.title ?? "Preparing history"
                    Text("\(title) · \(percent)% of windows")
                        .monospacedDigit()
                    ProgressView(value: Double(percent), total: 100)
                    let eta = progress.etaSeconds.map { "About \(max(1, ($0 + 59) / 60)) min left" } ?? "Estimating time"
                    Text("\(progress.completed) records · \(eta)")
                        .font(.caption)
                        .monospacedDigit()
                }
            } else if importer.enabled {
                Text("Preparing history…")
            }
            if !importer.failed.isEmpty && importer.relayMessage == nil {
                Text("Some records are waiting to sync.")
            }
        }
        .font(.subheadline)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("health.history.progress")
    }
}

struct VaultHistoryLink: View {
    @State private var presented = false
    @Environment(AppleHealthImport.self) private var importer

    var body: some View {
        Button { presented = true } label: {
            HStack(spacing: 12) {
                Image(systemName: "calendar")
                    .foregroundStyle(HealthV5Colors.accent)
                VStack(alignment: .leading, spacing: 5) {
                    Text("Health history").font(.headline)
                    if importer.enabled {
                        HistorySyncStatus()
                    } else {
                        Text("All synced devices").font(.subheadline)
                    }
                }
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(HealthV5Colors.secondary)
            }
            .padding(16)
            .foregroundStyle(HealthV5Colors.text)
            .background(HealthV5Colors.surface, in: RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("health.history.open")
        .sheet(isPresented: $presented) { VaultHistoryView() }
    }
}

private struct VaultHistoryView: View {
    @Environment(AppleHealthImport.self) private var importer
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let history = importer.history
        NavigationStack {
            List {
                if importer.enabled { HistorySyncStatus() }
                if history.unavailable {
                    Text(history.snapshot == nil ? "Couldn’t load history." : "Showing saved history.")
                        .foregroundStyle(.secondary)
                }
                if let snapshot = history.snapshot, !snapshot.days.isEmpty {
                    ForEach(snapshot.days) { day in
                        Section(day.date.formatted(date: .complete, time: .omitted)) {
                            HistoryDayView(day: day)
                        }
                    }
                } else if history.refreshing {
                    ProgressView("Loading history…")
                } else {
                    ContentUnavailableView("No synced days yet", systemImage: "calendar")
                }
            }
            .navigationTitle("Health history")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button("Refresh", systemImage: "arrow.clockwise") { importer.startRefresh() }
                        .disabled(history.refreshing)
                }
            }
            .onAppear { importer.setHistoryVisible(true) }
            .onDisappear { importer.setHistoryVisible(false) }
        }
    }
}

private struct HistoryDayView: View {
    let day: HistoryDay

    var body: some View {
        let reading = day.summary
        if let score = reading.readiness { LabeledContent("Readiness", value: "\(score)") }
        if let session = day.mainSleep {
            sleep(session, label: "Sleep")
        } else if let minutes = reading.sleepMinutes {
            LabeledContent("Sleep", value: duration(minutes))
        }
        ForEach(day.naps.indices, id: \.self) { sleep(day.naps[$0], label: "Nap") }
        ForEach(day.workouts) { workout in
            VStack(alignment: .leading, spacing: 4) {
                LabeledContent(workout.title ?? workout.subtype.replacingOccurrences(of: "_", with: " ").capitalized,
                               value: duration(Int(workout.durationMs / 60000)))
                Text("\(workout.start.formatted(date: .omitted, time: .shortened)) · \(workout.primarySourceLabel)")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        if let steps = reading.steps { LabeledContent("Steps", value: steps.formatted()) }
        if let km = reading.distanceKm { LabeledContent("Distance", value: "\(km.formatted(.number.precision(.fractionLength(1)))) km") }
        if let kcal = reading.activeKcal { LabeledContent("Active energy", value: "\(kcal.formatted(.number.precision(.fractionLength(0)))) kcal") }
        if let bpm = reading.restingBpm { LabeledContent("Resting heart rate", value: "\(bpm.formatted()) bpm") }
        ForEach(reading.hrv.indices, id: \.self) { index in
            let entry = reading.hrv[index]
            LabeledContent("HRV · \(entry.method.uppercased()) · \(entry.sourceLabel)", value: "\(entry.valueMs.formatted()) ms")
        }
        if let strain = reading.strain { LabeledContent("Strain", value: strain.formatted(.number.precision(.fractionLength(1)))) }
    }

    private func duration(_ minutes: Int) -> String {
        Duration.seconds(minutes * 60).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated))
    }

    private func sleep(_ session: HistorySleep, label: String) -> some View {
        let start = Date(timeIntervalSince1970: Double(session.startMs) / 1000)
        let end = Date(timeIntervalSince1970: Double(session.endMs) / 1000)
        return VStack(alignment: .leading, spacing: 4) {
            LabeledContent(label, value: duration(Int(session.asleepDurationMs / 60000)))
            Text("\(start.formatted(date: .omitted, time: .shortened)) – \(end.formatted(date: .omitted, time: .shortened))")
                .font(.caption).foregroundStyle(.secondary)
        }
    }
}
