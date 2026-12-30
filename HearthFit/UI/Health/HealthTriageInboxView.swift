import SwiftUI

/// Duplicate Triage Inbox + State 8 Offline Triage Conflict resolution:
/// preservation guarantee, totals warning banner when pending duplicates exist,
/// non-destructive Merge + primary source picker, Keep separate, Split, Undo,
/// offline "Queued for Vault" toast suffix, and danger-accented Conflict card
/// preserving BOTH device decisions until the user picks one.
struct HealthTriageInboxView: View {
    @Binding var dashboard: HealthDashboard
    let wide: Bool
    let onOpenWorkout: (String) -> Void
    let onToast: (String) -> Void

    private struct ResolvedConflictRecord: Equatable {
        let conflict: UnifiedWorkout.Conflict
        let choseLocal: Bool
    }

    @State private var expandingMergeID: String?
    @State private var selectedPrimaryByWorkout: [String: String] = [:]
    @State private var expandedWhyByWorkout: [String: Bool] = [:]
    @State private var resolvedConflicts: [String: ResolvedConflictRecord] = [:]
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var offlineToastSuffix: String {
        dashboard.offline ? " · Queued for Vault" : ""
    }

    private var conflictIndices: [Int] {
        dashboard.workouts.indices.filter { idx in
            let w = dashboard.workouts[idx]
            return w.isConflict || resolvedConflicts[w.id] != nil
        }
    }

    private var pendingIndices: [Int] {
        dashboard.workouts.indices.filter { dashboard.workouts[$0].isPending }
    }

    private var autoMergedWorkouts: [UnifiedWorkout] {
        dashboard.workouts.filter(\.isAutoMerged)
    }

    private var manuallyResolvedIndices: [Int] {
        dashboard.workouts.indices.filter { idx in
            let w = dashboard.workouts[idx]
            return !w.isAutoMerged && !w.isPending && !w.isConflict && resolvedConflicts[w.id] == nil
        }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "Duplicate Triage",
                    subtitle: "Non-destructive · Persists across resyncs",
                    wide: wide
                )

                // Preservation Guarantee Banner
                HealthCard(tone: .accent, padding: 12) {
                    preservationBannerText
                        .font(.caption)
                        .fixedSize(horizontal: false, vertical: true)
                }

                // Totals Warning Banner when unresolved duplicates exist
                if dashboard.pendingCount > 0 {
                    HealthPlate(cut: 7, tone: .caution, padding: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("Daily totals may include possible duplicates.", systemImage: "exclamationmark.triangle")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Brand.caution)
                            Text("\(dashboard.pendingCount) overlapping workouts awaiting review. Originals are never deleted.")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                    .accessibilityIdentifier("health.triage.totalsWarning")
                }

                // State 8: Offline Triage Conflict Section
                ForEach(conflictIndices, id: \.self) { index in
                    conflictCard(index: index)
                }

                // Needs Review Queue
                IndexLabel("NEEDS REVIEW (\(pendingIndices.count))")
                    .padding(.top, 2)

                if pendingIndices.isEmpty {
                    HealthCard(padding: 14) {
                        Text("No unresolved duplicates in queue.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                } else {
                    ForEach(pendingIndices, id: \.self) { index in
                        pendingTriageCard(index: index)
                    }
                }

                // Auto-Merged & Resolved History
                IndexLabel("AUTO-MERGED & RESOLVED HISTORY")
                    .padding(.top, 4)

                ForEach(autoMergedWorkouts) { workout in
                    Button {
                        onOpenWorkout(workout.id)
                    } label: {
                        HealthCard(padding: 12) {
                            HStack(alignment: .center, spacing: 10) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(workout.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                    Text(autoMergedSubtitle(for: workout))
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                Spacer(minLength: 8)
                                HStack(spacing: 4) {
                                    Text("Inspect")
                                    Image(systemName: "chevron.right")
                                        .font(.caption2.weight(.semibold))
                                }
                                .font(.caption2.monospaced().weight(.semibold))
                                .foregroundStyle(Brand.secondary)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 5)
                                .background(Brand.raised, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                        .stroke(Brand.separator, lineWidth: 1)
                                }
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("health.triage.inspect.\(workout.id)")
                }

                ForEach(manuallyResolvedIndices, id: \.self) { index in
                    resolvedHistoryRow(index: index)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
        }
        .pageSurface()
        .modifier(CompactInlineNavModifier(wide: wide))
        .accessibilityIdentifier("health.detail.triage")
    }

    private var preservationBannerText: Text {
        let base = Text("Preservation guarantee: ")
            .fontWeight(.semibold)
            .foregroundStyle(Brand.text)
            + Text("Original source records are never deleted. Manual merge, split, and primary choices persist across resyncs.")
            .foregroundStyle(Brand.text)
        if dashboard.offline {
            return base
                + Text(" Offline mode: actions queue locally for Mac mini Vault.")
                .fontWeight(.semibold)
                .foregroundStyle(Brand.caution)
        }
        return base
    }

    private func conflictCard(index: Int) -> some View {
        let workout = dashboard.workouts[index]
        let activeConflict = workout.conflictDetail
        let resolvedRecord = resolvedConflicts[workout.id]
        let conflict = activeConflict ?? resolvedRecord?.conflict
        let isUnresolved = activeConflict != nil

        return HealthPlate(cut: 9, tone: isUnresolved ? .danger : .success, padding: 14) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 8) {
                    IndexLabel(
                        "OFFLINE TRIAGE CONFLICT",
                        tint: isUnresolved ? Brand.danger : Brand.success
                    )
                    Spacer(minLength: 8)
                    HealthChip(
                        text: isUnresolved ? "Pick 1 decision" : "Resolved",
                        tone: isUnresolved ? .danger : .success,
                        compact: true
                    )
                }

                Text(workout.title)
                    .font(.headline)
                    .foregroundStyle(Brand.text)

                if !workout.subtitle.isEmpty {
                    Text(workout.subtitle)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                }

                (Text("Two devices resolved this pair offline before syncing. ")
                    .foregroundStyle(Brand.secondary)
                 + Text("Newest never wins silently")
                    .fontWeight(.semibold)
                    .foregroundStyle(Brand.text)
                 + Text(" — both decisions stay preserved until you choose one.")
                    .foregroundStyle(Brand.secondary))
                .font(.caption)
                .fixedSize(horizontal: false, vertical: true)

                if let conflict {
                    HStack(alignment: .top, spacing: 10) {
                        conflictChoiceTile(
                            device: conflict.localDevice,
                            time: conflict.localTime,
                            label: describeChoice(conflict.local, in: workout),
                            highlighted: resolvedRecord?.choseLocal == true
                        )
                        conflictChoiceTile(
                            device: conflict.remoteDevice,
                            time: conflict.remoteTime,
                            label: describeChoice(conflict.remote, in: workout),
                            highlighted: resolvedRecord?.choseLocal == false
                        )
                    }
                    .fixedSize(horizontal: false, vertical: true)

                    if isUnresolved {
                        HStack(spacing: 8) {
                            Button {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    resolvedConflicts[workout.id] = ResolvedConflictRecord(
                                        conflict: conflict,
                                        choseLocal: true
                                    )
                                    dashboard.workouts[index].resolveConflict(useLocal: true)
                                }
                                onToast("Applied \(conflict.localDevice) (\(shortChoiceName(conflict.local))) decision · Originals preserved\(offlineToastSuffix)")
                            } label: {
                                Text("Keep \(conflict.localDevice) (\(shortChoiceName(conflict.local)))")
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.82)
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7, compact: true))
                            .accessibilityIdentifier("health.triage.conflict.keepLocal")

                            Button {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    resolvedConflicts[workout.id] = ResolvedConflictRecord(
                                        conflict: conflict,
                                        choseLocal: false
                                    )
                                    dashboard.workouts[index].resolveConflict(useLocal: false)
                                }
                                onToast("Applied \(conflict.remoteDevice) (\(shortChoiceName(conflict.remote))) decision · Originals preserved\(offlineToastSuffix)")
                            } label: {
                                Text("Keep \(conflict.remoteDevice) (\(shortChoiceName(conflict.remote)))")
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.82)
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 7, compact: true))
                            .accessibilityIdentifier("health.triage.conflict.keepRemote")
                        }
                    } else if let resolvedRecord {
                        let appliedText = resolvedRecord.choseLocal
                            ? "\(conflict.localDevice) (\(shortChoiceName(conflict.local)))"
                            : "\(conflict.remoteDevice) (\(shortChoiceName(conflict.remote)))"
                        HStack(alignment: .center, spacing: 8) {
                            Text("Applied \(appliedText) decision · No originals deleted.")
                                .font(.caption)
                                .foregroundStyle(Brand.success)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 8)
                            Button("Undo") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.workouts[index].undo()
                                    resolvedConflicts.removeValue(forKey: workout.id)
                                }
                                onToast("Restored offline triage conflict · Both decisions kept")
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("health.triage.conflict.undo")
                        }
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.triage.conflict.\(workout.id)")
    }

    private func conflictChoiceTile(device: String, time: String, label: String, highlighted: Bool) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            IndexLabel("\(device) · \(time)")
            Text(label)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.text)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(10)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(highlighted ? Brand.success : Brand.separator, lineWidth: highlighted ? 1.5 : 1)
        }
    }

    private func pendingTriageCard(index: Int) -> some View {
        let workout = dashboard.workouts[index]
        let isExpandingMerge = expandingMergeID == workout.id
        let selectedPrimaryID = selectedPrimaryByWorkout[workout.id]
            ?? workout.recordings.max(by: { $0.richness < $1.richness })?.id
            ?? workout.recordings.first?.id
        let whyBinding = Binding<Bool>(
            get: { expandedWhyByWorkout[workout.id] ?? false },
            set: { expandedWhyByWorkout[workout.id] = $0 }
        )

        return HealthCard(tone: .caution, padding: 14) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 8) {
                    Text(workout.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    Spacer(minLength: 8)
                    HealthChip(text: "Needs review", tone: .caution, compact: true)
                }

                if let reason = workout.triageReason {
                    Text(reason)
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                // Side-by-side source summaries (Zero visible richness scores)
                HStack(alignment: .top, spacing: 8) {
                    ForEach(workout.recordings) { recording in
                        VStack(alignment: .leading, spacing: 3) {
                            Text(recording.source)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(Brand.text)
                            if !recording.windowText.isEmpty || !recording.durationText.isEmpty {
                                Text("\(recording.windowText) · \(recording.durationText)")
                                    .font(.caption2)
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.secondary)
                            } else {
                                Text(recording.summary)
                                    .font(.caption2)
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.secondary)
                            }
                            if !recording.plainCapabilities.isEmpty {
                                Text(recording.plainCapabilities)
                                    .font(.caption2)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        .padding(9)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                }
                .fixedSize(horizontal: false, vertical: true)

                // Collapsed "Why this source?" disclosure for scoring details
                if !workout.richnessDisclosure.isEmpty {
                    DisclosureGroup(isExpanded: whyBinding) {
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
                                .foregroundStyle(whyBinding.wrappedValue ? Brand.text : Brand.secondary)
                            Spacer(minLength: 8)
                            Text("Scoring details")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                    .tint(Brand.secondary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(Brand.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(Brand.separator, lineWidth: 1)
                    }
                    .accessibilityIdentifier("health.triage.why.\(workout.id)")
                }

                if isExpandingMerge {
                    VStack(alignment: .leading, spacing: 8) {
                        IndexLabel("CHOOSE PRIMARY SOURCE")
                        WrapLayout(spacing: 8, lineSpacing: 8) {
                            ForEach(workout.recordings) { recording in
                                let picked = selectedPrimaryID == recording.id
                                Button(recording.source) {
                                    selectedPrimaryByWorkout[workout.id] = recording.id
                                }
                                .buttonStyle(
                                    HealthPlateButtonStyle(
                                        variant: picked ? .accent : .secondary,
                                        cut: 6,
                                        compact: true
                                    )
                                )
                                .accessibilityAddTraits(picked ? .isSelected : [])
                            }
                        }
                        HStack(spacing: 10) {
                            Button("Confirm merge") {
                                let chosen = selectedPrimaryID
                                let chosenName = workout.recordings.first(where: { $0.id == chosen })?.source ?? workout.primarySourceName
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.workouts[index].merge(primary: chosen)
                                    expandingMergeID = nil
                                }
                                onToast("Merged \(workout.title) (Primary: \(chosenName))\(offlineToastSuffix)")
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7, compact: true))
                            .accessibilityIdentifier("health.triage.confirmMerge.\(workout.id)")

                            Button("Cancel") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    expandingMergeID = nil
                                }
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(10)
                    .background(Brand.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(HealthTheme.accentBorder, lineWidth: 1)
                    }
                } else {
                    HStack(spacing: 8) {
                        Button("Merge") {
                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                expandingMergeID = workout.id
                            }
                        }
                        .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7, compact: true))
                        .accessibilityIdentifier("health.triage.merge.\(workout.id)")

                        Button("Keep separate") {
                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                dashboard.workouts[index].keepSeparate()
                            }
                            onToast("Kept \(workout.title) as separate entries\(offlineToastSuffix)")
                        }
                        .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 7, compact: true))
                        .accessibilityIdentifier("health.triage.separate.\(workout.id)")
                    }
                }
            }
        }
        .accessibilityIdentifier("health.triage.item.\(workout.id)")
    }

    private func resolvedHistoryRow(index: Int) -> some View {
        let workout = dashboard.workouts[index]
        let isMerged: Bool
        if case .merged = workout.decision {
            isMerged = true
        } else {
            isMerged = false
        }

        return HealthCard(padding: 12) {
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(workout.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    Text(isMerged
                         ? "Merged · Primary: \(workout.primarySourceName)"
                         : "Kept as \(workout.recordings.count) separate entries")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
                Spacer(minLength: 8)
                HStack(spacing: 10) {
                    if isMerged {
                        Button("Split") {
                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                dashboard.workouts[index].split()
                            }
                            onToast("Split \(workout.title) into separate entries\(offlineToastSuffix)")
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.secondary)
                        .buttonStyle(.plain)
                    }
                    if workout.canUndo {
                        Button("Undo") {
                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                dashboard.workouts[index].undo()
                            }
                            onToast("Restored \(workout.title) to triage queue")
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("health.triage.undo.\(workout.id)")
                    }
                }
            }
        }
    }

    private func autoMergedSubtitle(for workout: UnifiedWorkout) -> String {
        guard workout.recordings.count > 1 else {
            return "Primary: \(workout.primarySourceName)"
        }
        if workout.category == .strength,
           workout.recordings.contains(where: { $0.source == "Hearth Fit" }) {
            return "Primary: \(workout.primarySourceName) · Hearth Fit sets stay attached"
        }
        if case .merged = workout.decision {
            return "Primary: \(workout.primarySourceName) · Duplicate source collapsed"
        }
        return "Primary: \(workout.primarySourceName)"
    }

    private func describeChoice(_ choice: UnifiedWorkout.Choice, in workout: UnifiedWorkout) -> String {
        switch choice {
        case .separate:
            return "Keep separate (\(workout.recordings.count) entries)"
        case .merged(let primaryID):
            let source = workout.recordings.first(where: { $0.id == primaryID })?.source ?? workout.primarySourceName
            return "Merge (Primary: \(source))"
        }
    }

    private func shortChoiceName(_ choice: UnifiedWorkout.Choice) -> String {
        switch choice {
        case .separate: "Separate"
        case .merged: "Merge"
        }
    }
}
