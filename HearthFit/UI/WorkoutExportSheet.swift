import SwiftUI
import UniformTypeIdentifiers
#if canImport(UIKit)
import UIKit
#endif

enum WorkoutExportSource {
    case session(TrainingSession)
    case routine(SavedRoutine, gym: Gym?)
    case plan(WorkoutPlan, title: String? = nil, unresolved: Set<Exercise> = [])

    func document(options: WorkoutExportOptions) -> WorkoutExportDocument {
        switch self {
        case .session(let session):
            WorkoutExportFormatter.format(session: session, options: options)
        case .routine(let routine, let gym):
            WorkoutExportFormatter.format(routine: routine, gym: gym, options: options)
        case .plan(let plan, let title, let unresolved):
            WorkoutExportFormatter.format(plan: plan, title: title, unresolved: unresolved, options: options)
        }
    }

    var hasRIRData: Bool {
        switch self {
        case .session(let session):
            session.completed.contains {
                guard let rir = $0.repsInReserve else { return false }
                return (0...4).contains(rir)
            }
        case .routine, .plan:
            false
        }
    }

    var hasWarmups: Bool {
        switch self {
        case .session(let session):
            session.completed.contains { $0.actual.isWarmup }
        case .routine(let routine, _):
            routine.lifts.contains { $0.sets.contains(where: \.isWarmup) }
        case .plan(let plan, _, _):
            plan.lifts.contains { $0.sets.contains(where: \.isWarmup) }
        }
    }
}

struct ExportedWorkoutCardImage: Transferable {
    let pngData: Data
    let suggestedFilename: String

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .png) { image in
            image.pngData
        }
        .suggestedFileName { image in
            image.suggestedFilename
        }
    }
}

@MainActor
private func renderWorkoutLogCardPNG(for document: WorkoutExportDocument) -> Data? {
    let renderer = ImageRenderer(content: WorkoutLogCardView(document: document))
    renderer.scale = 2.0
    #if canImport(UIKit)
    return renderer.uiImage?.pngData()
    #else
    return nil
    #endif
}

private func copyToClipboard(_ text: String) {
    #if canImport(UIKit)
    UIPasteboard.general.string = text
    #endif
}

struct WorkoutExportActions: View {
    let source: WorkoutExportSource

    @State private var showSheet = false
    @State private var copied = false
    @State private var copyTrigger = 0
    @State private var resetTask: Task<Void, Never>?

    init(source: WorkoutExportSource) {
        self.source = source
    }

    init(session: TrainingSession) {
        self.source = .session(session)
    }

    init(routine: SavedRoutine, gym: Gym? = nil) {
        self.source = .routine(routine, gym: gym)
    }

    init(plan: WorkoutPlan, title: String? = nil, unresolved: Set<Exercise> = []) {
        self.source = .plan(plan, title: title, unresolved: unresolved)
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                copyButton(fixedLabel: true)
                exportButton(fixedLabel: true)
            }
            VStack(spacing: 8) {
                copyButton(fixedLabel: false)
                exportButton(fixedLabel: false)
            }
        }
        .sheet(isPresented: $showSheet) {
            WorkoutExportSheet(source: source)
        }
        .onDisappear {
            resetTask?.cancel()
            resetTask = nil
        }
    }

    private func copyButton(fixedLabel: Bool) -> some View {
        Button {
            let document = source.document(options: .init())
            copyToClipboard(document.plainText)
            copyTrigger += 1
            copied = true
            resetTask?.cancel()
            resetTask = Task { @MainActor in
                try? await Task.sleep(for: .seconds(2))
                guard !Task.isCancelled else { return }
                copied = false
            }
        } label: {
            Label(copied ? "Copied" : "Copy for Bevel", systemImage: copied ? "checkmark" : "doc.on.doc")
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(fixedLabel ? 1.0 : 0.85)
                .fixedSize(horizontal: fixedLabel, vertical: false)
                .padding(.horizontal, 10)
                .frame(maxWidth: .infinity, minHeight: 44)
                .foregroundStyle(Brand.onAccent)
                .background(copied ? Brand.success : Brand.accent, in: Plate(cut: 7))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .sensoryFeedback(.success, trigger: copyTrigger)
        .accessibilityIdentifier("copyForBevel")
    }

    private func exportButton(fixedLabel: Bool) -> some View {
        Button {
            showSheet = true
        } label: {
            Label("Export / Image", systemImage: "square.and.arrow.up")
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(fixedLabel ? 1.0 : 0.85)
                .fixedSize(horizontal: fixedLabel, vertical: false)
                .padding(.horizontal, 10)
                .frame(maxWidth: .infinity, minHeight: 44)
                .foregroundStyle(Brand.text)
                .background(Brand.raised, in: Plate(cut: 7))
                .overlay {
                    Plate(cut: 7).stroke(Brand.separator, lineWidth: 0.8)
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("openBevelExport")
    }
}

struct WorkoutExportSheet: View {
    @Environment(\.dismiss) private var dismiss

    let source: WorkoutExportSource

    @State private var includeWarmups = true
    @State private var includeRPE = true
    @State private var copied = false
    @State private var copyTrigger = 0
    @State private var resetTask: Task<Void, Never>?
    @State private var cardPNG: Data?

    init(source: WorkoutExportSource) {
        self.source = source
    }

    init(session: TrainingSession) {
        self.source = .session(session)
    }

    init(routine: SavedRoutine, gym: Gym? = nil) {
        self.source = .routine(routine, gym: gym)
    }

    init(plan: WorkoutPlan, title: String? = nil, unresolved: Set<Exercise> = []) {
        self.source = .plan(plan, title: title, unresolved: unresolved)
    }

    private var options: WorkoutExportOptions {
        WorkoutExportOptions(includeWarmups: includeWarmups, includeRPE: includeRPE)
    }

    private var document: WorkoutExportDocument {
        source.document(options: options)
    }

    private var shareFilename: String {
        let cleaned = document.title
            .lowercased()
            .replacingOccurrences(of: "— hearth fit", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: #"[^a-z0-9]+"#, with: "-", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        return cleaned.isEmpty ? "hearth-fit-workout.png" : "\(cleaned)-hearth-fit.png"
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Paste into Bevel Intelligence / Describe a Routine, or share the log card image into Bevel’s Log Workout → Import a Photo.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    if source.hasWarmups || source.hasRIRData {
                        VStack(spacing: 0) {
                            if source.hasWarmups {
                                Toggle("Include warm-up sets", isOn: $includeWarmups)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(Brand.text)
                                    .tint(Brand.accent)
                                    .padding(.vertical, 8)
                            }
                            if source.hasWarmups && source.hasRIRData {
                                Rule()
                            }
                            if source.hasRIRData {
                                Toggle("Include RPE (from RIR)", isOn: $includeRPE)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(Brand.text)
                                    .tint(Brand.accent)
                                    .padding(.vertical, 8)
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 4)
                        .background(Brand.surface, in: Plate(cut: 8))
                        .overlay {
                            Plate(cut: 8).stroke(Brand.separator, lineWidth: 0.7)
                        }
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            IndexLabel("Bevel Export Preview")
                            Spacer()
                            if let volume = document.totalVolumeDisplay {
                                IndexLabel(volume, tint: Brand.accent)
                            }
                        }
                        Text(document.plainText)
                            .font(.caption.monospaced())
                            .foregroundStyle(Brand.text)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Brand.surface, in: Plate(cut: 8))
                    .overlay {
                        Plate(cut: 8).stroke(Brand.accent.opacity(0.45), lineWidth: 0.9)
                    }

                    VStack(spacing: 10) {
                        Button {
                            copyToClipboard(document.plainText)
                            copyTrigger += 1
                            copied = true
                            resetTask?.cancel()
                            resetTask = Task { @MainActor in
                                try? await Task.sleep(for: .seconds(2))
                                guard !Task.isCancelled else { return }
                                copied = false
                            }
                        } label: {
                            Label(
                                copied ? "Copied to clipboard" : "Copy workout text",
                                systemImage: copied ? "checkmark.circle.fill" : "doc.on.doc"
                            )
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .foregroundStyle(Brand.onAccent)
                            .background(copied ? Brand.success : Brand.accent, in: Plate(cut: 9))
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .sensoryFeedback(.success, trigger: copyTrigger)
                        .accessibilityIdentifier("exportCopyText")

                        if let data = cardPNG {
                            let exported = ExportedWorkoutCardImage(
                                pngData: data,
                                suggestedFilename: shareFilename
                            )
                            let sharePreview: SharePreview<Image, Never> = {
                                #if canImport(UIKit)
                                if let uiImage = UIImage(data: data) {
                                    return SharePreview(document.title, image: Image(uiImage: uiImage))
                                }
                                #endif
                                return SharePreview(document.title, image: Image(systemName: "photo"))
                            }()
                            ShareLink(
                                item: exported,
                                preview: sharePreview
                            ) {
                                Label("Share log card image", systemImage: "photo.badge.arrow.down")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity, minHeight: 46)
                                    .foregroundStyle(Brand.text)
                                    .background(Brand.raised, in: Plate(cut: 9))
                                    .overlay {
                                        Plate(cut: 9).stroke(Brand.separator, lineWidth: 0.9)
                                    }
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("exportShareImage")
                        } else {
                            Label("Preparing log card image…", systemImage: "photo")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .foregroundStyle(Brand.secondary)
                                .background(Brand.raised, in: Plate(cut: 9))
                                .accessibilityIdentifier("exportShareImage")
                        }
                    }
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 12)
                .frame(maxWidth: 640)
                .frame(maxWidth: .infinity)
            }
            .pageSurface()
            .navigationTitle("Export for Bevel")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("closeBevelExport")
                }
            }
            .task(id: document) {
                cardPNG = renderWorkoutLogCardPNG(for: document)
            }
            .onDisappear {
                resetTask?.cancel()
                resetTask = nil
            }
        }
    }
}

/// High-contrast light-paper print card sized for crisp OCR in Bevel's Import a Photo.
struct WorkoutLogCardView: View {
    let document: WorkoutExportDocument

    private let ink = Color(red: 16 / 255, green: 25 / 255, blue: 37 / 255)
    private let mutedInk = Color(red: 71 / 255, green: 85 / 255, blue: 105 / 255)
    private let steel = Color(red: 9 / 255, green: 100 / 255, blue: 187 / 255)
    private let hairline = Color(red: 203 / 255, green: 213 / 255, blue: 225 / 255)
    private let panelTint = Color(red: 241 / 255, green: 245 / 255, blue: 249 / 255)

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 4) {
                Text("HEARTH FIT · WORKOUT LOG")
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .tracking(1.1)
                    .foregroundStyle(steel)
                Text(document.title.replacingOccurrences(of: " — Hearth Fit", with: ""))
                    .font(.system(size: 22, weight: .bold))
                    .foregroundStyle(ink)
                    .fixedSize(horizontal: false, vertical: true)
                Text(document.subtitle)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(mutedInk)
            }

            Rectangle()
                .fill(steel)
                .frame(height: 2)

            VStack(alignment: .leading, spacing: 10) {
                ForEach(document.entries) { entry in
                    entryBlock(entry)
                }
            }

            summaryFooter
        }
        .padding(22)
        .frame(width: 420, alignment: .leading)
        .background(Color.white)
    }

    private func entryBlock(_ entry: WorkoutExportEntry) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .center, spacing: 8) {
                Text(entry.label)
                    .font(.system(size: 12, weight: .bold, design: .monospaced))
                    .foregroundStyle(Color.white)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(steel, in: Plate(cut: 3))
                    .fixedSize()

                Text(entry.canonicalName)
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundStyle(ink)
                    .fixedSize(horizontal: false, vertical: true)

                Spacer(minLength: 4)

                if entry.isCore {
                    Text("CORE")
                        .font(.system(size: 9.5, weight: .bold, design: .monospaced))
                        .foregroundStyle(steel)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .overlay {
                            RoundedRectangle(cornerRadius: 3)
                                .stroke(steel.opacity(0.6), lineWidth: 0.8)
                        }
                        .fixedSize()
                }
            }

            if let partner = entry.supersetPartnerLabel {
                Text(partner)
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(steel)
                    .padding(.leading, 2)
            }

            VStack(alignment: .leading, spacing: 3) {
                ForEach(entry.sets) { set in
                    setRow(set)
                }
            }
            .padding(.top, 2)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(panelTint, in: Plate(cut: 5))
        .overlay {
            Plate(cut: 5).stroke(hairline, lineWidth: 0.9)
        }
    }

    private func setRow(_ set: ExportedSet) -> some View {
        let repsText: String = {
            if set.loadDisplay == "Bodyweight" || set.loadDisplay == "Resistance band" {
                return "\(set.reps) \(set.reps == 1 ? "rep" : "reps")"
            }
            return "× \(set.reps)"
        }()

        return HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(set.isWarmup ? "Warm-up \(set.index)" : "Set \(set.index)")
                .font(.system(size: 12, weight: set.isWarmup ? .medium : .semibold, design: .monospaced))
                .foregroundStyle(set.isWarmup ? mutedInk : ink)
                .frame(width: 78, alignment: .leading)

            Text(set.loadDisplay)
                .font(.system(size: 12.5, weight: set.isWarmup ? .regular : .semibold))
                .foregroundStyle(set.isWarmup ? mutedInk : ink)
                .monospacedDigit()

            Text(repsText)
                .font(.system(size: 12.5, weight: set.isWarmup ? .regular : .semibold))
                .foregroundStyle(set.isWarmup ? mutedInk : ink)
                .monospacedDigit()

            Spacer(minLength: 4)

            if let rpe = set.rpe {
                Text("RPE \(rpe)")
                    .font(.system(size: 10.5, weight: .bold, design: .monospaced))
                    .foregroundStyle(steel)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.white, in: RoundedRectangle(cornerRadius: 3))
                    .overlay {
                        RoundedRectangle(cornerRadius: 3)
                            .stroke(steel.opacity(0.45), lineWidth: 0.7)
                    }
                    .fixedSize()
            }
        }
    }

    private var summaryFooter: some View {
        let setsLabel = document.workingSetCount == 1 ? "1 working set" : "\(document.workingSetCount) working sets"
        let exercisesLabel = document.exerciseCount == 1 ? "1 exercise" : "\(document.exerciseCount) exercises"

        return HStack(alignment: .center, spacing: 10) {
            Text("\(setsLabel) · \(exercisesLabel)")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(ink)
                .monospacedDigit()
            Spacer(minLength: 4)
            if let volume = document.totalVolumeDisplay {
                Text("\(volume) volume")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(steel)
                    .monospacedDigit()
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity)
        .background(panelTint, in: Plate(cut: 4))
        .overlay {
            Plate(cut: 4).stroke(hairline, lineWidth: 0.9)
        }
    }
}
