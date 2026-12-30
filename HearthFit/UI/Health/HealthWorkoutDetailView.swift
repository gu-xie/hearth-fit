import SwiftUI

/// Unified Workout Detail view: plain-language primary source attribution with
/// ZERO visible richness scores on the main view, collapsed "Why this source?"
/// DisclosureGroup holding deterministic scoring details, interactive "Pick
/// primary source" (Manual override · Persists across resyncs), and "Split
/// merge" with inline confirmation and live Undo.
struct HealthWorkoutDetailView: View {
    @Binding var workout: UnifiedWorkout
    let contributor: HealthDashboard.StrainContributor?
    let wide: Bool
    let onOpenEffort: (String) -> Void
    let onToast: (String) -> Void

    @State private var showWhySource = false
    @State private var confirmingSplit = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var plainSourceSentence: String {
        if workout.manualPrimaryOverride {
            if let primary = workout.primaryRecording, !primary.plainCapabilities.isEmpty {
                return "\(primary.plainCapabilities); other linked recordings remain preserved."
            }
            return "Selected as primary manually; linked recordings remain preserved."
        }
        if !workout.plainSourceReason.isEmpty {
            return workout.plainSourceReason
        }
        return workout.primaryRecording?.plainCapabilities ?? "All original recordings remain preserved."
    }

    private var attributionRows: [UnifiedWorkout.FieldAttribution] {
        var rows = workout.fieldAttributions
        if let contributor,
           !rows.contains(where: { $0.field.localizedCaseInsensitiveContains("effort") }) {
            rows.append(
                UnifiedWorkout.FieldAttribution(
                    id: "effort-review",
                    field: "Effort Review",
                    value: "\(contributor.effort)/10 (\(contributor.isReviewed ? "reviewed" : "default"))",
                    sourceOrReason: "Hearth Fit"
                )
            )
        }
        return rows
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: workout.title,
                    subtitle: "Unified canonical workout",
                    wide: wide
                )

                // Hero Plain-Language Source Attribution Plate (Zero Visible Scores)
                HealthPlate(cut: 9, tone: .accent, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .center, spacing: 10) {
                            Text(workout.title)
                                .font(.title3.weight(.semibold))
                                .foregroundStyle(Brand.text)
                            Spacer(minLength: 8)
                            if let load = contributor?.load {
                                HealthChip(text: String(format: "+%.1f load", load), tone: .accent)
                            }
                        }

                        if !workout.subtitle.isEmpty {
                            Text(workout.subtitle)
                                .font(.caption)
                                .monospacedDigit()
                                .foregroundStyle(Brand.secondary)
                        }

                        Rule()

                        Text("Primary source: \(workout.primarySourceName)")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                            .accessibilityIdentifier("health.workout.primarySource")

                        Text(plainSourceSentence)
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        if workout.manualPrimaryOverride {
                            HealthChip(
                                text: "Manual override · Persists across resyncs",
                                tone: .success,
                                compact: true
                            )
                            .accessibilityIdentifier("health.workout.manualOverride")
                        }

                        if workout.decision == .separate {
                            HealthChip(
                                text: "Split into separate timeline entries",
                                tone: .caution,
                                compact: true
                            )
                        }

                        // Collapsed by default — ONLY place deterministic richness scores appear
                        if !workout.richnessDisclosure.isEmpty {
                            DisclosureGroup(isExpanded: $showWhySource) {
                                Text(workout.richnessDisclosure)
                                    .font(.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.text)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.top, 8)
                            } label: {
                                HStack {
                                    Text("Why this source?")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(showWhySource ? Brand.text : Brand.secondary)
                                    Spacer(minLength: 8)
                                    Text(showWhySource ? "Hide" : "Details")
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                }
                            }
                            .tint(Brand.secondary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 10)
                            .background(Brand.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Brand.separator, lineWidth: 1)
                            }
                            .accessibilityIdentifier("health.workout.whyThisSource")
                        }
                    }
                }

                // Effort Review Card
                if let contributor {
                    HealthCard(padding: 14) {
                        HStack(alignment: .center, spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                IndexLabel("EFFORT REVIEW (LINEAR STRAIN)")
                                Text(effortSummaryText(contributor))
                                    .font(.subheadline.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.text)
                            }
                            Spacer(minLength: 8)
                            Button(contributor.isReviewed ? "Edit" : "Add review") {
                                onOpenEffort(contributor.id)
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 6, compact: true))
                            .accessibilityIdentifier("health.workout.effortReview")
                        }
                    }
                }

                // Field-by-Field Attribution Table
                if !attributionRows.isEmpty {
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 8) {
                            IndexLabel("FIELD ATTRIBUTION")

                            HStack(spacing: 8) {
                                Text("FIELD")
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                Text("VALUE")
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                Text("SOURCE / REASON")
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .font(.system(size: 10, weight: .semibold, design: .monospaced))
                            .tracking(0.5)
                            .foregroundStyle(Brand.secondary)
                            .padding(.top, 2)

                            Rule()

                            ForEach(Array(attributionRows.enumerated()), id: \.element.id) { index, row in
                                HStack(alignment: .top, spacing: 8) {
                                    Text(row.field)
                                        .font(.caption)
                                        .foregroundStyle(Brand.text)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    Text(row.value)
                                        .font(.caption.weight(.semibold))
                                        .monospacedDigit()
                                        .foregroundStyle(row.value == "—" ? Brand.control : Brand.text)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    Text(row.sourceOrReason)
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }
                                .padding(.vertical, 4)

                                if index < attributionRows.count - 1 {
                                    Rule()
                                }
                            }
                        }
                    }
                }

                // Interactive Pick Primary Source + Split Merge + Live Undo
                if workout.recordings.count > 1 {
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 10) {
                            IndexLabel("PICK PRIMARY SOURCE")

                            WrapLayout(spacing: 8, lineSpacing: 8) {
                                ForEach(workout.recordings) { recording in
                                    let isCurrentPrimary = workout.decision == .merged(primary: recording.id)
                                    Button(recording.source) {
                                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                            if case .merged = workout.decision {
                                                workout.pickPrimary(recording.id)
                                            } else {
                                                workout.merge(primary: recording.id)
                                                workout.pickPrimary(recording.id)
                                            }
                                            confirmingSplit = false
                                        }
                                        onToast("Primary source set to \(recording.source) · Persists across resyncs")
                                    }
                                    .buttonStyle(
                                        HealthPlateButtonStyle(
                                            variant: isCurrentPrimary ? .accent : .secondary,
                                            cut: 6,
                                            compact: true
                                        )
                                    )
                                    .accessibilityAddTraits(isCurrentPrimary ? .isSelected : [])
                                    .accessibilityIdentifier("health.workout.primary.\(recording.id)")
                                }
                            }

                            Rule()

                            if confirmingSplit {
                                VStack(alignment: .leading, spacing: 8) {
                                    Text("Split into separate entries? Originals stay safe.")
                                        .font(.caption)
                                        .foregroundStyle(Brand.caution)
                                    HStack(spacing: 10) {
                                        Button("Confirm split") {
                                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                                workout.split()
                                                confirmingSplit = false
                                            }
                                            onToast("Split into separate entries · Originals intact")
                                        }
                                        .buttonStyle(HealthPlateButtonStyle(variant: .caution, cut: 6, compact: true))
                                        .accessibilityIdentifier("health.workout.confirmSplit")

                                        Button("Cancel") {
                                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                                confirmingSplit = false
                                            }
                                        }
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(Brand.accent)
                                        .buttonStyle(.plain)
                                        .accessibilityIdentifier("health.workout.cancelSplit")
                                    }
                                }
                            } else if workout.decision == .separate {
                                HStack(spacing: 8) {
                                    Text("Kept as separate entries · Originals intact")
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                    Spacer(minLength: 8)
                                    Button("Re-merge sources") {
                                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                            workout.merge()
                                        }
                                        onToast("Sources re-merged into single canonical workout")
                                    }
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .buttonStyle(.plain)
                                    .accessibilityIdentifier("health.workout.remerge")
                                }
                            } else {
                                HStack(spacing: 8) {
                                    Text("Keep each source separate in timeline")
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                    Spacer(minLength: 8)
                                    Button("Split merge") {
                                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                            confirmingSplit = true
                                        }
                                    }
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .buttonStyle(.plain)
                                    .accessibilityIdentifier("health.workout.split")
                                }
                            }

                            if workout.canUndo {
                                Rule()
                                HStack(spacing: 8) {
                                    Text("Original records remain intact")
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                    Spacer(minLength: 8)
                                    Button("Undo") {
                                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                            workout.undo()
                                            confirmingSplit = false
                                        }
                                        onToast("Undid last source change")
                                    }
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .buttonStyle(.plain)
                                    .accessibilityIdentifier("health.workout.undo")
                                }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
        }
        .pageSurface()
        .modifier(CompactInlineNavModifier(wide: wide))
        .accessibilityIdentifier("health.detail.workout")
    }

    private func effortSummaryText(_ contributor: HealthDashboard.StrainContributor) -> String {
        let status = contributor.isReviewed ? "(reviewed)" : "(default)"
        let loadPart = contributor.load.map { String(format: "+%.1f load", $0) } ?? "—"
        return "Effort \(contributor.effort)/10 \(status) · \(loadPart)"
    }
}
