import SwiftUI

/// Hearth Fit Health v5 — Strictly Body & Recovery Drill-Down.
/// Matches screenshot `04-v5-iphone-health-drilldown.png` with ZERO duplicated Today
/// workout card or standalone morning call card.
///
/// Supports `wide: Bool = false` so Duo's 45% leading pane embeds the exact same
/// body without outer `NavigationStack` or nested `ScrollView`.
struct HealthDrilldownView: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(AccountVaultController.self) private var accountVault
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var wide: Bool = false
    var selectedRoute: HealthV5DetailRoute? = nil
    var onSelectRoute: ((HealthV5DetailRoute) -> Void)? = nil
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil

    @State private var navigationPath: [HealthV5DetailRoute] = []
    @State private var effortWorkoutID: String?
    @State private var accountSheetMode: AccountConnectionSheetMode?

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    var body: some View {
        Group {
            if wide {
                drilldownContent
            } else {
                NavigationStack(path: $navigationPath) {
                    Group {
                        if healthV5.showingPostWorkoutSummary {
                            PostWorkoutSummaryView(
                                wide: false,
                                backLabel: "Today",
                                onSelectRoute: { route in
                                    healthV5.showingPostWorkoutSummary = false
                                    openRoute(route)
                                },
                                onDone: {
                                    healthV5.showingPostWorkoutSummary = false
                                }
                            )
                        } else {
                            ScrollView {
                                drilldownContent
                                    .padding(.horizontal, 16)
                                    .padding(.top, 8)
                                    .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                                    .frame(maxWidth: 640)
                                    .frame(maxWidth: .infinity)
                            }
                            .workoutStartPane()
                            .background(HealthV5Colors.canvas.ignoresSafeArea())
                        }
                    }
                    .toolbar(.hidden, for: .navigationBar)
                    .navigationDestination(for: HealthV5DetailRoute.self) { route in
                        HealthV5DetailView(
                            route: route,
                            wide: false,
                            onSelectRoute: { nextRoute in
                                openRoute(nextRoute)
                            },
                            onOpenWhy: { metric in
                                triggerWhy(metric)
                            },
                            onDismiss: {
                                if !navigationPath.isEmpty {
                                    navigationPath.removeLast()
                                }
                            }
                        )
                    }
                }
                .onAppear {
                    syncActiveDetailIfNeeded()
                }
                .onChange(of: healthV5.activeHealthDetail) {
                    syncActiveDetailIfNeeded()
                }
                .onChange(of: navigationPath) {
                    if navigationPath.isEmpty {
                        healthV5.activeHealthDetail = nil
                    } else {
                        healthV5.activeHealthDetail = navigationPath.last
                    }
                }
                .sheet(
                    isPresented: Binding(
                        get: { healthV5.activeWhyMetric != nil },
                        set: { if !$0 { healthV5.activeWhyMetric = nil } }
                    )
                ) {
                    if let metric = healthV5.activeWhyMetric {
                        HealthWhySheet(metric: metric) { detailRoute in
                            openRoute(detailRoute)
                        }
                    }
                }
            }
        }
        .blocksWorkoutStart(accountSheetMode != nil || effortWorkoutID != nil || healthV5.activeWhyMetric != nil)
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
        .sheet(item: $accountSheetMode) { mode in
            AccountVaultSheet(initialMode: mode)
        }
    }

    private func syncActiveDetailIfNeeded() {
        guard !wide else { return }
        if let target = healthV5.activeHealthDetail {
            if target == .postWorkout {
                healthV5.activeHealthDetail = nil
                healthV5.showingPostWorkoutSummary = true
                return
            }
            if navigationPath.last != target {
                navigationPath = [target]
            }
        }
    }

    private func openRoute(_ route: HealthV5DetailRoute) {
        if route == .sleep {
            healthV5.sleepDestination = SleepDestination(origin: "Health")
            return
        }
        if route == .postWorkout {
            healthV5.showingPostWorkoutSummary = true
            return
        }
        if let onSelectRoute {
            onSelectRoute(route)
            return
        }
        if wide {
            healthV5.activeHealthDetail = route
        } else {
            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                if navigationPath.last != route {
                    navigationPath.append(route)
                }
            }
        }
    }

    private func triggerWhy(_ metric: HealthV5Metric) {
        guard snapshot.canExplain(metric) else { return }
        if let onOpenWhy {
            onOpenWhy(metric)
        } else {
            healthV5.openWhy(metric)
        }
    }

    private func isSelected(_ route: HealthV5DetailRoute) -> Bool {
        wide && selectedRoute == route
    }

    // MARK: - Main Body & Recovery Drill-Down Content

    private var drilldownContent: some View {
        VStack(alignment: .leading, spacing: 14) {
            headerSection

            if let syncError = snapshot.trainingSyncError, !syncError.isEmpty {
                statusBanner(
                    title: "Sync paused",
                    detail: syncError,
                    tone: .danger
                )
                .accessibilityIdentifier("healthv5.banner.syncError")
            }

            if accountVault.needsVaultSwitchConfirmation {
                accountActionBanner(
                    title: "Your account now uses a different vault.",
                    detail: "Syncing to your old vault stopped. Confirm before enrolling with the new vault.",
                    buttonTitle: "Review vault change",
                    tone: .caution,
                    identifier: "healthv5.banner.vaultChanged"
                )
            } else if accountVault.isRevoked {
                accountActionBanner(
                    title: "This phone was revoked",
                    detail: "Your local workouts stay on this iPhone. Sign in with Google again to reconnect.",
                    buttonTitle: "Reconnect",
                    tone: .danger,
                    identifier: "healthv5.banner.revoked"
                )
            }

            if snapshot.connection == .notLinked
                && snapshot.readiness.effectiveScore == nil
                && snapshot.sleepSessions.isEmpty
                && snapshot.hrvSeries.isEmpty
                && snapshot.rhr.todayBpm == nil
                && snapshot.activityLoad.totalLoad == nil
            {
                emptyUnlinkedBanner
            } else if snapshot.connection == .offline {
                let hasSavedData = healthV5.trendsWindow(for: .d90).hasAnyData
                    || snapshot.readiness.effectiveScore != nil
                    || !snapshot.sleepSessions.isEmpty
                    || !snapshot.hrvSeries.isEmpty
                    || snapshot.rhr.todayBpm != nil
                    || snapshot.activityLoad.totalLoad != nil
                statusBanner(
                    title: snapshot.statusLabel,
                    detail: hasSavedData
                        ? "Showing saved readings while your Mac vault is offline."
                        : HealthDetailEmptyReason.offline,
                    tone: .caution
                )
            } else if snapshot.connection == .permissionMissing {
                statusBanner(
                    title: snapshot.statusLabel,
                    detail: snapshot.readiness.missingReasonsText ?? "Turn on Apple Health read access to show overnight readings.",
                    tone: .caution
                )
            }

            if accountVault.isPaired { VaultHistoryLink() }
            readinessCard
            sleepCard
            vitalsRow
            activityLoadCard
            trendsRow
            reviewQueueRow
            recordedSourcesSection
        }
    }

    private var headerSection: some View {
        HealthV5AdaptiveRow(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Body & recovery")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(HealthV5Colors.secondary)
                Text("Health")
                    .font(.title.weight(.bold))
                    .tracking(-0.5)
                    .foregroundStyle(HealthV5Colors.text)
                    .accessibilityAddTraits(.isHeader)
            }
        } trailing: {
            if snapshot.connection == .notLinked {
                HealthV5StatusTag(text: snapshot.statusLabel, tone: .neutral)
                    .accessibilityIdentifier("healthv5.status.notLinked")
            } else if snapshot.connection == .offline || snapshot.connection == .permissionMissing {
                HealthV5StatusTag(text: snapshot.statusLabel, tone: .caution)
            }
        }
    }

    private var emptyUnlinkedBanner: some View {
        HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("No health data yet")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.text)
                    Text(
                        onboarding.shouldSuppressConnectionPrompts
                            ? "Readiness, sleep, overnight heart readings, and daily activity load appear here locally from Apple Health. Nothing is fabricated before data arrives."
                            : "Readiness, sleep, overnight heart readings, and daily activity load appear here once you link your local vault. Nothing is fabricated before data arrives."
                    )
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                }
                if !onboarding.shouldSuppressConnectionPrompts {
                    WrapLayout(spacing: 8, lineSpacing: 8) {
                        Button {
                            accountSheetMode = .automaticAutoSignIn
                        } label: {
                            Label(accountVault.isSignedIn ? accountVault.settingsSummary : "Sign in with Google", systemImage: "person.badge.key.fill")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(Brand.onAccent)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 40)
                                .background(Brand.accent, in: Plate(cut: 6))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.unpaired.signInWithGoogle")
                    }
                }
            }
        }
    }

    private func accountActionBanner(
        title: String,
        detail: String,
        buttonTitle: String,
        tone: HealthV5StatusTone,
        identifier: String
    ) -> some View {
        HealthV5ChamferCard(borderColor: tone.border, background: tone.background, padding: 12) {
            VStack(alignment: .leading, spacing: 8) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(tone.foreground)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)
                Button(buttonTitle) {
                    accountSheetMode = .automatic
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.accent)
                .buttonStyle(.plain)
                .frame(minHeight: 36)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }

    private func statusBanner(title: String, detail: String, tone: HealthV5StatusTone) -> some View {
        HealthV5ChamferCard(borderColor: tone.border, background: tone.background, padding: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(tone.foreground)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    // MARK: - 1. Readiness Card

    private var readinessCard: some View {
        let reading = healthV5.detailReading(\.readiness, current: snapshot.readiness.effectiveScore)
        let score = reading?.value
        let historical = reading?.historical == true
        let band = HealthV5ReadinessBand.from(
            vaultScore: score,
            recordedNights: snapshot.readiness.recordedNights,
            connection: snapshot.connection
        )
        let whyLabel = historical ? nil : snapshot.readinessWhyButtonLabel
        let dateLabel = reading?.label

        return HealthV5ChamferCard(
            borderColor: isSelected(.readiness) ? HealthV5Colors.accent : HealthV5Colors.separator,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text(HealthDetailLabels.readinessOverviewHeader(label: dateLabel))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("healthv5.readiness.header")
                } trailing: {
                    WrapLayout(spacing: 6, lineSpacing: 6) {
                        HealthV5ReadinessBadge(band: band)
                        if let whyLabel {
                            Button {
                                triggerWhy(.readiness)
                            } label: {
                                HStack(spacing: 3) {
                                    Text(whyLabel)
                                    Image(systemName: "chevron.right")
                                        .font(.caption2.weight(.semibold))
                                }
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.why.readiness")
                        }
                    }
                }

                HealthV5AdaptiveRow(spacing: 6) {
                    Text(score.map(String.init) ?? "—")
                        .font(.system(.title, design: .default).weight(.semibold).monospacedDigit())
                        .foregroundStyle(score != nil ? HealthV5Colors.foreground(for: band) : HealthV5Colors.control)
                        .accessibilityIdentifier("healthv5.readiness.score")
                } trailing: {
                    if historical, let label = dateLabel {
                        Text("Latest completed reading · \(label)")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    } else if let deltaText = readinessDeltaText {
                        Text(deltaText)
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                HealthV5ReadinessGauge(
                    score: score,
                    band: band,
                    usualRange: historical ? nil : snapshot.readiness.usualRange,
                    usualMedian: historical ? nil : snapshot.readiness.usualMedian,
                    buildingNights: band == .building ? snapshot.readiness.clampedBuildingNights : nil,
                    justReachedBaseline: !historical && snapshot.readiness.justReachedBaseline,
                    unavailableCaption: score == nil
                        ? snapshot.emptyReadinessReason
                        : nil
                )
                .accessibilityIdentifier("healthv5.readiness.gauge")

                HealthV5AdaptiveRow(spacing: 8) {
                    Text("40% HRV · 30% RHR · 30% sleep")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Button {
                        openRoute(.readiness)
                    } label: {
                        HStack(spacing: 4) {
                            Text("Readiness details")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.semibold))
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("healthv5.open.readiness")
                }
            }
        }
    }

    private var readinessDeltaText: String? {
        if let score = snapshot.readiness.effectiveScore, let median = snapshot.readiness.usualMedian {
            let delta = score - median
            if delta > 0 { return "+\(delta) vs usual \(median)" }
            if delta < 0 { return "\(delta) vs usual \(median)" }
            return "Matches usual \(median)"
        }
        if snapshot.connection == .notLinked {
            return nil
        }
        if snapshot.readinessBand == .building {
            return snapshot.readiness.firstWeekSubtitle
        }
        if snapshot.connection == .offline && snapshot.readiness.effectiveScore == nil {
            return snapshot.emptyReadinessReason
        }
        return snapshot.readiness.missingReasonsText ?? snapshot.readiness.reasonSummary
    }

    // MARK: - 2. Sleep Card

    @ViewBuilder private var sleepCard: some View {
        if let night = healthV5.sleepHistory.latest {
            SleepEntryCard(night: night)
        } else if !healthV5.sleepHistory.days.isEmpty {
            Button { healthV5.sleepDestination = SleepDestination(origin: "Health") } label: {
                SleepCard {
                    Label("Sleep", systemImage: "moon.fill")
                    Text("No overnight sleep recorded")
                    if healthV5.sleepHistory.days.contains(where: { !$0.naps.isEmpty }) {
                        Text("View other sleep and naps").foregroundStyle(HealthV5Colors.accent)
                    }
                }
            }.buttonStyle(.plain).accessibilityIdentifier("healthv5.open.sleep")
        } else { legacySleepCard }
    }

    private var legacySleepCard: some View {
        let selection = snapshot.primarySleepSelection
        let primary = selection?.primary
        let reading = healthV5.detailReading(\.sleepHours, current: primary?.asleepMinutes)
        let historical = reading?.historical == true
        let dateLabel = reading?.label
        let bedtimeText = HealthV5BedtimeFormatter.targetBedtimeText(
            bedtime: snapshot.bedtime,
            primarySleep: historical ? nil : primary
        )

        return HealthV5ChamferCard(
            borderColor: isSelected(.sleep) ? HealthV5Colors.accent : HealthV5Colors.separator,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text(HealthDetailLabels.sleepOverviewHeader(label: dateLabel))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("healthv5.sleep.header")
                } trailing: {
                    if !historical && snapshot.canExplain(.sleep) {
                        Button {
                            triggerWhy(.sleep)
                        } label: {
                            HStack(spacing: 3) {
                                Text("Why?")
                                Image(systemName: "chevron.right")
                                    .font(.caption2.weight(.semibold))
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.why.sleep")
                    }
                }

                HealthV5AdaptiveRow(spacing: 6) {
                    Text(reading.map { HealthV5Copy.formatDuration(minutes: $0.value) } ?? "—")
                        .font(.system(.title, design: .default).weight(.semibold).monospacedDigit())
                        .foregroundStyle(reading != nil ? HealthV5Colors.text : HealthV5Colors.control)
                        .accessibilityIdentifier("healthv5.sleep.value")
                } trailing: {
                    if let primary, !historical {
                        let effText = primary.efficiencyPercent.map { "\($0)% asleep · " } ?? ""
                        Text("\(effText)\(snapshot.bedtime.sleepGoal.formattedHours) goal")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    } else if let reading, historical {
                        Text("Latest completed reading · \(reading.label)")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    } else {
                        Text(snapshot.emptySleepReason)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                if let primary, !historical {
                    if primary.hasDetailedStages {
                        HealthV5SleepStageBar(session: primary, height: 10)
                    }
                    let windowPart = primary.windowText.map { " (\($0))" } ?? ""
                    Text("Using \(primary.deviceName)\(windowPart) · Bedtime target: \(bedtimeText).")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HealthV5AdaptiveRow(spacing: 8) {
                    if !historical, let nap = selection?.naps.first {
                        Text("Other sleep (\(nap.asleepMinutes) min) kept separate")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.sleep.napSeparate")
                    } else if primary != nil && !historical {
                        Text("Goal \(snapshot.bedtime.sleepGoal.formattedHours)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    } else {
                        Text("Global goal \(snapshot.bedtime.sleepGoal.formattedHours)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                } trailing: {
                    Button {
                        healthV5.sleepDestination = SleepDestination(origin: "Health")
                    } label: {
                        HStack(spacing: 4) {
                            Text("Sleep details")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.semibold))
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("healthv5.open.sleep")
                }
            }
        }
    }

    // MARK: - 3. Heartbeat Spacing (HRV) & Resting Heart Rate

    private var vitalsRow: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 12))

        return layout {
            hrvCard
            rhrCard
        }
    }

    private var hrvCard: some View {
        let separated = snapshot.separatedHRV
        let sdnnToday = separated.sdnn.first { $0.todayMs != nil }
        let rmssdToday = separated.rmssd.first { $0.todayMs != nil }
        let sdnnReading = healthV5.detailReading(\.hrvSDNN, current: sdnnToday?.todayMs)
        let rmssdReading = healthV5.detailReading(\.hrvRMSSD, current: rmssdToday?.todayMs)
        let hasSDNN = !separated.sdnn.isEmpty || sdnnReading != nil
        let hasRMSSD = !separated.rmssd.isEmpty || rmssdReading != nil
        let preferredMethod = HealthDetailReading.preferredMethod(
            sdnn: sdnnReading,
            rmssd: rmssdReading,
            hasSDNN: hasSDNN,
            hasRMSSD: hasRMSSD
        )
        let reading = preferredMethod == .sdnn ? sdnnReading : rmssdReading
        let historical = reading?.historical == true
        let primarySeries = separated.sdnn.first ?? separated.rmssd.first
        let hasBothMethods = !separated.sdnn.isEmpty && !separated.rmssd.isEmpty

        return HealthV5ChamferCard(
            borderColor: isSelected(.vitals) ? HealthV5Colors.accent : HealthV5Colors.separator,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top, spacing: 6) {
                    Text("Heartbeat spacing (HRV)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 4)
                    if !historical && snapshot.canExplain(.hrv) {
                        Button {
                            triggerWhy(.hrv)
                        } label: {
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .frame(minWidth: 24, minHeight: 24)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Why heartbeat spacing?")
                        .accessibilityIdentifier("healthv5.why.hrv")
                    }
                }

                if let reading {
                    Text(reading.label)
                        .font(.caption2)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("healthv5.hrv.dateLabel")
                }

                Text(reading.map { "\($0.value) ms" } ?? "—")
                    .font(.title3.weight(.semibold).monospacedDigit())
                    .foregroundStyle(
                        reading != nil
                            ? (preferredMethod == .sdnn ? HealthV5Colors.hrvSDNN : HealthV5Colors.hrvRMSSD)
                            : HealthV5Colors.control
                    )
                    .accessibilityIdentifier("healthv5.hrv.value")

                if !historical, let primarySeries {
                    Text(hrvDeltaCaption(for: primarySeries))
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    HealthV5MiniVernierBar(
                        value: primarySeries.todayMs,
                        usualRange: primarySeries.usualRangeMs,
                        usualMedian: primarySeries.usualMedianMs,
                        tint: primarySeries.method == .sdnn ? HealthV5Colors.hrvSDNN : HealthV5Colors.hrvRMSSD
                    )

                    if hasBothMethods,
                       let sdnn = separated.sdnn.first,
                       let rmssd = separated.rmssd.first {
                        Text("\(sdnn.deviceName) SDNN · \(rmssd.deviceName) RMSSD separate")
                            .font(.caption2)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.hrv.separatedNote")
                    } else {
                        Text("\(primarySeries.deviceName) · \(primarySeries.method.rawValue)")
                            .font(.caption2)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                } else if historical {
                    Text("\(preferredMethod.rawValue) · Latest completed reading")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    Text(snapshot.emptyHRVReason(for: preferredMethod))
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
    }

    private func hrvDeltaCaption(for series: HealthV5HRVSeries) -> String {
        if let today = series.todayMs, let usual = series.usualMedianMs {
            let delta = today - usual
            if delta > 0 {
                return "+\(delta) above usual \(usual) · \(series.deviceName)"
            } else if delta < 0 {
                return "\(abs(delta)) below usual \(usual) · \(series.deviceName)"
            }
            return "Matches usual \(usual) · \(series.deviceName)"
        }
        if series.todayMs == nil && snapshot.connection != .linked {
            return snapshot.emptyHRVReason(for: series.method)
        }
        return series.unavailableReason ?? series.deviceName
    }

    private var rhrCard: some View {
        let rhr = snapshot.rhr
        let reading = healthV5.detailReading(\.rhrBpm, current: rhr.todayBpm)
        let historical = reading?.historical == true

        return HealthV5ChamferCard(
            borderColor: isSelected(.vitals) ? HealthV5Colors.accent : HealthV5Colors.separator,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top, spacing: 6) {
                    Text("Resting heart rate")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 4)
                    if !historical && snapshot.canExplain(.rhr) {
                        Button {
                            triggerWhy(.rhr)
                        } label: {
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .frame(minWidth: 24, minHeight: 24)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Why resting heart rate?")
                        .accessibilityIdentifier("healthv5.why.rhr")
                    }
                }

                if let reading {
                    Text(reading.label)
                        .font(.caption2)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("healthv5.rhr.dateLabel")
                }

                Text(reading.map { "\($0.value) bpm" } ?? "—")
                    .font(.title3.weight(.semibold).monospacedDigit())
                    .foregroundStyle(reading != nil ? HealthV5Colors.rhrPulse : HealthV5Colors.control)
                    .accessibilityIdentifier("healthv5.rhr.value")

                if historical, let reading {
                    Text("Latest completed reading · \(reading.label)")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    Text(rhrDeltaCaption(for: rhr))
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    HealthV5MiniVernierBar(
                        value: rhr.todayBpm,
                        usualRange: rhr.usualRangeBpm,
                        usualMedian: rhr.usualMedianBpm,
                        tint: HealthV5Colors.rhrPulse
                    )
                }

                Button {
                    openRoute(.vitals)
                } label: {
                    HStack(spacing: 4) {
                        Text("Heart history")
                        Image(systemName: "chevron.right")
                            .font(.caption2.weight(.semibold))
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.accent)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("healthv5.open.vitals")
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
    }

    private func rhrDeltaCaption(for rhr: HealthV5RHRReading) -> String {
        let deviceSuffix = rhr.deviceName.map { " · \($0)" } ?? ""
        if let today = rhr.todayBpm, let usual = rhr.usualMedianBpm {
            let delta = today - usual
            if delta < 0 {
                return "\(abs(delta)) lower than usual \(usual)\(deviceSuffix)"
            } else if delta > 0 {
                return "\(delta) higher than usual \(usual)\(deviceSuffix)"
            }
            return "Matches usual \(usual)\(deviceSuffix)"
        }
        if rhr.todayBpm == nil {
            return snapshot.emptyRHRReason
        }
        return rhr.unavailableReason ?? HealthV5Copy.noReadingLastNight
    }

    // MARK: - 4. Daily Activity Load Card

    private var activityLoadCard: some View {
        let load = snapshot.activityLoad

        return HealthV5ChamferCard(
            borderColor: isSelected(.activityLoad) ? HealthV5Colors.accent : HealthV5Colors.separator,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text("Daily activity load")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    if snapshot.canExplain(.activityLoad) {
                        Button {
                            triggerWhy(.activityLoad)
                        } label: {
                            HStack(spacing: 3) {
                                Text("Why?")
                                Image(systemName: "chevron.right")
                                    .font(.caption2.weight(.semibold))
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.why.activityLoad")
                    }
                }

                HealthV5AdaptiveRow(spacing: 6) {
                    Text(load.formattedTotalLoad)
                        .font(.system(.title, design: .default).weight(.semibold).monospacedDigit())
                        .foregroundStyle(load.totalLoad != nil ? HealthV5Colors.text : HealthV5Colors.control)
                        .accessibilityIdentifier("healthv5.load.value")
                } trailing: {
                    if let avg = load.sevenDayAverage, load.totalLoad != nil {
                        Text(String(format: "7-day avg %.1f", avg))
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    } else if load.totalLoad == nil {
                        Text(load.unavailableReason ?? "No activity yet")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }

                if load.totalLoad != nil {
                    HealthV5ActivityLoadBar(load: load)

                    WrapLayout(spacing: 12, lineSpacing: 6) {
                        loadLegendItem(color: HealthV5Colors.loadLifting, text: String(format: "Lifting %.1f", load.liftingLoad))
                        if load.cardioLoad > 0 {
                            loadLegendItem(color: HealthV5Colors.loadCardio, text: String(format: "Cardio %.1f", load.cardioLoad))
                        }
                        if let stepsLoad = load.stepsLoad {
                            loadLegendItem(color: HealthV5Colors.loadSteps, text: String(format: "Steps %.1f", stepsLoad))
                        }
                    }

                    if let primaryWorkout = load.workouts.first {
                        Rule()
                        HealthV5AdaptiveRow(spacing: 8) {
                            Button {
                                effortWorkoutID = primaryWorkout.id
                            } label: {
                                Text(
                                    primaryWorkout.isDefaultEffort
                                        ? "Effort \(primaryWorkout.effortBadgeText) (default) · Add review"
                                        : "Effort \(primaryWorkout.effortBadgeText) (rated) · Edit"
                                )
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.accent)
                                .multilineTextAlignment(.leading)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.load.effortCue")
                        } trailing: {
                            Button {
                                openRoute(.activityLoad)
                            } label: {
                                HStack(spacing: 4) {
                                    Text("Load details")
                                    Image(systemName: "chevron.right")
                                        .font(.caption2.weight(.semibold))
                                }
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.open.activityLoad")
                        }
                    }
                } else {
                    Text("(Active min × workout effort ÷ 5) + (Steps ÷ 1,000).")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
        }
    }

    private func loadLegendItem(color: Color, text: String) -> some View {
        HStack(spacing: 5) {
            Circle()
                .fill(color)
                .frame(width: 7, height: 7)
                .accessibilityHidden(true)
            Text(text)
                .font(.caption.monospacedDigit())
                .foregroundStyle(HealthV5Colors.secondary)
        }
    }

    // MARK: - 5. Trends Row (7D / 30D / 90D)

    private var trendsRow: some View {
        Button {
            openRoute(.trends)
        } label: {
            HealthV5ChamferCard(
                borderColor: isSelected(.trends) ? HealthV5Colors.accent : HealthV5Colors.separator,
                background: HealthV5Colors.surface
            ) {
                HStack(spacing: 12) {
                    Image(systemName: "chart.xyaxis.line")
                        .font(.headline)
                        .foregroundStyle(HealthV5Colors.accent)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Trends · 7D, 30D, and 90D")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text(
                            HealthTrendsCopy.subtitle(
                                connection: snapshot.connection,
                                loadState: healthV5.trendsLoadState,
                                window: healthV5.trendsWindow(for: .d90)
                            )
                        )
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.trends.rowSubtitle")
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.control)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("healthv5.open.trends")
    }

    // MARK: - 6. Review Queue Row (Duplicates & Offline Conflicts)

    private var reviewQueueRow: some View {
        let openCount = snapshot.openAlertCount
        let hasConflict = snapshot.hasConflictAlert
        let borderColor: Color = {
            if isSelected(.triage) { return HealthV5Colors.accent }
            if hasConflict { return HealthV5Colors.dangerBorder }
            if openCount > 0 { return HealthV5Colors.cautionBorder }
            return HealthV5Colors.separator
        }()

        return Button {
            openRoute(.triage)
        } label: {
            HealthV5ChamferCard(borderColor: borderColor, background: HealthV5Colors.surface) {
                HStack(spacing: 12) {
                    Image(systemName: hasConflict ? "exclamationmark.triangle.fill" : "square.stack.3d.up")
                        .font(.headline)
                        .foregroundStyle(
                            hasConflict
                                ? HealthV5Colors.danger
                                : (openCount > 0 ? HealthV5Colors.caution : HealthV5Colors.secondary)
                        )
                        .accessibilityHidden(true)

                    VStack(alignment: .leading, spacing: 2) {
                        Text("Review queue · Duplicates & conflicts")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text(reviewQueueSubtitle)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    Spacer(minLength: 8)

                    if openCount > 0 {
                        HealthV5StatusTag(
                            text: hasConflict ? "!" : "\(openCount)",
                            tone: hasConflict ? .danger : .caution
                        )
                    }

                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.control)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("healthv5.open.triage")
    }

    private var reviewQueueSubtitle: String {
        let hasDeviceConflict = snapshot.hasOfflineWorkoutConflictAlert || snapshot.hasVaultSyncConflictAlert
        if hasDeviceConflict && snapshot.hasReplicaConflictAlert {
            return "Device and replica conflicts waiting for review"
        }
        if snapshot.hasReplicaConflictAlert {
            let count = snapshot.openReplicaTriageItems.count
            return count > 1
                ? "\(count) private replica mismatches waiting for vault confirmation"
                : "Private replica mismatch waiting for vault confirmation"
        }
        if hasDeviceConflict {
            return "Review possible duplicate workouts"
        }
        if snapshot.openAlertCount == 1 {
            return "1 overlapping workout waiting for review"
        }
        if snapshot.openAlertCount > 1 {
            return "\(snapshot.openAlertCount) items waiting for review"
        }
        return "All recordings settled · Originals are never deleted"
    }

    // MARK: - 7. Recorded Sources (Canonical-Only)

    private var recordedSourcesSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Recorded sources")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)
                .padding(.top, 2)

            if snapshot.canonicalWorkouts.isEmpty && snapshot.recordedSources.isEmpty {
                HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                    Text("No recorded sources linked yet.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("healthv5.sources.empty")
                }
            } else {
                ForEach(snapshot.canonicalWorkouts) { workout in
                    Button {
                        openRoute(.workout(workout.id))
                    } label: {
                        HealthV5ChamferCard(
                            borderColor: isSelected(.workout(workout.id)) ? HealthV5Colors.accent : HealthV5Colors.separator,
                            background: HealthV5Colors.surface
                        ) {
                            HStack(spacing: 12) {
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(HealthV5Colors.push)
                                    .frame(width: 4)
                                    .frame(minHeight: 36)
                                    .accessibilityHidden(true)

                                VStack(alignment: .leading, spacing: 3) {
                                    Text(workout.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(HealthV5Colors.text)
                                    if let primary = workout.primaryRecording {
                                        Text(
                                            workout.decision == .separate
                                                ? "Kept separate · \(workout.recordings.count) recordings"
                                                : "Main source: \(primary.sourceName)"
                                        )
                                        .font(.caption)
                                        .foregroundStyle(HealthV5Colors.secondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                    }
                                }

                                Spacer(minLength: 8)
                                Image(systemName: "chevron.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.control)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("healthv5.source.workout.\(workout.id)")
                }

                if !snapshot.recordedSources.isEmpty {
                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        VStack(alignment: .leading, spacing: 8) {
                            ForEach(Array(snapshot.recordedSources.enumerated()), id: \.element.id) { index, source in
                                if index > 0 { Rule() }
                                HealthV5AdaptiveRow(spacing: 8) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(source.name)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(HealthV5Colors.text)
                                        Text(source.category)
                                            .font(.caption)
                                            .foregroundStyle(HealthV5Colors.secondary)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                } trailing: {
                                    HealthV5StatusTag(
                                        text: source.lastSyncedText,
                                        tone: source.isStale ? .caution : .neutral
                                    )
                                }
                            }
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("healthv5.sources.canonicalList")
                }
            }
        }
    }
}
