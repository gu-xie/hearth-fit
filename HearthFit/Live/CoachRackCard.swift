import ImageIO
import PhotosUI
import SwiftUI
import Vision

private enum RackReader {
    /// Downsample before OCR. Only numeric candidates leave this worker.
    static func read(_ data: Data) throws -> [Double] {
        guard data.count <= 32 * 1_024 * 1_024,
              let source = CGImageSourceCreateWithData(data as CFData, nil) else { throw TrainingError.invalidGym }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2_048
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
        else { throw TrainingError.invalidGym }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
        let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
        return TravelRack.candidates(from: lines)
    }
}

struct CoachRackCard: View {
    @Environment(WorkoutStore.self) private var store
    @State var labels: [Double]
    @State var unit: WeightUnit
    let stop: () -> Void
    let confirm: (TravelDraft) -> Void

    @State private var selected = Set<Double>()
    @State private var picking = false
    @State private var image: PhotosPickerItem?
    @State private var reading = false
    @State private var manual = ""
    @State private var message: String?
    @State private var preview: TravelDraft?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("One workout · Travel rack", tint: Brand.accent)
            if let preview {
                TravelWeights(draft: preview, confirm: confirm) { self.preview = nil }
            } else {
                Text("Check the pairs").font(.title2.bold())
                Text("Choose a photo or enter weights. Check both dumbbells and the unit. Only selected pairs count.")
                    .font(.subheadline)
                Button {
                    stop()
                    picking = true
                } label: {
                    Label("Read a rack photo", systemImage: "photo")
                }.buttonStyle(.bordered)
                    .photosPicker(isPresented: $picking, selection: $image, matching: .images)
                Text("Photo text is read on this iPhone. Opening Photos stops Live.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                if reading { ProgressView("Checking labels…") }
                Picker("Weight unit", selection: $unit) {
                    ForEach(WeightUnit.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented).onChange(of: unit) { selected.removeAll() }
                HStack {
                    TextField("Per dumbbell", text: $manual)
                        .keyboardType(.decimalPad).textFieldStyle(.roundedBorder)
                    Button("Add pair", action: addPair).disabled(manual.isEmpty)
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 108))], alignment: .leading) {
                    ForEach(Array(Set(labels)).sorted(), id: \.self) { weight in
                        Button {
                            if !selected.insert(weight).inserted { selected.remove(weight) }
                        } label: {
                            Label("\(weight.loadLabel) \(unit.rawValue)",
                                  systemImage: selected.contains(weight) ? "checkmark.circle.fill" : "circle")
                                .frame(minHeight: 44)
                        }.accessibilityAddTraits(selected.contains(weight) ? .isSelected : [])
                    }
                }
                if let message { Text(message).font(.footnote).foregroundStyle(Brand.caution) }
                Button("Preview \(store.split.shortTitle) day") {
                    do { preview = try store.travelDraft(TravelRack(unit: unit, weights: selected.sorted())) }
                    catch { message = "Check your pins and exercises. Travel mode needs a regular plan that works with these pairs." }
                }.buttonStyle(MainActionStyle()).disabled(selected.isEmpty || reading)
            }
        }
        .task(id: image) {
            guard let image else { return }
            reading = true
            defer { if !Task.isCancelled { reading = false } }
            do {
                guard let data = try await image.loadTransferable(type: Data.self) else { throw TrainingError.invalidGym }
                let values = try await Task.detached(priority: .userInitiated) { try RackReader.read(data) }.value
                try Task.checkCancellation()
                labels = values
                selected.removeAll()
                message = values.isEmpty ? "No clear labels found. Add pairs by hand." : "Select only the pairs you can verify."
            } catch {
                if !Task.isCancelled { message = "Couldn’t read this photo. Add pairs by hand." }
            }
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private func addPair() {
        guard let value = Double(manual.replacingOccurrences(of: ",", with: ".")),
              LoadRange.exact([value]) != nil, labels.count < 60 else {
            message = "Enter a valid weight with up to two decimal places. Maximum 60 labels."
            return
        }
        if !labels.contains(value) { labels.append(value) }
        selected.insert(value)
        manual = ""
        message = nil
    }
}

private struct TravelWeights: View {
    @Environment(WorkoutStore.self) private var store
    @State var draft: TravelDraft
    let confirm: (TravelDraft) -> Void
    let back: () -> Void

    var body: some View {
        let gym = draft.planner.gym
        let plan = try? draft.plan(using: store.log)
        VStack(alignment: .leading, spacing: 12) {
            Text("Review working weights").font(.headline)
            ForEach(draft.exercises) { exercise in
                VStack(alignment: .leading, spacing: 3) {
                    Text(exercise.title).font(.subheadline.weight(.semibold))
                    if let values = gym.range(for: exercise)?.available {
                        Picker(exercise.perHand ? "Each hand" : "Weight", selection: Binding(
                            get: { draft.weights[exercise] }, set: { draft.weights[exercise] = $0 }
                        )) {
                            Text("Choose weight").tag(nil as Double?)
                            ForEach(values, id: \.self) { value in
                                Text("\(value.loadLabel) \(gym.unit.rawValue)\(exercise.perHand ? " each" : "")")
                                    .tag(Optional(value))
                            }
                        }.pickerStyle(.menu)
                    } else { Text("Bodyweight").font(.footnote).foregroundStyle(Brand.secondary) }
                }
            }
            if let plan {
                Text("About \(plan.timing.estimatedMinutes) min · \(plan.timing.workSets) work sets · \(plan.timing.warmups) warm-ups")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(plan.timing.estimatedMinutes > plan.minutes ? Brand.caution : Brand.text)
            }
            Text("Your usual gym returns after you end this workout.").font(.footnote).foregroundStyle(Brand.secondary)
            Button("Start travel workout") { confirm(draft) }.buttonStyle(MainActionStyle()).disabled(plan == nil)
            Button("Review equipment", action: back).frame(minHeight: 44)
        }
    }
}
