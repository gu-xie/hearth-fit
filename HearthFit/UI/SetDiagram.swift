import SwiftUI

/// One plate per set, in lifting order. Bar height is the relative load.
/// Inspecting a plate never advances or edits the workout.
struct SetDiagram: View {
    let sets: [SetTarget]
    let unit: WeightUnit
    var completed = 0
    var active = false
    var tint = Brand.accent
    var exercise: Exercise? = nil
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var cursorTrack
    @State private var inspected: Int?

    private var warmups: Int { sets.filter(\.isWarmup).count }
    private var peak: Double { sets.map(\.load).max() ?? 0 }
    private var cursor: Int? { inspected ?? (active ? completed : nil) }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if type > .xxLarge {
                ForEach(sets.indices, id: \.self) { i in
                    ViewThatFits(in: .horizontal) {
                        HStack {
                            Text(label(i)).fixedSize()
                            Spacer()
                            Text(setDescription(sets[i])).monospacedDigit().fixedSize()
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(label(i))
                            Text(setDescription(sets[i])).monospacedDigit()
                        }
                    }
                    .font(.footnote)
                    .foregroundStyle(cursor == i ? tint : (i < completed ? Brand.success : Brand.text))
                    .accessibilityElement(children: .combine)
                }
            } else {
                HStack(spacing: 7) {
                    if let index = inspected, sets.indices.contains(index) {
                        Text(label(index)).font(.footnote.weight(.semibold)).foregroundStyle(tint)
                        Spacer(minLength: 4)
                        Text(setDescription(sets[index])).font(.footnote.monospacedDigit())
                    } else {
                        if warmups > 0 {
                            key("\(warmups) warm-up\(warmups == 1 ? "" : "s")", warmup: true)
                        }
                        if sets.count > warmups {
                            key("\(sets.count - warmups) work", warmup: false)
                        }
                        Spacer(minLength: 0)
                        IndexLabel(peak > 0 ? "\(unit.rawValue) × reps" : "reps")
                    }
                }
                HStack(alignment: .bottom, spacing: 0) {
                    ForEach(sets.indices, id: \.self) { index in
                        Button { inspected = inspected == index ? nil : index } label: {
                            column(index)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(label(index))
                        .accessibilityValue(setDescription(sets[index]))
                        .accessibilityHint("Inspect this set")
                        .accessibilityAddTraits(cursor == index ? .isSelected : [])
                        .accessibilityIdentifier("plate.\(index)")
                    }
                }
                .background(alignment: .top) {
                    if peak > 0 {
                        VStack(spacing: 0) {
                            ForEach(0..<3) { _ in
                                Rule().opacity(0.55)
                                Spacer(minLength: 0)
                            }
                            Rule()
                        }.frame(height: 49)
                    }
                }
            }
        }
        .animation(reduceMotion ? nil : .spring(duration: 0.32, bounce: 0.14), value: cursor)
        .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: completed)
        .onChange(of: completed) { inspected = nil }
        .onChange(of: sets) { inspected = nil }
    }

    private func label(_ index: Int) -> String {
        let title = index < warmups ? "Warm-up \(index + 1)" : "Set \(index + 1 - warmups)"
        if index < completed { return title + " · Logged" }
        if active && index == completed { return title + " · Current" }
        return title
    }

    private func key(_ text: String, warmup: Bool) -> some View {
        HStack(spacing: 5) {
            Plate(cut: 2).fill(warmup ? Brand.control : tint).frame(width: 8, height: 11)
            Text(text).font(.caption).foregroundStyle(Brand.secondary)
        }
    }

    private func setDescription(_ set: SetTarget) -> String {
        exercise.map { set.description(for: $0, unit: unit) } ?? set.description(unit: unit)
    }

    private func loadText(_ load: Double) -> String {
        if exercise?.allowsAddedWeight == true {
            return load == 0 ? "BW" : "+\(load.loadLabel)"
        }
        return load.loadLabel
    }

    private func column(_ i: Int) -> some View {
        let set = sets[i]
        let focus = cursor == i
        let done = i < completed
        let color = done ? Brand.success : (focus ? Brand.accent : (set.isWarmup ? Brand.control : tint))
        return VStack(spacing: 4) {
            if peak > 0 {
                Plate(cut: 4)
                    .fill(color.opacity(focus || (!active && !set.isWarmup) ? 1 : 0.25))
                    .overlay { Plate(cut: 4).stroke(color, lineWidth: 1) }
                    .frame(maxWidth: 29)
                    .frame(height: 8 + 40 * set.load / peak)
                    .overlay {
                        if done {
                            Image(systemName: "checkmark").font(.caption2.bold()).foregroundStyle(color)
                                .transition(reduceMotion ? .identity : .scale.combined(with: .opacity))
                        } else if focus {
                            Circle().fill(Brand.onAccent).frame(width: 5, height: 5)
                        }
                    }
                    .frame(height: 49, alignment: .bottom)
                Text(loadText(set.load))
                    .font(.footnote.weight(.semibold).monospacedDigit())
                    .foregroundStyle(focus ? Brand.accent : Brand.text)
            } else {
                HStack(spacing: 3) {
                    if done { Image(systemName: "checkmark").font(.caption2.bold()).foregroundStyle(Brand.success) }
                    Text("Set \(i + 1)").font(.caption.weight(.medium))
                }
                RepMarks(reps: set.reps, peak: sets.map(\.reps).max() ?? 1,
                         tint: done ? Brand.success : (focus ? Brand.accent : tint), filled: done || focus || !active)
                    .padding(.horizontal, 6).padding(.vertical, 3)
            }
            Text(peak > 0 ? "×\(set.reps)" : setDescription(set))
                .font(.caption.monospacedDigit())
                .foregroundStyle(focus ? Brand.accent : Brand.secondary)
        }
        .lineLimit(1).minimumScaleFactor(0.72)
        .padding(.bottom, 4)
        .frame(maxWidth: .infinity, minHeight: 44)
        .overlay(alignment: .bottom) {
            if focus {
                Plate(cut: 2).fill(Brand.accent).frame(height: 3)
                    .matchedGeometryEffect(id: "cursor", in: cursorTrack)
            }
        }
        .contentShape(Rectangle())
    }
}

/// For bodyweight work each notch is a repetition. Long sets share a
/// continuous relative bar so the notches never turn into visual noise.
private struct RepMarks: View {
    let reps: Int
    let peak: Int
    let tint: Color
    let filled: Bool

    var body: some View {
        Canvas { context, size in
            let notches = peak <= 20
            let slot = size.width / CGFloat(max(1, peak))
            let gap = min(3, slot * 0.22)
            for index in 0..<(notches ? reps : 1) {
                let width = notches ? slot - gap : CGFloat(reps) * slot
                let rect = CGRect(x: CGFloat(index) * slot, y: 0.5, width: width, height: size.height - 1)
                let path = Plate(cut: 2).path(in: rect)
                context.fill(path, with: .color(tint.opacity(filled ? 1 : 0.2)))
                if !filled { context.stroke(path, with: .color(tint), lineWidth: 0.7) }
            }
        }
        .frame(maxWidth: 110).frame(height: 17).accessibilityHidden(true)
    }
}

/// A miniature record of completed sets in the journal. Height follows load
/// (or reps for an unweighted lift), gaps mark changes of exercise.
struct SessionTrace: View {
    let session: TrainingSession

    var body: some View {
        Canvas { context, size in
            let logged = session.completed
            guard !logged.isEmpty else { return }
            let amounts = logged.map { $0.actual.load > 0 ? $0.actual.load : Double($0.actual.reps) }
            let high = amounts.max() ?? 1
            let gaps = Set(logged.map(\.exercise)).count - 1
            let step = min(9, size.width / CGFloat(logged.count + gaps))
            var x = 0.0
            for (index, set) in logged.enumerated() {
                if index > 0 && set.exercise != logged[index - 1].exercise { x += step }
                let height = 4 + (size.height - 4) * amounts[index] / high
                let bar = CGRect(x: x, y: size.height - height, width: max(1, step * 0.72), height: height)
                let path = Plate(cut: 2).path(in: bar)
                let ink = set.actual.isWarmup ? Brand.control : Brand.color(for: set.exercise.muscle.group)
                context.fill(path, with: .color(ink))
                x += step
            }
        }
        .frame(height: 24)
        .accessibilityHidden(true)
    }
}
