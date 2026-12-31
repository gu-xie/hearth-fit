import SwiftUI

struct HealthOverviewView: View {
    @Binding var dashboard: HealthDashboard
    let selectedRoute: HealthRoute?
    let wide: Bool
    let plannedDayTitle: String
    let canApplyLighterPlan: Bool
    let onSelectRoute: (HealthRoute) -> Void
    let onOpenWhy: (HealthDashboard.WhyTopic) -> Void
    let onOpenEffort: (String) -> Void
    let onOpenToday: () -> Void
    let onUseLighterPlan: () -> Void
    let onOpenMuscles: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var readiness: HealthDashboard.ReadinessSnapshot { dashboard.readiness }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                headerRow

                if dashboard.morningBriefOpen {
                    HealthMorningBriefCard(
                        lines: dashboard.morningBriefLines,
                        tone: briefTone,
                        ctaTitle: callCtaTitle,
                        onDismiss: {
                            withAnimation(HealthTheme.transitionAnimation(reduceMotion: reduceMotion)) {
                                dashboard.morningBriefOpen = false
                            }
                        },
                        onPrimaryAction: {
                            if dashboard.suggestLightDay && canApplyLighterPlan {
                                onUseLighterPlan()
                            } else {
                                onOpenToday()
                            }
                        }
                    )
                    .transition(reduceMotion ? .identity : .opacity.combined(with: .move(edge: .top)))
                }

                contextualBanners
                heroReadinessPlate
                sleepCard
                strainCard
                vitalsPair
                clarityTrendsCard
                dailyActivityCard

                if dashboard.status != .empty {
                    triageStatusRow
                }

                timelineSection
                muscleRecoveryRow
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
            .frame(maxWidth: wide ? .infinity : 640, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(Brand.canvas.ignoresSafeArea())
    }

    // MARK: - 1. Header

    private var headerTitleBlock: some View {
        VStack(alignment: .leading, spacing: 2) {
            IndexLabel(dashboard.dateHeaderText)
            Text("Health")
                .font(.system(size: 26, weight: .bold))
                .tracking(-0.5)
                .foregroundStyle(Brand.text)
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .accessibilityAddTraits(.isHeader)
        }
    }

    private var headerPills: some View {
        HStack(spacing: 6) {
            Button {
                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                    dashboard.morningBriefOpen.toggle()
                }
            } label: {
                Text("Morning Brief")
                    .font(.system(size: 11.5, weight: .semibold))
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .foregroundStyle(dashboard.morningBriefOpen ? Brand.onAccent : Brand.accent)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 28)
                    .background(
                        dashboard.morningBriefOpen ? Brand.accent : HealthTheme.accentSubtle,
                        in: Capsule()
                    )
                    .overlay {
                        Capsule().stroke(HealthTheme.accentBorder, lineWidth: 1)
                    }
            }
            .buttonStyle(.plain)
            .fixedSize(horizontal: true, vertical: false)
            .accessibilityIdentifier("health.morningBriefPill")

            HealthChip(
                text: dashboard.syncChipLabel,
                tone: syncChipTone,
                compact: true
            )
            .accessibilityIdentifier("health.syncChip")
        }
        .fixedSize(horizontal: true, vertical: false)
    }

    private var headerRow: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .bottom, spacing: 8) {
                headerTitleBlock
                Spacer(minLength: 8)
                headerPills
            }

            VStack(alignment: .leading, spacing: 8) {
                headerTitleBlock
                headerPills
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var syncChipTone: HealthTone {
        if dashboard.hasConflict { return .danger }
        if !dashboard.hasPermission || dashboard.offline || dashboard.pendingCount > 0 { return .caution }
        if dashboard.status == .empty || dashboard.lastSyncedText == nil { return .neutral }
        return .success
    }

    private var briefTone: HealthTone {
        if dashboard.hasConflict { return .danger }
        if readiness.tone == .low || dashboard.pendingCount > 0 || dashboard.offline { return .caution }
        return .accent
    }

    // MARK: - 2. Contextual State Banners

    @ViewBuilder
    private var contextualBanners: some View {
        if dashboard.hasConflict {
            let conflictSummary: String = {
                if let conflict = dashboard.workouts.first(where: \.isConflict)?.conflictDetail {
                    return "\(conflict.localDevice) chose \(conflict.local.shortActionLabel); \(conflict.remoteDevice) chose \(conflict.remote.shortActionLabel). Both decisions are kept until you pick one — newest never wins silently."
                }
                return "Two devices made conflicting triage decisions offline. Both decisions are kept until you pick one — newest never wins silently."
            }()
            HealthPlate(cut: 7, tone: .danger, padding: 12) {
                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading, spacing: 4) {
                        Label("Offline triage conflict · \(dashboard.conflictCount) item", systemImage: "arrow.triangle.branch")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Brand.danger)
                        Text(conflictSummary)
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    Button("Resolve") { onSelectRoute(.triage) }
                        .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 6, compact: true))
                        .accessibilityIdentifier("health.banner.conflict.resolve")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("health.banner.conflict")
        }

        if dashboard.pendingCount > 0 {
            HealthPlate(cut: 7, tone: .caution, padding: 12) {
                HStack(alignment: .center, spacing: 10) {
                    VStack(alignment: .leading, spacing: 4) {
                        Label("Daily totals may include possible duplicates.", systemImage: "exclamationmark.triangle")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Brand.caution)
                        Text("\(dashboard.pendingCount) overlapping workouts awaiting review. Originals are never deleted.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    Button("Review (\(dashboard.pendingCount))") { onSelectRoute(.triage) }
                        .buttonStyle(HealthPlateButtonStyle(variant: .caution, cut: 6, compact: true))
                        .accessibilityIdentifier("health.banner.triage.review")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("health.banner.triage")
        }

        if dashboard.offline {
            let syncedSuffix = dashboard.lastSyncedText.map { " · Last synced \($0)" } ?? ""
            HealthCard(tone: .caution, padding: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Vault offline\(syncedSuffix)")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.caution)
                    Text("Showing cached signals. iCloud workout replica active; triage actions queue locally.")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("health.banner.offline")
        }

        if !dashboard.hasPermission {
            HealthPlate(cut: 7, tone: .caution, padding: 12) {
                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading, spacing: 4) {
                        Label("Sleep & HRV read permission off", systemImage: "lock")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Brand.caution)
                        Text("Grant read-only access in Apple Health. Hearth Fit reads signals only and never writes back.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    Button("Grant read") {
                        withAnimation(HealthTheme.transitionAnimation(reduceMotion: reduceMotion)) {
                            dashboard.grantPermissionPreview()
                        }
                    }
                    .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 6, compact: true))
                    .accessibilityIdentifier("health.banner.permission.grant")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("health.banner.permission")
        }

        if dashboard.status == .empty {
            HealthPlate(cut: 8, tone: .accent, padding: 14) {
                VStack(alignment: .leading, spacing: 6) {
                    IndexLabel("FIRST RUN · LOCAL VAULT", tint: Brand.accent)
                    Text("No health data yet")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    Text("Connect your local Vault for read-only sync across your connected health sources. Zero subscriptions, zero cloud AI, and no raw records deleted.")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("health.banner.empty")
        }
    }

    // MARK: - 3. Hero Plate (One-Call Morning Answer + Chamfered Horizon Band)

    private var heroTone: HealthTone {
        if wide && selectedRoute == .readiness { return .accent }
        if readiness.tone == .low { return .caution }
        if readiness.score != nil { return .accent }
        return .neutral
    }

    private var callHeadline: String {
        if !dashboard.hasPermission || dashboard.status == .empty {
            return "\(plannedDayTitle) · Plan as scheduled"
        }
        if case .buildingBaseline = dashboard.status {
            return "\(plannedDayTitle) · Plan as scheduled"
        }
        if readiness.tone == .low {
            return "\(plannedDayTitle) · Lighter option suggested"
        }
        if dashboard.offline {
            return "\(plannedDayTitle) · Full plan (cached)"
        }
        return "\(plannedDayTitle) · Full plan"
    }

    private var callSubtitle: String {
        if !dashboard.hasPermission {
            return "Readiness requires Sleep, HRV and RHR. Workouts, RHR and Steps remain active."
        }
        if dashboard.status == .empty {
            return "Connect your local Vault to pair overnight signals with your lifting plan."
        }
        if case .buildingBaseline(let days) = dashboard.status {
            return "Baseline calibrating (\(days)/7 nights). Raw overnight sleep and vitals are ready below."
        }
        if readiness.tone == .low {
            let sleepPart = dashboard.sleep.mainDurationText ?? "shorter sleep"
            let hrvPart = dashboard.vitals.hrvSDNN.map { "HRV \($0) ms" } ?? "lower HRV"
            return "Shorter sleep (\(sleepPart)) & \(hrvPart). Optional lighter plan — your draft stays untouched unless you choose it."
        }
        let hrvPart: String = {
            guard let hrv = dashboard.vitals.hrvSDNN else { return "HRV" }
            if let med = dashboard.vitals.hrvSDNNMedian {
                let delta = hrv - med
                let prefix = delta >= 0 ? "+\(delta)" : "\(delta)"
                return "HRV \(hrv) ms (\(prefix))"
            }
            return "HRV \(hrv) ms"
        }()
        let sleepPart = dashboard.sleep.mainDurationText ?? "sleep"
        return "\(hrvPart) and \(sleepPart) sleep sit inside your strong baseline for planned lifting."
    }

    private var callCtaTitle: String {
        if dashboard.suggestLightDay && canApplyLighterPlan {
            return "Use lighter plan"
        }
        return "Open \(plannedDayTitle)"
    }

    private var heroReadinessPlate: some View {
        let buildingNights: Int? = {
            if case .buildingBaseline(let days) = dashboard.status { return days }
            return nil
        }()

        return HealthPlate(
            cut: 9,
            tone: heroTone,
            selected: wide && selectedRoute == .readiness,
            padding: 14
        ) {
            VStack(alignment: .leading, spacing: 10) {
                // Part A: One-Call Morning Answer
                VStack(alignment: .leading, spacing: 4) {
                    IndexLabel("TODAY'S CALL · NON-BINDING")
                    Text(callHeadline)
                        .font(.system(size: 19, weight: .semibold))
                        .tracking(-0.35)
                        .foregroundStyle(Brand.text)
                    Text(callSubtitle)
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                if dashboard.suggestLightDay {
                    if canApplyLighterPlan {
                        WrapLayout(spacing: 8, lineSpacing: 8) {
                            Button {
                                onUseLighterPlan()
                            } label: {
                                HStack(spacing: 5) {
                                    Text("Use lighter plan")
                                    Image(systemName: "arrow.right").font(.caption.bold())
                                }
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .caution, cut: 7))
                            .accessibilityIdentifier("health.useLighterPlan")

                            Button("Keep planned \(plannedDayTitle)") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.dismissSuggestion()
                                }
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 7))
                            .accessibilityIdentifier("health.keepPlanned")
                        }
                    } else {
                        VStack(alignment: .leading, spacing: 6) {
                            Button {
                                onOpenToday()
                            } label: {
                                HStack(spacing: 5) {
                                    Text("Open \(plannedDayTitle)")
                                    Image(systemName: "arrow.right").font(.caption.bold())
                                }
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7))
                            .accessibilityIdentifier("health.openToday")

                            Text("Active workout or edited plan stays untouched.")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                } else {
                    Button {
                        onOpenToday()
                    } label: {
                        HStack(spacing: 5) {
                            Text("Open \(plannedDayTitle)")
                            Image(systemName: "arrow.right").font(.caption.bold())
                        }
                    }
                    .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7))
                    .accessibilityIdentifier("health.openToday")
                }

                Rule()
                    .padding(.vertical, 2)

                // Part B: Chamfered Horizon Band / Telemetry Vernier (ZERO circular rings)
                HStack(spacing: 6) {
                    IndexLabel("READINESS HORIZON")
                    HealthChip(
                        text: readiness.bandLabel,
                        tone: HealthTone(readiness: readiness.tone),
                        compact: true
                    )
                    Spacer(minLength: 4)
                    if dashboard.canExplain(.readiness) {
                        HealthWhyPill(action: { onOpenWhy(.readiness) }, identifier: "health.why.readiness")
                    }
                    Button {
                        onSelectRoute(.readiness)
                    } label: {
                        HStack(spacing: 3) {
                            Text("Detail")
                            Image(systemName: "chevron.right").font(.caption2.bold())
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .frame(minHeight: 28)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("health.readiness.detail")
                }

                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Text(readiness.score.map(String.init) ?? "—")
                        .font(.system(size: 40, weight: .semibold))
                        .monospacedDigit()
                        .tracking(-1.0)
                        .foregroundStyle(HealthTheme.readinessColor(for: readiness.tone))
                        .accessibilityIdentifier("health.readiness.score")
                    Text(readiness.deltaLabel)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HealthHorizonBand(
                    score: readiness.score,
                    iqrLow: readiness.iqrLow,
                    iqrHigh: readiness.iqrHigh,
                    median: readiness.median28d,
                    tone: readiness.tone,
                    buildingNights: buildingNights
                )

                // 3 Signal Weight Tiles
                HStack(spacing: 8) {
                    signalTile(label: "HRV · 40%", value: readiness.hrvText ?? "—")
                    signalTile(label: "RHR · 30%", value: readiness.rhrText ?? "—")
                    signalTile(label: "SLEEP · 30%", value: readiness.sleepText ?? "—")
                }

                HStack {
                    Text("Training estimate · Not medical advice")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                    Spacer(minLength: 4)
                    Text("Goal \(dashboard.sleepGoalFormatted)")
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.readiness")
    }

    private func signalTile(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label)
                .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                .tracking(0.4)
                .foregroundStyle(Brand.secondary)
                .lineLimit(1)
            Text(value)
                .font(.system(size: 13.5, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(value == "—" ? Brand.control : Brand.text)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 7)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
    }

    // MARK: - 4. Sleep Card

    private var sleepCard: some View {
        let sleep = dashboard.sleep
        let subText: String = {
            if let eff = sleep.efficiencyPercent {
                return "\(eff)% eff · \(dashboard.sleepGoalFormatted) goal"
            }
            return sleep.unavailableReason ?? "No nights synced yet"
        }()

        return HealthCard(selected: wide && selectedRoute == .sleep) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    IndexLabel("SLEEP · OVERNIGHT")
                    Spacer(minLength: 4)
                    if dashboard.canExplain(.sleep) {
                        HealthWhyPill(action: { onOpenWhy(.sleep) }, identifier: "health.why.sleep")
                    }
                    Image(systemName: "chevron.right")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.control)
                        .accessibilityHidden(true)
                }

                HStack(alignment: .firstTextBaseline) {
                    Text(sleep.mainDurationText ?? "—")
                        .font(.system(size: 26, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(sleep.mainDurationText != nil ? Brand.text : Brand.control)
                    Spacer(minLength: 8)
                    Text(subText)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                        .multilineTextAlignment(.trailing)
                }

                if let stages = sleep.stages {
                    HealthSleepStageBar(stages: stages, height: 10)
                    HStack(alignment: .top, spacing: 8) {
                        sleepLegendItem(color: HealthTheme.sleepDeep, label: "Deep", value: stages.deepText)
                        sleepLegendItem(color: HealthTheme.sleepCore, label: "Core", value: stages.coreText)
                        sleepLegendItem(color: HealthTheme.sleepREM, label: "REM", value: stages.remText)
                        sleepLegendItem(color: HealthTheme.sleepAwake, label: "Awake", value: stages.awakeText)
                    }
                } else {
                    Text("No overnight stages available.")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture { onSelectRoute(.sleep) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.sleep")
    }

    private func sleepLegendItem(color: Color, label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 4) {
                HealthLegendDot(color: color)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }
            Text(value)
                .font(.caption)
                .monospacedDigit()
                .foregroundStyle(Brand.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 5. Strength-Aware Strain Card

    private var strainCard: some View {
        let total = dashboard.strain
        let strength = dashboard.strengthLoad ?? 0
        let cardio = dashboard.cardioLoad ?? 0
        let steps = dashboard.stepsLoad ?? 0
        let avg7d = dashboard.strainAverage
        let trailingCaption: String = {
            if total == nil { return "Not WHOOP 0–21" }
            if let avg7d { return String(format: "7d avg %.1f", avg7d) }
            return "Building 7d avg"
        }()

        return HealthCard(selected: wide && selectedRoute == .strain) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    IndexLabel("STRAIN · STRENGTH-AWARE LOAD")
                    Spacer(minLength: 4)
                    if dashboard.canExplain(.strain) {
                        HealthWhyPill(action: { onOpenWhy(.strain) }, identifier: "health.why.strain")
                    }
                    Image(systemName: "chevron.right")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.control)
                        .accessibilityHidden(true)
                }

                HStack(alignment: .firstTextBaseline) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(total.map { String(format: "%.1f", $0) } ?? "—")
                            .font(.system(size: 26, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(total != nil ? Brand.text : Brand.control)
                            .accessibilityIdentifier("health.strain.total")
                        Text(total != nil ? "linear load" : "No activity synced")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                    Spacer(minLength: 8)
                    Text(trailingCaption)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                }

                HealthStrainSegmentedBar(
                    strength: strength,
                    cardio: cardio,
                    steps: steps,
                    average7d: avg7d,
                    available: total != nil
                )

                if total != nil {
                    WrapLayout(spacing: 10, lineSpacing: 4) {
                        if let strengthVal = dashboard.strengthLoad {
                            let strengthSubtitle = dashboard.contributors
                                .first(where: { $0.category == .strength && !$0.subtitle.isEmpty })?
                                .subtitle
                            let strengthText = strengthSubtitle.map {
                                String(format: "Strength %.1f (\($0))", strengthVal)
                            } ?? String(format: "Strength %.1f", strengthVal)
                            HStack(spacing: 4) {
                                HealthLegendDot(color: HealthTheme.strainStrength)
                                Text(strengthText)
                            }
                        }
                        if let cardioVal = dashboard.cardioLoad, cardioVal > 0 {
                            HStack(spacing: 4) {
                                HealthLegendDot(color: HealthTheme.strainCardio)
                                Text(String(format: "Cardio %.1f", cardioVal))
                            }
                        }
                        if let stepsVal = dashboard.stepsLoad {
                            HStack(spacing: 4) {
                                HealthLegendDot(color: HealthTheme.strainSteps)
                                Text(String(format: "Steps %.1f", stepsVal))
                            }
                        }
                    }
                    .font(.caption)
                    .monospacedDigit()
                    .foregroundStyle(Brand.secondary)

                    if !dashboard.contributors.isEmpty {
                        Rule()
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(dashboard.contributors) { contributor in
                                Button {
                                    onOpenEffort(contributor.id)
                                } label: {
                                    HStack(spacing: 4) {
                                        Text("\(contributor.title) · \(contributor.isReviewed ? "Effort \(contributor.effort)/10" : "Effort 5/10 (default)") ·")
                                            .foregroundStyle(Brand.secondary)
                                        Text(contributor.isReviewed ? "Edit" : "Add review")
                                            .fontWeight(.semibold)
                                            .foregroundStyle(Brand.accent)
                                        Spacer(minLength: 0)
                                    }
                                    .font(.caption)
                                    .monospacedDigit()
                                    .frame(minHeight: 24)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("health.effort.\(contributor.id)")
                            }
                        }
                    }
                } else {
                    Text("Linear formula: (Active min × Effort / 5) + (Steps / 1,000).")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture { onSelectRoute(.strain) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.strain")
    }

    // MARK: - 6. Vitals Pair (HRV SDNN + RHR)

    private var vitalsPair: some View {
        let vitals = dashboard.vitals
        let sdnnText = vitals.hrvSDNN != nil ? vitals.hrvSDNNSubtitle : dashboard.hrvSDNNUnavailableReason
        let rhrText = vitals.rhrBPM != nil ? vitals.rhrSubtitle : dashboard.rhrUnavailableReason

        return HStack(alignment: .top, spacing: 10) {
            HealthCard(selected: wide && selectedRoute == .vitals, padding: 12) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        IndexLabel("HRV · SDNN")
                        Spacer(minLength: 4)
                        if vitals.hrvSDNN != nil {
                            HealthWhyPill(action: { onOpenWhy(.hrv) }, identifier: "health.why.hrv")
                        }
                    }
                    Text(vitals.hrvSDNN.map { "\($0) ms" } ?? "—")
                        .font(.system(size: 20, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(vitals.hrvSDNN != nil ? HealthTheme.hrvSDNN : Brand.control)
                    Text(sdnnText)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    HealthMiniVernier(
                        value: vitals.hrvSDNN,
                        minVal: 36,
                        maxVal: 76,
                        iqrLow: vitals.hrvSDNN != nil ? vitals.hrvSDNNIQR?.lowerBound : nil,
                        iqrHigh: vitals.hrvSDNN != nil ? vitals.hrvSDNNIQR?.upperBound : nil,
                        median: vitals.hrvSDNN != nil ? vitals.hrvSDNNMedian : nil,
                        tint: HealthTheme.hrvSDNN
                    )
                    if vitals.hrvRMSSD != nil {
                        let rmssdLabel = vitals.hrvRMSSDSource.map { "\($0) RMSSD · Separate" } ?? "RMSSD · Separate"
                        HealthChip(text: rmssdLabel, tone: .neutral, compact: true, allowTruncation: true)
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { onSelectRoute(.vitals) }
            }

            HealthCard(selected: wide && selectedRoute == .vitals, padding: 12) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        IndexLabel("RESTING HR")
                        Spacer(minLength: 4)
                        if dashboard.canExplain(.rhr) {
                            HealthWhyPill(action: { onOpenWhy(.rhr) }, identifier: "health.why.rhr")
                        }
                    }
                    Text(vitals.rhrBPM.map { "\($0) bpm" } ?? "—")
                        .font(.system(size: 20, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(vitals.rhrBPM != nil ? HealthTheme.rhr : Brand.control)
                    Text(rhrText)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    HealthMiniVernier(
                        value: vitals.rhrBPM,
                        minVal: 44,
                        maxVal: 66,
                        iqrLow: vitals.rhrBPM != nil ? vitals.rhrIQR?.lowerBound : nil,
                        iqrHigh: vitals.rhrBPM != nil ? vitals.rhrIQR?.upperBound : nil,
                        median: vitals.rhrBPM != nil ? vitals.rhrMedian : nil,
                        tint: HealthTheme.rhr
                    )
                    if vitals.rhrBPM != nil, let rhrSource = vitals.rhrSource, !rhrSource.isEmpty {
                        HealthChip(text: "Overnight · \(rhrSource)", tone: .neutral, compact: true, allowTruncation: true)
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { onSelectRoute(.vitals) }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.vitals")
    }

    // MARK: - 7. Clarity Trends (Full-Width — OS Surfaces omitted per v1 scope)

    private var clarityTrendsCard: some View {
        Button {
            onSelectRoute(.trends)
        } label: {
            HealthCard(selected: wide && selectedRoute == .trends, padding: 13) {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel("CLARITY TRENDS", tint: Brand.accent)
                        Text("7d · 30d · 90d")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                        Text("28d IQR bands · Vault history · SDNN & RMSSD separate")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chart.xyaxis.line")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                    Image(systemName: "chevron.right")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.control)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("health.trends")
    }

    // MARK: - 8. Daily Activity Strip

    private var dailyActivityCard: some View {
        let activity = dashboard.activity
        return HealthCard(padding: 12) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    IndexLabel("DAILY ACTIVITY")
                    Spacer(minLength: 4)
                    Text(activity.stepsSource ?? (activity.steps != nil ? "Daily activity" : "No source linked"))
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
                HStack(spacing: 10) {
                    activityStat(title: "Steps", value: dashboard.stepsFormatted ?? "—")
                    activityStat(title: "Distance", value: activity.distanceText ?? "—")
                    activityStat(title: "Active kcal", value: activity.activeEnergyText ?? "—")
                }
            }
        }
    }

    private func activityStat(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption)
                .foregroundStyle(Brand.secondary)
            Text(value)
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(value == "—" ? Brand.control : Brand.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 9. Duplicate Triage Row

    private var triageStatusRow: some View {
        let label: String
        let chipText: String
        let chipTone: HealthTone
        if dashboard.hasConflict {
            if let conflict = dashboard.workouts.first(where: \.isConflict)?.conflictDetail {
                label = "\(dashboard.conflictCount) offline conflict · \(conflict.localDevice) vs \(conflict.remoteDevice)"
            } else {
                label = "\(dashboard.conflictCount) offline conflict"
            }
            chipText = "Conflict"
            chipTone = .danger
        } else if dashboard.pendingCount > 0 {
            label = "\(dashboard.pendingCount) possible duplicates waiting"
            chipText = "Review"
            chipTone = .caution
        } else {
            label = "0 open · \(dashboard.autoMergedCount) auto-merged"
            chipText = "Clean"
            chipTone = .neutral
        }

        return Button {
            onSelectRoute(.triage)
        } label: {
            HealthCard(selected: wide && selectedRoute == .triage, tone: dashboard.hasConflict ? .danger : (dashboard.pendingCount > 0 ? .caution : .neutral), padding: 12) {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel("DUPLICATE TRIAGE")
                        Text(label)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                    }
                    Spacer(minLength: 8)
                    HealthChip(text: chipText, tone: chipTone, compact: true)
                    Image(systemName: "chevron.right")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.control)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("health.triage")
    }

    // MARK: - 10. Today's Timeline (Names Only — ZERO Scores)

    private var timelineSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                IndexLabel("TODAY'S TIMELINE")
                Spacer(minLength: 4)
                Text("Canonical entries")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }

            if dashboard.status == .empty {
                HealthCard(padding: 12) {
                    Text("No workouts or sleep sessions synced yet — values stay empty rather than showing 0.")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
            } else {
                ForEach(dashboard.workouts.filter { !$0.isPending && !$0.isConflict }) { workout in
                    let contributor = dashboard.contributors.first(where: { $0.workoutID == workout.id })
                    let loadSuffix = contributor?.load.map { String(format: " · +%.1f load", $0) } ?? ""
                    let splitSuffix = workout.decision == .separate ? " · Split" : ""
                    let accentBar: Color = workout.category == .strength ? HealthTheme.strainStrength : HealthTheme.strainCardio

                    Button {
                        onSelectRoute(.workout(workout.id))
                    } label: {
                        HealthCard(selected: wide && selectedRoute == .workout(workout.id), padding: 12) {
                            HStack(spacing: 10) {
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(accentBar)
                                    .frame(width: 3)
                                    .frame(minHeight: 42)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(workout.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                    Text("\(workout.subtitle)\(loadSuffix)")
                                        .font(.caption)
                                        .monospacedDigit()
                                        .foregroundStyle(Brand.secondary)
                                    Text("Primary: \(workout.primarySourceName)\(splitSuffix)")
                                        .font(.caption)
                                        .foregroundStyle(Brand.secondary)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right")
                                    .font(.caption.bold())
                                    .foregroundStyle(Brand.control)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("health.workout.\(workout.id)")
                }

                ForEach(dashboard.workouts.filter(\.isPending)) { pending in
                    Button {
                        onSelectRoute(.triage)
                    } label: {
                        HealthCard(tone: .caution, padding: 12) {
                            HStack(spacing: 10) {
                                VStack(alignment: .leading, spacing: 3) {
                                    HStack(spacing: 6) {
                                        Text(pending.title)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(Brand.text)
                                        HealthChip(text: "Possible duplicate", tone: .caution, compact: true)
                                    }
                                    Text(pending.recordings.map { "\($0.source) (\($0.windowText))" }.joined(separator: " · "))
                                        .font(.caption)
                                        .monospacedDigit()
                                        .foregroundStyle(Brand.secondary)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right")
                                    .font(.caption.bold())
                                    .foregroundStyle(Brand.caution)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }

                // Entry 1: Night Sleep
                Button {
                    onSelectRoute(.sleep)
                } label: {
                    HealthCard(selected: wide && selectedRoute == .sleep, padding: 12) {
                        HStack(spacing: 10) {
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .fill(HealthTheme.sleepDeep)
                                .frame(width: 3, height: 34)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Night Sleep")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                                Text(
                                    dashboard.sleep.timelineSummary
                                        ?? "— · \(dashboard.sleep.unavailableReason ?? (dashboard.hasPermission ? "No sleep synced" : "Read permission off"))"
                                )
                                .font(.caption)
                                .monospacedDigit()
                                .foregroundStyle(Brand.secondary)
                            }
                            Spacer(minLength: 4)
                            Image(systemName: "chevron.right")
                                .font(.caption.bold())
                                .foregroundStyle(Brand.control)
                        }
                    }
                }
                .buttonStyle(.plain)

                // Entry 2: Separate Daytime Naps
                ForEach(dashboard.sleep.naps) { nap in
                    Button {
                        onSelectRoute(.sleep)
                    } label: {
                        HealthCard(selected: wide && selectedRoute == .sleep, padding: 12) {
                            HStack(spacing: 10) {
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(HealthTheme.sleepREM)
                                    .frame(width: 3, height: 34)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(nap.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                    Text("\(nap.durationText) · \(nap.windowText) · \(nap.source) (separate entry)")
                                        .font(.caption)
                                        .monospacedDigit()
                                        .foregroundStyle(Brand.secondary)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right")
                                    .font(.caption.bold())
                                    .foregroundStyle(Brand.control)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - 11. Muscle Recovery Row

    private var muscleRecoveryRow: some View {
        Button {
            onOpenMuscles()
        } label: {
            HealthCard(padding: 12) {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel("MUSCLE RECOVERY")
                        Text("Canonical workouts count once toward muscle recovery")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.right")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.accent)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("health.muscleRecovery")
    }
}
