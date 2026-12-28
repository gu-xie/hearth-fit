import SwiftUI

struct TimeSummary: View {
    @Environment(WorkoutStore.self) private var store
    let timing: WorkoutTiming
    let action: () -> Void

    var body: some View {
        let count = store.exercises.count
        let work = "\(timing.workSets) work set\(timing.workSets == 1 ? "" : "s")"
        let warm = timing.warmups > 0 ? " · \(timing.warmups) warm-up\(timing.warmups == 1 ? "" : "s")" : ""
        Button(action: action) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("\(count) \(count == 1 ? "lift" : "lifts")")
                        .font(.title2.bold()).tracking(-0.5)
                    Image(systemName: "info.circle").font(.footnote).foregroundStyle(Brand.secondary)
                }
                Text(work + warm)
                    .accessibilityIdentifier("timingCounts")
                    .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                if !store.isReplay && (store.hasCustomizedDraft || timing.estimatedMinutes > store.minutes) {
                    Text("Est. \(timing.estimatedMinutes) min")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(timing.estimatedMinutes > store.minutes ? Brand.caution : Brand.secondary)
                }
            }
            .multilineTextAlignment(.leading)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("timeSummary")
        .accessibilityHint("Inspect work, warm-up, rest and setup time")
    }
}

struct DraftDurationSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @State var minutes: Int

    var body: some View {
        let timing = store.timing(for: minutes)
        let fits = timing.estimatedMinutes <= minutes
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Keep \(store.activeRoutineName ?? store.split.rawValue) and adjust the time for today only.")
                        .foregroundStyle(Brand.secondary)
                    Picker("Time available", selection: $minutes) {
                        ForEach([20, 30, 45, 60], id: \.self) { value in
                            Text("\(value) min").tag(value)
                        }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("draftDuration")
                    VStack(alignment: .leading, spacing: 8) {
                        Label(fits ? "Fits in \(minutes) minutes" : "\(timing.estimatedMinutes - minutes) min over budget",
                              systemImage: fits ? "checkmark.circle.fill" : "clock.badge.exclamationmark")
                            .font(.headline).foregroundStyle(fits ? Brand.success : Brand.caution)
                        Text("About \(timing.estimatedMinutes) min for all \(timing.workSets + timing.warmups) sets, including rest and setup.")
                        if !fits {
                            Text("No lifts will be removed. Choose more time or edit your plan on Today.")
                        }
                        if store.isReplay {
                            Text("\(store.nextDay.shortTitle) stays next in your rotation.")
                        }
                    }
                    .font(.subheadline).foregroundStyle(Brand.secondary)
                    .panel(padding: 16)
                    Button {
                        store.setDuration(minutes)
                        dismiss()
                    } label: {
                        Text("Use \(minutes) min today").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(MainActionStyle())
                    .accessibilityIdentifier("applyDuration")
                }
                .padding(18)
            }
            .pageSurface()
            .navigationTitle("Time available today").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
        .presentationDetents(type > .large ? [.large] : [.medium, .large])
    }
}

struct TimingView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visible = false
    let timing: WorkoutTiming

    var body: some View {
        NavigationStack {
            TrainingPage {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("~\(timing.estimatedMinutes) min").font(.title.bold().monospacedDigit())
                    Text("of \(store.minutes) min").font(.subheadline).foregroundStyle(Brand.secondary)
                }
                Rule()
                row("\(timing.workSets) work sets", seconds: timing.workSeconds, color: Brand.accent)
                if timing.warmups > 0 {
                    row("\(timing.warmups) warm-up\(timing.warmups == 1 ? "" : "s")",
                        seconds: timing.warmupSeconds, color: Brand.control)
                }
                row("Between sets", seconds: timing.restSeconds, color: Brand.color(for: .pull))
                row("Setup & changes", seconds: timing.setupSeconds, color: Brand.color(for: .legs))
                Rule()
                VStack(alignment: .leading, spacing: 7) {
                    Text("About \(WorkoutTiming.secondsPerRep) seconds a rep and a minute to set up each lift.")
                    if store.exercises.contains(where: { !$0.heavy }) {
                        Text("Allow \(timing.regularRest) seconds between regular sets.")
                    }
                    if timing.warmups > 0 {
                        Text("Rest \(WorkoutTiming.warmupRest) seconds after warm-ups and 2½ minutes between heavy work sets.")
                    }
                    if store.needsWeights {
                        Text("Review your weights for the final warm-up count.")
                    }
                    if timing.estimatedMinutes > store.minutes {
                        Text("This plan runs over. Swap a barbell lift or allow more time.")
                            .foregroundStyle(Brand.caution)
                    } else {
                        Text("Take more rest whenever you need it.")
                    }
                }
                .font(.footnote).foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
            }
            .navigationTitle("Time estimate")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
        .onAppear { visible = true }
        .presentationDetents(type > .large ? [.large] : [.height(528), .large])
        .presentationDragIndicator(.visible)
    }

    private func row(_ name: String, seconds: Int, color: Color) -> some View {
        VStack(spacing: 9) {
            HStack {
                Text(name)
                Spacer()
                Text(String(format: "%d:%02d", seconds / 60, seconds % 60)).monospacedDigit()
            }.font(.subheadline.weight(.medium))
            Plate(cut: 3).fill(Brand.separator).frame(height: 7)
                .overlay(alignment: .leading) {
                    Plate(cut: 3).fill(color)
                        .scaleEffect(x: visible || reduceMotion ? CGFloat(seconds) / CGFloat(max(1, timing.seconds)) : 0,
                                     y: 1, anchor: .leading)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.42).delay(0.12), value: visible)
                }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(name), \(seconds / 60) minutes and \(seconds % 60) seconds")
    }
}
