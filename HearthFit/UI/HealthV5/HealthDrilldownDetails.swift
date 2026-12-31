import SwiftUI

// MARK: - Unified Health Detail Router (Compact Push + Duo 55% Trailing Inspector)

struct HealthV5DetailView: View {
    let route: HealthV5DetailRoute
    var wide: Bool = false
    var onSelectRoute: ((HealthV5DetailRoute) -> Void)? = nil
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        switch route {
        case .readiness:
            HealthReadinessDetailView(wide: wide, onOpenWhy: onOpenWhy, onDismiss: onDismiss)
        case .sleep:
            HealthSleepDetailView(wide: wide, onOpenWhy: onOpenWhy, onDismiss: onDismiss)
        case .vitals:
            HealthVitalsDetailView(wide: wide, onOpenWhy: onOpenWhy, onDismiss: onDismiss)
        case .activityLoad:
            HealthActivityLoadDetailView(wide: wide, onSelectRoute: onSelectRoute, onOpenWhy: onOpenWhy, onDismiss: onDismiss)
        case .trends:
            HealthTrendsDetailView(wide: wide, onDismiss: onDismiss)
        case .triage:
            HealthReviewQueueView(wide: wide, onSelectRoute: onSelectRoute, onDismiss: onDismiss)
        case .workout(let workoutID):
            HealthWorkoutDetailView(workoutID: workoutID, wide: wide, onDismiss: onDismiss)
        case .postWorkout:
            PostWorkoutSummaryView(
                wide: wide,
                backLabel: "Health",
                onSelectRoute: onSelectRoute,
                onDone: onDismiss
            )
        }
    }
}

// MARK: - Shared Detail Header & Scroll Container

private struct HealthV5DetailContainer<Content: View>: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(HealthV5Store.self) private var healthV5

    let title: String
    let subtitle: String
    let whyMetric: HealthV5Metric?
    let wide: Bool
    var backLabel: String = "Health"
    var onOpenWhy: ((HealthV5Metric) -> Void)?
    var onDismiss: (() -> Void)?
    @ViewBuilder let content: Content

    var body: some View {
        Group {
            if wide {
                VStack(alignment: .leading, spacing: 14) {
                    header
                    content
                }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        header
                        content
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                    .frame(maxWidth: 640)
                    .frame(maxWidth: .infinity)
                }
                .background(HealthV5Colors.canvas.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
            }
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 8) {
            HealthV5AdaptiveRow(spacing: 8) {
                HStack(spacing: 10) {
                    if !wide {
                        Button {
                            if let onDismiss {
                                onDismiss()
                            } else {
                                dismiss()
                            }
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "chevron.left")
                                    .font(.subheadline.weight(.semibold))
                                Text(backLabel)
                                    .font(.subheadline.weight(.semibold))
                            }
                            .foregroundStyle(HealthV5Colors.accent)
                            .frame(minHeight: 36)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.detail.back")
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        Text(title)
                            .font(.headline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .accessibilityAddTraits(.isHeader)
                        Text(subtitle)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.detail.subtitle")
                    }
                }
            } trailing: {
                if let whyMetric, healthV5.snapshot.canExplain(whyMetric) {
                    let buttonText: String = {
                        if whyMetric == .readiness {
                            return healthV5.snapshot.readinessWhyButtonLabel ?? HealthV5Copy.whyNoScoreYet
                        }
                        return "How it works"
                    }()
                    Button {
                        if let onOpenWhy {
                            onOpenWhy(whyMetric)
                        } else {
                            healthV5.openWhy(whyMetric)
                        }
                    } label: {
                        HStack(spacing: 3) {
                            Text(buttonText)
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.semibold))
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("healthv5.detail.why.\(whyMetric.rawValue)")
                }
            }
            Rule()
        }
    }
}

// MARK: - Detail 1: Readiness Detail (Global Editable Sleep Goal 6.0h-10.0h, 0.5h Steps)

struct HealthReadinessDetailView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5

    var wide: Bool = false
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    var body: some View {
        let reading = healthV5.detailReading(\.readiness, current: snapshot.readiness.effectiveScore)
        let score = reading?.value
        let historical = reading?.historical == true
        let band = HealthV5ReadinessBand.from(vaultScore: score, recordedNights: snapshot.readiness.recordedNights,
                                              connection: snapshot.connection)
        let wakeHeadline = snapshot.effectiveWakeHeadline(dayPlanOverride: store.activeDayPlanOverride)
        let bedtimeText = HealthV5BedtimeFormatter.targetBedtimeText(
            bedtime: snapshot.bedtime,
            primarySleep: snapshot.primarySleepSelection?.primary
        )

        HealthV5DetailContainer(
            title: "Readiness",
            subtitle: HealthDetailLabels.readinessDetailSubtitle(reading: reading),
            whyMetric: historical ? nil : .readiness,
            wide: wide,
            onOpenWhy: onOpenWhy,
            onDismiss: onDismiss
        ) {
            HealthV5ChamferCard(
                borderColor: band == .lower ? HealthV5Colors.cautionBorder : HealthV5Colors.accentBorder,
                background: HealthV5Colors.surface
            ) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        Text(score.map(String.init) ?? "—")
                            .font(.system(.largeTitle, design: .default).weight(.semibold).monospacedDigit())
                            .foregroundStyle(score != nil ? HealthV5Colors.foreground(for: band) : HealthV5Colors.control)
                    } trailing: {
                        WrapLayout(spacing: 6, lineSpacing: 6) {
                            HealthV5ReadinessBadge(band: band)
                            HealthV5StatusTag(text: historical ? "Previous reading" : wakeHeadline, tone: .neutral, allowTruncation: true)
                                .accessibilityIdentifier("healthv5.readinessDetail.headline")
                        }
                    }

                    if !historical, let reason = snapshot.readiness.reasonSummary ?? snapshot.readiness.missingReasonsText, !reason.isEmpty {
                        Text(reason)
                            .font(.subheadline)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    HealthV5ReadinessGauge(
                        score: score,
                        band: band,
                        usualRange: snapshot.readiness.usualRange,
                        usualMedian: snapshot.readiness.usualMedian,
                        buildingNights: band == .building ? snapshot.readiness.clampedBuildingNights : nil,
                        justReachedBaseline: !historical && snapshot.readiness.justReachedBaseline,
                        unavailableCaption: score == nil
                            ? snapshot.emptyReadinessReason
                            : nil
                    )

                    Text("Needs all 3 inputs and at least 7 nights. No partial scoring: if any input is missing, Readiness shows — while available readings stay visible.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if !historical {
                // Weighted inputs (vault-provided readings only, never fabricated baselines)
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    let sdnn = snapshot.separatedHRV.sdnn.first
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Weighted inputs")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)

                        weightedInputRow(
                            title: "Heartbeat spacing · HRV (40%)",
                            subtitle: sdnn.map { s in
                                let base = s.usualMedianMs.map { " · usual \($0) ms" } ?? ""
                                return "\(s.deviceName) \(s.method.rawValue)\(base)"
                            } ?? "No HRV baseline yet",
                            value: sdnn?.todayMs.map { "\($0) ms" } ?? "—"
                        )
                        Rule()
                        weightedInputRow(
                            title: "Resting heart rate (30%)",
                            subtitle: {
                                let dev = snapshot.rhr.deviceName ?? "Overnight pulse"
                                let base = snapshot.rhr.usualMedianBpm.map { " · usual \($0) bpm" } ?? ""
                                return "\(dev)\(base)"
                            }(),
                            value: snapshot.rhr.todayBpm.map { "\($0) bpm" } ?? "—"
                        )
                        Rule()
                        weightedInputRow(
                            title: "Main sleep (30%)",
                            subtitle: "Compared with your \(snapshot.bedtime.sleepGoal.formattedHours) goal",
                            value: snapshot.primarySleepSelection?.primary.formattedAsleep ?? "—"
                        )
                    }
                }
            }

            // Global sleep goal editor (6.0h–10.0h, 0.5h steps, default 8.0h)
            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                let goalMinutes = snapshot.bedtime.sleepGoal.minutes
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Global sleep goal")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                            Text("One goal for every day (6.0h–10.0h, 0.5h steps)")
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } trailing: {
                        Text(snapshot.bedtime.sleepGoal.formattedHours)
                            .font(.title3.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .fixedSize(horizontal: true, vertical: false)
                            .accessibilityIdentifier("healthv5.sleepGoal.value")
                    }

                    Slider(
                        value: Binding(
                            get: { Double(healthV5.snapshot.bedtime.sleepGoal.minutes) / 60.0 },
                            set: { newHours in
                                let snapped = Int((newHours * 2).rounded()) * 30
                                healthV5.setSleepGoal(minutes: snapped)
                            }
                        ),
                        in: 6.0...10.0,
                        step: 0.5
                    )
                    .tint(HealthV5Colors.accent)
                    .accessibilityLabel("Global sleep goal in hours")

                    HealthV5AdaptiveRow(spacing: 10) {
                        WrapLayout(spacing: 8, lineSpacing: 8) {
                            HealthV5CompactActionButton(title: "-30 min", emphasis: .secondary) {
                                healthV5.setSleepGoal(minutes: max(HealthV5SleepGoal.minMinutes, goalMinutes - 30))
                            }
                            .accessibilityIdentifier("healthv5.sleepGoal.minus")

                            HealthV5CompactActionButton(title: "+30 min", emphasis: .secondary) {
                                healthV5.setSleepGoal(minutes: min(HealthV5SleepGoal.maxMinutes, goalMinutes + 30))
                            }
                            .accessibilityIdentifier("healthv5.sleepGoal.plus")
                        }
                    } trailing: {
                        Button("Reset 8.0h") {
                            healthV5.setSleepGoal(minutes: HealthV5SleepGoal.defaultMinutes)
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.sleepGoal.reset")
                    }

                    Text("Tonight’s bedtime: \(bedtimeText)")
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.text)
                        .accessibilityIdentifier("healthv5.sleepGoal.bedtime")
                }
            }

            Text(HealthV5Copy.notMedicalAdvice)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .frame(maxWidth: .infinity, alignment: .center)
        }
    }

    private func weightedInputRow(title: String, subtitle: String, value: String) -> some View {
        HealthV5AdaptiveRow(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.text)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        } trailing: {
            Text(value)
                .font(.subheadline.weight(.bold).monospacedDigit())
                .foregroundStyle(value == "—" ? HealthV5Colors.control : HealthV5Colors.text)
        }
    }
}

// MARK: - Detail 2: Sleep Detail (Plain-Language Selection + Separate Nap)

struct HealthSleepDetailView: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var wide: Bool = false
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    var body: some View {
        let selection = HealthV5SleepSelector.selectPrimary(from: snapshot.sleepSessions.filter { $0.asleepMinutes > 0 })
        let primary = selection?.primary
        let reading = healthV5.detailReading(\.sleepHours, current: primary?.asleepMinutes)
        let bedtimeText = HealthV5BedtimeFormatter.targetBedtimeText(
            bedtime: snapshot.bedtime,
            primarySleep: primary
        )

        HealthV5DetailContainer(
            title: "Sleep",
            subtitle: HealthDetailLabels.sleepDetailSubtitle(reading: reading),
            whyMetric: reading?.historical == true ? nil : .sleep,
            wide: wide,
            onOpenWhy: onOpenWhy,
            onDismiss: onDismiss
        ) {
            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        Text("Main sleep")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        Text("Goal \(snapshot.bedtime.sleepGoal.formattedHours)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    }

                    HealthV5AdaptiveRow(spacing: 8) {
                        Text(reading.map { HealthV5Copy.formatDuration(minutes: $0.value) } ?? "—")
                            .font(.system(.largeTitle, design: .default).weight(.semibold).monospacedDigit())
                            .foregroundStyle(reading != nil ? HealthV5Colors.text : HealthV5Colors.control)
                    } trailing: {
                        if let primary {
                            let eff = primary.efficiencyPercent.map { "\($0)% asleep · " } ?? ""
                            Text("\(eff)\(primary.formattedInBed) in bed")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                        } else if reading == nil {
                            Text(snapshot.emptySleepReason)
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    }

                    if let primary, primary.hasDetailedStages {
                        HealthV5SleepStageBar(session: primary, height: 14)

                        let stageColumns = Array(
                            repeating: GridItem(.flexible(), spacing: 8),
                            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
                        )
                        LazyVGrid(columns: stageColumns, spacing: 8) {
                            stageTile(label: "Deep", minutes: primary.deepMinutes, total: primary.inBedMinutes, color: HealthV5Colors.sleepDeep)
                            stageTile(label: "Core", minutes: primary.coreMinutes, total: primary.inBedMinutes, color: HealthV5Colors.sleepCore)
                            stageTile(label: "REM", minutes: primary.remMinutes, total: primary.inBedMinutes, color: HealthV5Colors.sleepRem)
                            stageTile(label: "Awake", minutes: primary.awakeMinutes, total: primary.inBedMinutes, color: HealthV5Colors.sleepAwake)
                        }
                    } else if primary == nil {
                        Text("No overnight sleep stages available.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
            }

            if let selection {
                HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder, background: HealthV5Colors.surface) {
                    VStack(alignment: .leading, spacing: 10) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            Text("Primary sleep session")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.secondary)
                        } trailing: {
                            HealthV5StatusTag(
                                text: selection.primary.hasDetailedStages ? "Detailed stages" : "Overnight",
                                tone: .success
                            )
                        }

                        Text(selection.reasonText)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.sleep.selectionReason")

                        let sourceCols = Array(
                            repeating: GridItem(.flexible(), spacing: 8),
                            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
                        )
                        LazyVGrid(columns: sourceCols, spacing: 8) {
                            sleepSourceBox(session: selection.primary, badge: "Selected", highlighted: true)
                            ForEach(selection.alternates) { alt in
                                sleepSourceBox(session: alt, badge: "Saved", highlighted: false)
                            }
                        }

                        if let wake = snapshot.bedtime.wakeTimeText {
                            Text("Bedtime calculation: \(wake) wake − \(snapshot.bedtime.sleepGoal.formattedHours) goal = \(bedtimeText). Originals are never deleted.")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }

                ForEach(selection.naps) { nap in
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        VStack(alignment: .leading, spacing: 6) {
                            HealthV5AdaptiveRow(spacing: 8) {
                                Text("Daytime nap")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.secondary)
                            } trailing: {
                                Text("Kept separate")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.secondary)
                            }
                            Text("\(nap.asleepMinutes) min Afternoon Nap")
                                .font(.subheadline.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                            Text("\(nap.windowText ?? "") · \(nap.deviceName) · Kept separate from overnight sleep.")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            }
        }
    }

    private func stageTile(label: String, minutes: Int?, total: Int, color: Color) -> some View {
        let mins = minutes ?? 0
        let pct = total > 0 ? Int((Double(mins) / Double(total) * 100.0).rounded()) : 0
        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 5) {
                Circle().fill(color).frame(width: 7, height: 7).accessibilityHidden(true)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
            }
            Text("\(HealthV5Copy.formatDuration(minutes: mins)) (\(pct)%)")
                .font(.subheadline.weight(.semibold).monospacedDigit())
                .foregroundStyle(HealthV5Colors.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func sleepSourceBox(session: HealthV5SleepSession, badge: String, highlighted: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(session.deviceName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 4)
                Text(badge)
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(highlighted ? HealthV5Colors.success : HealthV5Colors.secondary)
            }
            if let window = session.windowText {
                Text(window)
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(HealthV5Colors.secondary)
            }
            Text("\(session.formattedAsleep) asleep · Stages: \(session.hasDetailedStages ? "Yes" : "No")")
                .font(.caption2.monospacedDigit())
                .foregroundStyle(HealthV5Colors.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(
            highlighted ? HealthV5Colors.successSubtle : HealthV5Colors.raised,
            in: RoundedRectangle(cornerRadius: 8, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(highlighted ? HealthV5Colors.successBorder : HealthV5Colors.separator, lineWidth: 1)
        )
    }
}

// MARK: - Detail 3: Overnight Heart (HRV SDNN vs RMSSD Strictly Separate + RHR)

struct HealthVitalsDetailView: View {
    @Environment(HealthV5Store.self) private var healthV5

    var wide: Bool = false
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    @State private var selectedRange: HealthV5TrendRange = .d7
    @State private var chosenMethod: HealthV5HRVMethod?

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    var body: some View {
        let window = healthV5.trendsWindow(for: selectedRange)
        let separated = snapshot.separatedHRV
        let sdnn = separated.sdnn.first { $0.todayMs != nil }
        let rmssd = separated.rmssd.first { $0.todayMs != nil }
        let sdnnReading = healthV5.detailReading(\.hrvSDNN, current: sdnn?.todayMs)
        let rmssdReading = healthV5.detailReading(\.hrvRMSSD, current: rmssd?.todayMs)
        let rhr = healthV5.detailReading(\.rhrBpm, current: snapshot.rhr.todayBpm)
        let hasSDNN = !separated.sdnn.isEmpty || sdnnReading != nil
        let hasRMSSD = !separated.rmssd.isEmpty || rmssdReading != nil
        let selectedMethod = chosenMethod ?? HealthDetailReading.preferredMethod(
            sdnn: sdnnReading,
            rmssd: rmssdReading,
            hasSDNN: hasSDNN,
            hasRMSSD: hasRMSSD
        )
        let hrv = selectedMethod == .sdnn ? sdnnReading : rmssdReading
        let activeSeries = selectedMethod == .sdnn ? sdnn : rmssd
        let activeTrendSeries = selectedMethod == .sdnn ? window.hrvSDNN : window.hrvRMSSD

        HealthV5DetailContainer(
            title: "Overnight heart",
            subtitle: "Heartbeat spacing (HRV) and resting heart rate",
            whyMetric: hrv?.historical == true ? nil : .hrv,
            wide: wide,
            onOpenWhy: onOpenWhy,
            onDismiss: onDismiss
        ) {
            HealthV5AdaptiveRow(spacing: 10) {
                Picker("Range", selection: $selectedRange) {
                    ForEach(HealthV5TrendRange.allCases) { range in
                        Text(range.rawValue).tag(range)
                    }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("healthv5.vitals.rangePicker")
            } trailing: {
                if hasSDNN && hasRMSSD {
                    Picker("HRV Method", selection: Binding(get: { selectedMethod }, set: { chosenMethod = $0 })) {
                        Text("SDNN").tag(HealthV5HRVMethod.sdnn)
                        Text("RMSSD").tag(HealthV5HRVMethod.rmssd)
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("healthv5.vitals.methodPicker")
                }
            }

            if hasSDNN || hasRMSSD {
                HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder, background: HealthV5Colors.surface, padding: 12) {
                    Text("Why methods stay separate: SDNN and RMSSD use different formulas and produce different numbers, so Hearth Fit never merges them into one series or baseline.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            // HRV Card
            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        let titleText: String = {
                            if let activeSeries {
                                return "Heartbeat spacing · \(activeSeries.deviceName) (\(activeSeries.method.rawValue))"
                            }
                            return "Heartbeat spacing (\(selectedMethod.rawValue))"
                        }()
                        Text(titleText)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        if snapshot.canExplain(.hrv), hrv?.historical != true {
                            Button("Why?") {
                                if let onOpenWhy { onOpenWhy(.hrv) } else { healthV5.openWhy(.hrv) }
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.vitals.why.hrv")
                        }
                    }

                    if let hrv {
                        Text(hrv.label)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .accessibilityIdentifier("healthv5.vitals.hrvDate")
                    }
                    Text(hrv.map { "\($0.value) ms" } ?? "—")
                        .font(.title2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(
                            hrv != nil
                                ? (selectedMethod == .sdnn ? HealthV5Colors.hrvSDNN : HealthV5Colors.hrvRMSSD)
                                : HealthV5Colors.control
                        )
                        .accessibilityIdentifier("healthv5.vitals.hrvValue")

                    if hrv != nil {
                        HealthV5TrendChart(
                            series: activeTrendSeries,
                            tint: selectedMethod == .sdnn ? HealthV5Colors.hrvSDNN : HealthV5Colors.hrvRMSSD
                        )

                        if let baselineNote = activeTrendSeries.baselineNote {
                            Text(baselineNote)
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("healthv5.vitals.hrvBaseline")
                        }

                        if let note = activeTrendSeries.summaryNote {
                            Text(note)
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } else {
                        Text(snapshot.emptyHRVReason(for: selectedMethod))
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.vitals.hrvEmptyReason")
                    }
                }
            }

            // RHR Card
            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        let titleText = (rhr?.historical == true ? nil : snapshot.rhr.deviceName).map { "Resting heart rate · \($0)" } ?? "Resting heart rate"
                        Text(titleText)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        if snapshot.canExplain(.rhr), rhr?.historical != true {
                            Button("Why?") {
                                if let onOpenWhy { onOpenWhy(.rhr) } else { healthV5.openWhy(.rhr) }
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.vitals.why.rhr")
                        }
                    }

                    if let rhr {
                        Text(rhr.label)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .accessibilityIdentifier("healthv5.vitals.rhrDate")
                    }
                    Text(rhr.map { "\($0.value) bpm" } ?? "—")
                        .font(.title2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(rhr != nil ? HealthV5Colors.rhrPulse : HealthV5Colors.control)
                        .accessibilityIdentifier("healthv5.vitals.rhrValue")

                    if rhr != nil {
                        HealthV5TrendChart(series: window.rhrBpm, tint: HealthV5Colors.rhrPulse)

                        if let baselineNote = window.rhrBpm.baselineNote {
                            Text(baselineNote)
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("healthv5.vitals.rhrBaseline")
                        }

                        if let note = window.rhrBpm.summaryNote {
                            Text(note)
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } else {
                        Text(snapshot.emptyRHRReason)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.vitals.rhrEmptyReason")
                    }
                }
            }

            Text(HealthV5Copy.notMedicalAdvice)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .frame(maxWidth: .infinity, alignment: .center)
        }
    }
}

// MARK: - Detail 4: Daily Activity Load Detail (Raw Additive Formula + 1-10 Effort Review)

struct HealthActivityLoadDetailView: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var wide: Bool = false
    var onSelectRoute: ((HealthV5DetailRoute) -> Void)? = nil
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    @State private var effortWorkoutID: String?

    private var load: HealthV5ActivityLoad { healthV5.snapshot.activityLoad }

    var body: some View {
        HealthV5DetailContainer(
            title: "Daily activity load",
            subtitle: "Lifting, cardio, and daily steps",
            whyMetric: .activityLoad,
            wide: wide,
            onOpenWhy: onOpenWhy,
            onDismiss: onDismiss
        ) {
            HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(load.formattedTotalLoad)
                                .font(.system(.largeTitle, design: .default).weight(.semibold).monospacedDigit())
                                .foregroundStyle(load.totalLoad != nil ? HealthV5Colors.accent : HealthV5Colors.control)
                                .accessibilityIdentifier("healthv5.loadDetail.total")
                            Text(load.totalLoad != nil ? "daily activity load" : "No activity yet")
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } trailing: {
                        if let avg = load.sevenDayAverage, load.totalLoad != nil {
                            Text(String(format: "7-day avg %.1f", avg))
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    }

                    if load.totalLoad != nil {
                        HealthV5ActivityLoadBar(load: load)

                        let tileCols = Array(
                            repeating: GridItem(.flexible(), spacing: 8),
                            count: dynamicTypeSize.isAccessibilitySize ? 1 : 3
                        )
                        LazyVGrid(columns: tileCols, spacing: 8) {
                            loadTile(label: "Lifting", value: String(format: "+%.1f", load.liftingLoad), color: HealthV5Colors.loadLifting)
                            loadTile(label: "Cardio", value: String(format: "+%.1f", load.cardioLoad), color: HealthV5Colors.loadCardio)
                            loadTile(label: "Steps", value: String(format: "+%.1f", load.stepsLoad ?? 0), color: HealthV5Colors.loadSteps)
                        }
                    }

                    Text("Raw additive scale (never capped at 0–21) · \(HealthV5Copy.notMedicalAdvice)")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }

            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Two separate numbers")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                    Text("Daily activity load = (Active min × workout effort ÷ 5) + (Steps ÷ 1,000)")
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.accent)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Daily activity load is your raw day total. Workout effort rating (1–10) is how hard a single session felt (default 5/10 until rated).")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if load.totalLoad != nil {
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Today’s breakdown")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)

                        ForEach(Array(load.workouts.enumerated()), id: \.element.id) { index, item in
                            if index > 0 { Rule() }
                            VStack(alignment: .leading, spacing: 6) {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Button {
                                        onSelectRoute?(.workout(item.id))
                                    } label: {
                                        Text("\(item.title) · \(item.category == .lifting ? "Lifting" : "Cardio")")
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(HealthV5Colors.text)
                                    }
                                    .buttonStyle(.plain)
                                } trailing: {
                                    Text(item.load.map { String(format: "+%.1f", $0) } ?? "—")
                                        .font(.subheadline.weight(.bold).monospacedDigit())
                                        .foregroundStyle(item.category == .lifting ? HealthV5Colors.loadLifting : HealthV5Colors.loadCardio)
                                }

                                if let mins = item.activeMinutes, let itemLoad = item.load {
                                    let detailPrefix = item.detailSummary.isEmpty ? "" : "\(item.detailSummary) · "
                                    Text("\(detailPrefix)\(mins) min × \(item.effectiveEffort) ÷ 5 = +\(String(format: "%.1f", itemLoad))")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(HealthV5Colors.secondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }

                                Button {
                                    effortWorkoutID = item.id
                                } label: {
                                    Text(
                                        item.isDefaultEffort
                                            ? "Effort \(item.effortBadgeText) (default) · Add review"
                                            : "Effort \(item.effortBadgeText) (rated) · Edit rating"
                                    )
                                    .font(.caption.weight(.semibold).monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.accent)
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("healthv5.loadDetail.effort.\(item.id)")
                            }
                        }

                        if let steps = load.steps, let stepsLoad = load.stepsLoad {
                            Rule()
                            HealthV5AdaptiveRow(spacing: 8) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Daily steps (\(steps.formatted()))")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.text)
                                    Text("\(steps.formatted()) ÷ 1,000")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(HealthV5Colors.secondary)
                                }
                            } trailing: {
                                Text(String(format: "+%.1f", stepsLoad))
                                    .font(.subheadline.weight(.bold).monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.loadSteps)
                            }
                        }

                        Rule()
                        HealthV5AdaptiveRow(spacing: 8) {
                            Text("Daily activity load total")
                                .font(.subheadline.weight(.bold))
                                .foregroundStyle(HealthV5Colors.text)
                        } trailing: {
                            Text(load.formattedTotalLoad)
                                .font(.subheadline.weight(.bold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                        }
                    }
                }
            }
        }
        .sheet(
            isPresented: Binding(
                get: { effortWorkoutID != nil },
                set: { if !$0 { effortWorkoutID = nil } }
            )
        ) {
            if let workoutID = effortWorkoutID {
                HealthV5EffortRatingSheet(workoutID: workoutID)
            }
        }
    }

    private func loadTile(label: String, value: String, color: Color) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 5) {
                Circle().fill(color).frame(width: 7, height: 7).accessibilityHidden(true)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
            }
            Text(value)
                .font(.subheadline.weight(.bold).monospacedDigit())
                .foregroundStyle(HealthV5Colors.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
}

// MARK: - Detail 5: 7D / 30D / 90D Clarity Trends (Vault-Backed)

struct HealthTrendsDetailView: View {
    @Environment(HealthV5Store.self) private var healthV5

    var wide: Bool = false
    var onDismiss: (() -> Void)? = nil

    @State private var selectedRange: HealthV5TrendRange = .d7

    var body: some View {
        let window = healthV5.trendsWindow(for: selectedRange)

        HealthV5DetailContainer(
            title: "Trends",
            subtitle: HealthTrendsCopy.subtitle(
                connection: healthV5.snapshot.connection,
                loadState: healthV5.trendsLoadState,
                window: window
            ),
            whyMetric: nil,
            wide: wide,
            onDismiss: onDismiss
        ) {
            HealthV5AdaptiveRow(spacing: 8) {
                Picker("Trend window", selection: $selectedRange) {
                    ForEach(HealthV5TrendRange.allCases) { range in
                        Text(range.rawValue).tag(range)
                    }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("healthv5.trends.rangePicker")
            } trailing: {
                if window.hasAnyUsualRange {
                    Text("Shaded = usual range")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                } else if window.hasAnyBaseline {
                    Text("Dashed = 28-day median")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }

            if !window.hasAnyData {
                let emptyState = healthV5.trendsEmptyState
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Text(emptyState.title)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                                .accessibilityIdentifier("healthv5.trends.emptyTitle")
                            if emptyState.isLoading {
                                ProgressView()
                                    .controlSize(.small)
                            }
                        }
                        Text(emptyState.detail)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.trends.emptyReason")
                        if emptyState.canRetry, let refresh = healthV5.onRefreshTrends {
                            HealthV5CompactActionButton(title: "Retry", emphasis: .secondary) {
                                Task { await refresh() }
                            }
                            .accessibilityIdentifier("healthv5.trends.retry")
                        }
                    }
                }
            } else {
                if case .failed(let message) = healthV5.trendsLoadState {
                    HealthV5ChamferCard(borderColor: HealthV5Colors.cautionBorder, background: HealthV5Colors.cautionSubtle, padding: 12) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Showing saved trends")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.caution)
                                Text(message.isEmpty ? HealthDetailEmptyReason.offline : message)
                                    .font(.caption)
                                    .foregroundStyle(HealthV5Colors.text)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        } trailing: {
                            if let refresh = healthV5.onRefreshTrends {
                                Button("Retry") {
                                    Task { await refresh() }
                                }
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("healthv5.trends.retryBanner")
                            }
                        }
                    }
                }

                trendCard(
                    title: "Readiness",
                    series: window.readiness,
                    tint: HealthV5Colors.readinessHigh
                )
                trendCard(
                    title: "Sleep (hours)",
                    series: window.sleepHours,
                    tint: HealthV5Colors.sleepCore,
                    goalValue: healthV5.snapshot.bedtime.sleepGoal.hours,
                    goalLabel: "Goal \(healthV5.snapshot.bedtime.sleepGoal.formattedHours)"
                )
                trendCard(
                    title: "Daily activity load",
                    series: window.activityLoad,
                    tint: HealthV5Colors.loadLifting
                )

                // Strictly separate SDNN and RMSSD HRV charts
                if window.hrvSDNN.hasData || window.hrvRMSSD.hasData {
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        VStack(alignment: .leading, spacing: 12) {
                            HealthV5AdaptiveRow(spacing: 8) {
                                Text("Heartbeat spacing (HRV) · Kept separate")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.secondary)
                            } trailing: {
                                Text("Never merged")
                                    .font(.caption)
                                    .foregroundStyle(HealthV5Colors.secondary)
                            }

                            if window.hrvSDNN.hasData {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(window.hrvSDNN.summaryNote ?? "SDNN")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.hrvSDNN)
                                    HealthV5TrendChart(series: window.hrvSDNN, tint: HealthV5Colors.hrvSDNN)
                                    if let baselineNote = window.hrvSDNN.baselineNote {
                                        Text(baselineNote)
                                            .font(.caption.monospacedDigit())
                                            .foregroundStyle(HealthV5Colors.secondary)
                                            .fixedSize(horizontal: false, vertical: true)
                                            .accessibilityIdentifier("healthv5.trends.hrvSDNN.baseline")
                                    }
                                }
                            }

                            if window.hrvSDNN.hasData && window.hrvRMSSD.hasData {
                                Rule()
                            }

                            if window.hrvRMSSD.hasData {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(window.hrvRMSSD.summaryNote ?? "RMSSD")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.hrvRMSSD)
                                    HealthV5TrendChart(series: window.hrvRMSSD, tint: HealthV5Colors.hrvRMSSD)
                                    if let baselineNote = window.hrvRMSSD.baselineNote {
                                        Text(baselineNote)
                                            .font(.caption.monospacedDigit())
                                            .foregroundStyle(HealthV5Colors.secondary)
                                            .fixedSize(horizontal: false, vertical: true)
                                            .accessibilityIdentifier("healthv5.trends.hrvRMSSD.baseline")
                                    }
                                }
                            }
                        }
                    }
                }

                if window.rhrBpm.hasData {
                    trendCard(
                        title: "Resting heart rate (bpm)",
                        series: window.rhrBpm,
                        tint: HealthV5Colors.rhrPulse
                    )
                }

                Text("Computed locally from your saved history · \(HealthV5Copy.notMedicalAdvice)")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .frame(maxWidth: .infinity, alignment: .center)
            }
        }
        .task {
            if healthV5.shouldUseVaultTrends, healthV5.trendsLoadState == .idle {
                await healthV5.onRefreshTrends?()
            }
        }
    }

    private func trendCard(
        title: String,
        series: HealthV5TrendSeries,
        tint: Color,
        goalValue: Double? = nil,
        goalLabel: String? = nil
    ) -> some View {
        HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
            VStack(alignment: .leading, spacing: 8) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text(title)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    if let note = series.summaryNote {
                        Text(note)
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
                HealthV5TrendChart(series: series, tint: tint, goalLineValue: goalValue, goalLineLabel: goalLabel)
                if let baselineNote = series.baselineNote {
                    Text(baselineNote)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}

// MARK: - Detail 6: Unified Workout Detail (Plain Language, §10.4 Inside Collapsed Disclosure Only)

struct HealthWorkoutDetailView: View {
    @Environment(HealthV5Store.self) private var healthV5

    let workoutID: String
    var wide: Bool = false
    var onDismiss: (() -> Void)? = nil

    @State private var confirmSplit = false
    @State private var effortWorkoutID: String?

    private var workout: HealthV5CanonicalWorkout? {
        healthV5.snapshot.canonicalWorkouts.first { $0.id == workoutID }
    }

    private var effortItem: HealthV5WorkoutEffortItem? {
        healthV5.snapshot.activityLoad.workouts.first { $0.id == workoutID }
    }

    var body: some View {
        HealthV5DetailContainer(
            title: workout?.title ?? "Workout",
            subtitle: workout?.recordings.count ?? 0 > 1 ? "Combined workout" : "Recorded workout",
            whyMetric: nil,
            wide: wide,
            onDismiss: onDismiss
        ) {
            if let workout {
                HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder, background: HealthV5Colors.surface) {
                    VStack(alignment: .leading, spacing: 10) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            Text(workout.title)
                                .font(.title3.weight(.bold))
                                .foregroundStyle(HealthV5Colors.text)
                        } trailing: {
                            if let loadVal = effortItem?.load {
                                HealthV5StatusTag(text: String(format: "+%.1f load", loadVal), tone: .accent)
                            }
                        }

                        if let primary = workout.primaryRecording {
                            Text("\(primary.durationSummary) · \(primary.windowSummary)")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)

                            Rule()

                            Text(
                                workout.decision == .separate
                                    ? "Kept as \(workout.recordings.count) separate recordings"
                                    : "Main source: \(primary.sourceName)"
                            )
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)

                            Text(plainLanguageSummary(for: workout, primary: primary))
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }

                        if workout.recordings.count > 1 {
                            HealthV5RichnessDisclosure(recordings: workout.recordings)
                        }
                    }
                }

                if let effortItem {
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Workout effort rating (1–10)")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.secondary)
                                Text(
                                    "\(effortItem.effortDescription)"
                                        + (effortItem.load.map { String(format: " · +%.1f activity load", $0) } ?? "")
                                )
                                .font(.subheadline.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                            }
                        } trailing: {
                            HealthV5CompactActionButton(
                                title: effortItem.isDefaultEffort ? "Rate 1–10" : "Edit",
                                emphasis: .secondary
                            ) {
                                effortWorkoutID = effortItem.id
                            }
                        }
                    }
                }

                // Source recordings list (zero visible pts/Winner/Tie-breaker!)
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Recorded sources")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)

                        ForEach(Array(workout.recordings.enumerated()), id: \.element.id) { index, rec in
                            if index > 0 { Rule() }
                            let isPrimary = workout.primaryRecording?.id == rec.id && workout.isMerged
                            VStack(alignment: .leading, spacing: 4) {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Text(rec.sourceName)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.text)
                                } trailing: {
                                    if isPrimary {
                                        HealthV5StatusTag(text: "Main source", tone: .success)
                                    } else {
                                        HealthV5StatusTag(text: "Original saved", tone: .neutral)
                                    }
                                }
                                Text("\(rec.windowSummary) · \(rec.durationSummary)")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                                Text(rec.metricsNote)
                                    .font(.caption)
                                    .foregroundStyle(HealthV5Colors.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                }

                // Pick primary source + Split + Undo
                if workout.recordings.count > 1 {
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Pick primary source")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.secondary)

                            WrapLayout(spacing: 8, lineSpacing: 8) {
                                ForEach(workout.recordings) { rec in
                                    let selected = workout.primaryRecording?.id == rec.id && workout.isMerged
                                    HealthV5CompactActionButton(
                                        title: rec.sourceName,
                                        emphasis: selected ? .primary : .secondary
                                    ) {
                                        healthV5.pickPrimaryRecording(workoutID: workout.id, recordingID: rec.id)
                                    }
                                    .accessibilityIdentifier("healthv5.workout.pickPrimary.\(rec.id)")
                                }
                            }

                            Rule()

                            if confirmSplit {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Text("Keep as separate entries? Originals stay saved.")
                                        .font(.caption)
                                        .foregroundStyle(HealthV5Colors.caution)
                                } trailing: {
                                    WrapLayout(spacing: 8, lineSpacing: 8) {
                                        HealthV5CompactActionButton(title: "Confirm split", emphasis: .caution) {
                                            healthV5.splitCanonicalWorkout(id: workout.id)
                                            confirmSplit = false
                                        }
                                        .accessibilityIdentifier("healthv5.workout.confirmSplit")
                                        Button("Cancel") { confirmSplit = false }
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(HealthV5Colors.secondary)
                                            .buttonStyle(.plain)
                                    }
                                }
                            } else {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Text("Keep each recording separate in your timeline")
                                        .font(.caption)
                                        .foregroundStyle(HealthV5Colors.secondary)
                                } trailing: {
                                    WrapLayout(spacing: 10, lineSpacing: 8) {
                                        if workout.canUndo {
                                            Button("Undo") {
                                                healthV5.undoCanonicalWorkout(id: workout.id)
                                            }
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(HealthV5Colors.accent)
                                            .buttonStyle(.plain)
                                            .accessibilityIdentifier("healthv5.workout.undo")
                                        }
                                        Button(workout.decision == .separate ? "Combine again" : "Split merge") {
                                            if workout.decision == .separate {
                                                healthV5.mergeCanonicalWorkout(id: workout.id)
                                            } else {
                                                confirmSplit = true
                                            }
                                        }
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.accent)
                                        .buttonStyle(.plain)
                                        .accessibilityIdentifier("healthv5.workout.splitToggle")
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    Text("Workout recording not found.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
        }
        .sheet(
            isPresented: Binding(
                get: { effortWorkoutID != nil },
                set: { if !$0 { effortWorkoutID = nil } }
            )
        ) {
            if let workoutID = effortWorkoutID {
                HealthV5EffortRatingSheet(workoutID: workoutID)
            }
        }
    }

    private func plainLanguageSummary(for workout: HealthV5CanonicalWorkout, primary: HealthV5SourceRecording) -> String {
        if workout.decision == .separate {
            return "Each recording stays listed on its own. Originals are never deleted."
        }
        return "Using \(primary.sourceName) as the main recording while keeping all original details safely saved."
    }
}

// MARK: - Strict §10.4 Richness Disclosure (Hidden Until Expanded)

struct HealthV5RichnessDisclosure: View {
    let recordings: [HealthV5SourceRecording]
    var identifier: String = "healthv5.whyThisSource"
    @State private var expanded = false

    var body: some View {
        DisclosureGroup(isExpanded: $expanded) {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(recordings) { rec in
                    let factorSummary = rec.richness.factors.isEmpty
                        ? "No richness factors"
                        : rec.richness.factors.map { "\($0.label) +\($0.points)" }.joined(separator: " · ")
                    VStack(alignment: .leading, spacing: 2) {
                        HStack {
                            Text(rec.sourceName)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                            Spacer(minLength: 4)
                            Text("\(rec.richness.total) pts")
                                .font(.caption.weight(.bold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.accent)
                        }
                        Text(factorSummary)
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .padding(.top, 6)
        } label: {
            HStack {
                Text("Why this source?")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.accent)
                Spacer(minLength: 4)
                if let lead = HealthV5CanonicalWorkout.preferredPrimary(from: recordings) {
                    Text(lead.sourceName)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
            .contentShape(Rectangle())
        }
        .tint(HealthV5Colors.accent)
        .padding(10)
        .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.separator, lineWidth: 1)
        )
        .accessibilityIdentifier(identifier)
    }
}

// MARK: - Detail 7: Review Queue / Duplicate Triage / Offline Conflict Resolution

struct HealthReviewQueueView: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var wide: Bool = false
    var onSelectRoute: ((HealthV5DetailRoute) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    private var conflictWorkouts: [HealthV5CanonicalWorkout] {
        snapshot.canonicalWorkouts.filter { $0.conflict != nil }
    }

    private var replicaTriageItems: [HealthV5ReplicaTriageItem] {
        snapshot.replicaTriageItems
    }

    private var vaultSyncConflicts: [VaultConflict] {
        snapshot.vaultSyncConflicts
    }

    private var pendingDuplicates: [HealthV5CanonicalWorkout] {
        snapshot.canonicalWorkouts.filter { $0.decision == .pending && $0.conflict == nil }
    }

    private var staleAlerts: [(id: String, sourceName: String, summary: String)] {
        snapshot.alerts.compactMap { alert in
            if case .staleSync(let id, let sourceName, let summary) = alert {
                return (id, sourceName, summary)
            }
            return nil
        }
    }

    private var settledWorkouts: [HealthV5CanonicalWorkout] {
        snapshot.canonicalWorkouts.filter { $0.decision != .pending && $0.conflict == nil }
    }

    var body: some View {
        HealthV5DetailContainer(
            title: "Review queue",
            subtitle: "Duplicates & offline conflicts",
            whyMetric: nil,
            wide: wide,
            onDismiss: onDismiss
        ) {
            HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder, background: HealthV5Colors.surface, padding: 12) {
                Text("Nothing is deleted: Original recordings stay saved. Changes here stay in sync with Today.")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)
            }

            // Offline device conflicts (both decisions preserved; newest NEVER auto-wins)
            ForEach(conflictWorkouts) { workout in
                if let conflict = workout.conflict {
                    conflictCard(workout: workout, conflict: conflict)
                }
            }

            // Live Vault sync conflicts (day-plan overrides, workouts, sets, preferences, triage)
            if !vaultSyncConflicts.isEmpty {
                Text("Vault sync conflicts (\(vaultSyncConflicts.count))")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.secondary)

                ForEach(vaultSyncConflicts) { conflict in
                    vaultSyncConflictCard(conflict: conflict)
                }
            }

            // Private iCloud replica mismatches (same-revision conflict; Mac vault remains authoritative)
            if !replicaTriageItems.isEmpty {
                Text("Private replica (\(snapshot.openReplicaTriageItems.count))")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.secondary)

                ForEach(replicaTriageItems) { item in
                    replicaTriageCard(item: item)
                }
            }

            // Pending duplicate workouts
            Text("Needs review (\(pendingDuplicates.count))")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)

            if pendingDuplicates.isEmpty {
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    Text("No overlapping workouts waiting for review.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            } else {
                ForEach(pendingDuplicates) { workout in
                    duplicateCard(workout: workout)
                }
            }

            // Stale sync notices
            if !staleAlerts.isEmpty {
                Text("Sync notices (\(staleAlerts.count))")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.secondary)

                ForEach(staleAlerts, id: \.id) { stale in
                    HealthV5ChamferCard(borderColor: HealthV5Colors.cautionBorder, background: HealthV5Colors.surface) {
                        HealthV5AdaptiveRow(spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("\(stale.sourceName) sync is out of date")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.text)
                                Text(stale.summary)
                                    .font(.caption)
                                    .foregroundStyle(HealthV5Colors.secondary)
                            }
                        } trailing: {
                            HealthV5CompactActionButton(title: "Clear", emphasis: .secondary) {
                                healthV5.dismissStaleAlert(id: stale.id)
                            }
                        }
                    }
                }
            }

            // Combined & resolved workouts
            if !settledWorkouts.isEmpty {
                Text("Combined & resolved")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.secondary)

                ForEach(settledWorkouts) { workout in
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        HealthV5AdaptiveRow(spacing: 10) {
                            Button {
                                onSelectRoute?(.workout(workout.id))
                            } label: {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(workout.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.text)
                                    Text(settledSubtitle(for: workout))
                                        .font(.caption)
                                        .foregroundStyle(HealthV5Colors.secondary)
                                }
                            }
                            .buttonStyle(.plain)
                        } trailing: {
                            if workout.canUndo {
                                Button("Undo") {
                                    healthV5.undoCanonicalWorkout(id: workout.id)
                                }
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("healthv5.triage.undo.\(workout.id)")
                            } else {
                                Image(systemName: "chevron.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.control)
                            }
                        }
                    }
                }
            }
        }
    }

    private func vaultSyncConflictCard(conflict: VaultConflict) -> some View {
        let cols = Array(
            repeating: GridItem(.flexible(), spacing: 8),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )

        return HealthV5ChamferCard(
            borderColor: HealthV5Colors.dangerBorder,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text("Your devices disagree")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(HealthV5Colors.danger)
                } trailing: {
                    HealthV5StatusTag(text: "Pick 1 choice", tone: .danger)
                }

                Text(conflict.displayTitle)
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)

                Text("Two devices edited this item while offline. Newest never wins automatically — both stay saved until you pick one.")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                LazyVGrid(columns: cols, spacing: 8) {
                    conflictChoiceBox(
                        device: conflict.acceptedByDeviceId,
                        choice: conflict.acceptedLabel,
                        selected: false
                    )
                    conflictChoiceBox(
                        device: conflict.incomingByDeviceId,
                        choice: conflict.incomingLabel,
                        selected: false
                    )
                }

                WrapLayout(spacing: 8, lineSpacing: 8) {
                    HealthV5CompactActionButton(
                        title: "Keep \(conflict.acceptedLabel)",
                        emphasis: .primary
                    ) {
                        Task {
                            _ = await healthV5.resolveVaultSyncConflict(conflict, choice: .keepAccepted)
                        }
                    }
                    .disabled(healthV5.vaultConflictActionBusy)
                    .accessibilityIdentifier("healthv5.triage.vaultConflict.keepAccepted.\(conflict.conflictId)")

                    HealthV5CompactActionButton(
                        title: "Use \(conflict.incomingLabel)",
                        emphasis: .secondary,
                        minHeight: 44
                    ) {
                        Task {
                            _ = await healthV5.resolveVaultSyncConflict(conflict, choice: .applyIncoming)
                        }
                    }
                    .disabled(healthV5.vaultConflictActionBusy)
                    .accessibilityIdentifier("healthv5.triage.vaultConflict.applyIncoming.\(conflict.conflictId)")
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("healthv5.triage.vaultConflict.\(conflict.conflictId)")
    }

    private func replicaTriageCard(item: HealthV5ReplicaTriageItem) -> some View {
        let cols = Array(
            repeating: GridItem(.flexible(), spacing: 8),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )

        return HealthV5ChamferCard(
            borderColor: item.isResolved ? HealthV5Colors.successBorder : HealthV5Colors.dangerBorder,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text("Private replica mismatch")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(item.isResolved ? HealthV5Colors.success : HealthV5Colors.danger)
                } trailing: {
                    HealthV5StatusTag(
                        text: item.isResolved ? "Aligned to vault" : "Vault confirmation",
                        tone: item.isResolved ? .success : .danger
                    )
                }

                Text("\(item.entityLabel) · Revision \(item.revision)")
                    .font(.subheadline.weight(.bold).monospacedDigit())
                    .foregroundStyle(HealthV5Colors.text)

                Text("Your stored private iCloud copy differs from your Mac vault at revision \(item.revision). Nothing was overwritten and the replica cursor stayed unchanged. Your Mac vault remains authoritative.")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                VStack(alignment: .leading, spacing: 4) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        Text("Entity")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        Text("\(item.entityLabel) · \(item.key.id)")
                            .font(.caption.monospaced())
                            .foregroundStyle(HealthV5Colors.text)
                    }
                    HealthV5AdaptiveRow(spacing: 8) {
                        Text("Revision")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        Text("\(item.revision)")
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(10)
                .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(HealthV5Colors.separator, lineWidth: 1)
                )

                LazyVGrid(columns: cols, spacing: 8) {
                    replicaCopyBox(
                        title: "iCloud copy",
                        value: item.iCloudCopy,
                        highlighted: false,
                        identifier: "healthv5.triage.replica.icloud.\(item.id)"
                    )
                    replicaCopyBox(
                        title: "Mac vault copy",
                        value: item.macVaultCopy,
                        highlighted: item.isResolved,
                        identifier: "healthv5.triage.replica.vault.\(item.id)"
                    )
                }

                if let note = healthV5.replicaStatusNote, !item.isResolved {
                    Text(note)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.caution)
                        .fixedSize(horizontal: false, vertical: true)
                }

                if item.isResolved {
                    Text("Aligned to authoritative Mac vault · Local log unchanged.")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.success)
                } else {
                    WrapLayout(spacing: 8, lineSpacing: 8) {
                        HealthV5CompactActionButton(
                            title: "Use Mac vault copy",
                            emphasis: .primary
                        ) {
                            Task { await healthV5.confirmAuthoritativeVaultForReplica(itemID: item.id) }
                        }
                        .disabled(healthV5.replicaActionBusy)
                        .accessibilityIdentifier("healthv5.triage.replica.useVault.\(item.id)")

                        HealthV5CompactActionButton(
                            title: "Recheck vault",
                            emphasis: .secondary,
                            minHeight: 44
                        ) {
                            Task { await healthV5.recheckReplicaTriageItem(itemID: item.id) }
                        }
                        .disabled(healthV5.replicaActionBusy)
                        .accessibilityIdentifier("healthv5.triage.replica.recheck.\(item.id)")
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(
            HealthV5Accessibility.replicaTriageItemLabel(
                entityLabel: item.entityLabel,
                entityID: item.key.id,
                revision: item.revision,
                isResolved: item.isResolved
            )
        )
        .accessibilityIdentifier("healthv5.triage.replica.\(item.id)")
    }

    private func replicaCopyBox(
        title: String,
        value: String,
        highlighted: Bool,
        identifier: String
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(highlighted ? HealthV5Colors.success : HealthV5Colors.secondary)
            Text(value)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.text)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(10)
        .background(
            highlighted ? HealthV5Colors.successSubtle : HealthV5Colors.raised,
            in: RoundedRectangle(cornerRadius: 8, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(highlighted ? HealthV5Colors.successBorder : HealthV5Colors.separator, lineWidth: 1)
        )
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(identifier)
    }

    private func conflictCard(workout: HealthV5CanonicalWorkout, conflict: HealthV5OfflineConflict) -> some View {
        let cols = Array(
            repeating: GridItem(.flexible(), spacing: 8),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )

        return HealthV5ChamferCard(
            borderColor: conflict.isResolved ? HealthV5Colors.successBorder : HealthV5Colors.dangerBorder,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text("Your devices disagree")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(conflict.isResolved ? HealthV5Colors.success : HealthV5Colors.danger)
                } trailing: {
                    HealthV5StatusTag(
                        text: conflict.isResolved ? "Resolved" : "Pick 1 choice",
                        tone: conflict.isResolved ? .success : .danger
                    )
                }

                Text(workout.title)
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)

                Text("Two devices made different choices while offline. Newest never wins automatically — both stay saved until you pick one.")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                LazyVGrid(columns: cols, spacing: 8) {
                    conflictChoiceBox(
                        device: conflict.localDeviceName,
                        choice: conflict.localChoiceLabel,
                        selected: conflict.isResolved && workout.decision == conflict.localDecision
                    )
                    conflictChoiceBox(
                        device: conflict.remoteDeviceName,
                        choice: conflict.remoteChoiceLabel,
                        selected: conflict.isResolved && workout.decision == conflict.remoteDecision
                    )
                }

                if workout.recordings.count > 1 {
                    HealthV5RichnessDisclosure(
                        recordings: workout.recordings,
                        identifier: "healthv5.triage.conflict.why.\(workout.id)"
                    )
                }

                if conflict.isResolved {
                    HealthV5AdaptiveRow(spacing: 8) {
                        let chosen = workout.decision == conflict.localDecision
                            ? "\(conflict.localDeviceName) (\(conflict.localChoiceLabel))"
                            : "\(conflict.remoteDeviceName) (\(conflict.remoteChoiceLabel))"
                        Text("Using \(chosen) · Originals saved.")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.success)
                    } trailing: {
                        Button("Undo") {
                            healthV5.undoCanonicalWorkout(id: workout.id)
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.triage.conflict.undo")
                    }
                } else {
                    WrapLayout(spacing: 8, lineSpacing: 8) {
                        HealthV5CompactActionButton(
                            title: "Use \(conflict.localDeviceName) (\(conflict.localChoiceLabel))",
                            emphasis: .primary
                        ) {
                            healthV5.resolveOfflineConflict(workoutID: workout.id, keepLocal: true)
                        }
                        .accessibilityIdentifier("healthv5.triage.conflict.keepLocal")

                        HealthV5CompactActionButton(
                            title: "Use \(conflict.remoteDeviceName) (\(conflict.remoteChoiceLabel))",
                            emphasis: .secondary,
                            minHeight: 44
                        ) {
                            healthV5.resolveOfflineConflict(workoutID: workout.id, keepLocal: false)
                        }
                        .accessibilityIdentifier("healthv5.triage.conflict.keepRemote")
                    }
                }
            }
        }
    }

    private func conflictChoiceBox(device: String, choice: String, selected: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(device)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
            Text(choice)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(
            selected ? HealthV5Colors.successSubtle : HealthV5Colors.raised,
            in: RoundedRectangle(cornerRadius: 8, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(selected ? HealthV5Colors.successBorder : HealthV5Colors.separator, lineWidth: 1)
        )
    }

    private func duplicateCard(workout: HealthV5CanonicalWorkout) -> some View {
        let cols = Array(
            repeating: GridItem(.flexible(), spacing: 8),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )

        return HealthV5ChamferCard(borderColor: HealthV5Colors.cautionBorder, background: HealthV5Colors.surface) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text(workout.title)
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                } trailing: {
                    HealthV5StatusTag(text: "Possible duplicate", tone: .caution)
                }

                LazyVGrid(columns: cols, spacing: 8) {
                    ForEach(workout.recordings) { rec in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(rec.sourceName)
                                .font(.caption.weight(.bold))
                                .foregroundStyle(HealthV5Colors.text)
                            Text("\(rec.windowSummary) · \(rec.durationSummary)")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                            Text(rec.metricsNote)
                                .font(.caption2)
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(10)
                        .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                }

                if workout.recordings.count > 1 {
                    HealthV5RichnessDisclosure(
                        recordings: workout.recordings,
                        identifier: "healthv5.triage.why.\(workout.id)"
                    )
                }

                WrapLayout(spacing: 8, lineSpacing: 8) {
                    HealthV5CompactActionButton(title: "Merge duplicate", emphasis: .primary) {
                        healthV5.mergeCanonicalWorkout(id: workout.id)
                    }
                    .accessibilityIdentifier("healthv5.triage.merge.\(workout.id)")

                    HealthV5CompactActionButton(title: "Keep separate", emphasis: .secondary, minHeight: 44) {
                        healthV5.keepSeparateCanonicalWorkout(id: workout.id)
                    }
                    .accessibilityIdentifier("healthv5.triage.separate.\(workout.id)")
                }
            }
        }
    }

    private func settledSubtitle(for workout: HealthV5CanonicalWorkout) -> String {
        switch workout.decision {
        case .merged:
            let main = workout.primaryRecording?.sourceName ?? "Primary recording"
            return "Merged · Main source: \(main)"
        case .separate:
            return "Kept as \(workout.recordings.count) separate entries"
        case .pending:
            return "Pending review"
        }
    }
}
