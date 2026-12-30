import Foundation

enum HealthDemoState: String, CaseIterable, Sendable {
    case normal
    case low
    case triage
    case building
    case permission
    case offline
    case empty
    case conflict
}

enum HealthRoute: Hashable, Sendable {
    case readiness
    case sleep
    case strain
    case trends
    case vitals
    case workout(String)
    case triage
}

struct HealthDashboard: Equatable, Sendable {
    enum Metric: String, CaseIterable, Hashable, Sendable {
        case readiness = "Readiness"
        case sleep = "Sleep"
        case strain = "Strain"
        case hrv = "HRV"
        case restingHR = "Resting heart rate"
        case activity = "Daily activity"
    }

    enum Status: Equatable, Sendable {
        case empty
        case buildingBaseline(days: Int)
        case ready
        case missingPermission
    }

    enum ReadinessTone: Equatable, Sendable {
        case high
        case moderate
        case low
        case unavailable
    }

    struct ReadinessSnapshot: Equatable, Sendable {
        let score: Int?
        let bandLabel: String
        let tone: ReadinessTone
        let deltaLabel: String
        let median28d: Int?
        let iqrLow: Int?
        let iqrHigh: Int?
        let hrvText: String?
        let rhrText: String?
        let sleepText: String?
        let unavailableReason: String?
    }

    struct SleepStages: Equatable, Sendable {
        let deepMinutes: Int
        let coreMinutes: Int
        let remMinutes: Int
        let awakeMinutes: Int

        var totalMinutes: Int {
            max(1, deepMinutes + coreMinutes + remMinutes + awakeMinutes)
        }

        var deepFraction: Double { Double(deepMinutes) / Double(totalMinutes) }
        var coreFraction: Double { Double(coreMinutes) / Double(totalMinutes) }
        var remFraction: Double { Double(remMinutes) / Double(totalMinutes) }
        var awakeFraction: Double { Double(awakeMinutes) / Double(totalMinutes) }

        var deepPercent: Int { Int((deepFraction * 100).rounded()) }
        var corePercent: Int { Int((coreFraction * 100).rounded()) }
        var remPercent: Int { Int((remFraction * 100).rounded()) }
        var awakePercent: Int { Int((awakeFraction * 100).rounded()) }

        var deepText: String { HealthDashboard.formatDuration(minutes: deepMinutes) }
        var coreText: String { HealthDashboard.formatDuration(minutes: coreMinutes) }
        var remText: String { HealthDashboard.formatDuration(minutes: remMinutes) }
        var awakeText: String { HealthDashboard.formatDuration(minutes: awakeMinutes) }
    }

    struct NapEntry: Identifiable, Equatable, Sendable {
        let id: String
        let title: String
        let durationText: String
        let windowText: String
        let source: String
    }

    struct DayHours: Identifiable, Equatable, Sendable {
        let id: String
        let label: String
        let hours: Double
    }

    struct SleepSnapshot: Equatable, Sendable {
        var mainMinutes: Int?
        var mainDurationText: String?
        var efficiencyPercent: Int?
        var inBedText: String?
        var stages: SleepStages?
        var primarySource: String?
        var overlapNote: String?
        var naps: [NapEntry]
        var sevenDayHours: [DayHours]
        var unavailableReason: String?

        init(
            mainMinutes: Int? = nil,
            mainDurationText: String? = nil,
            efficiencyPercent: Int? = nil,
            inBedText: String? = nil,
            stages: SleepStages? = nil,
            primarySource: String? = nil,
            overlapNote: String? = nil,
            naps: [NapEntry] = [],
            sevenDayHours: [DayHours] = [],
            unavailableReason: String? = nil
        ) {
            self.mainMinutes = mainMinutes
            self.mainDurationText = mainDurationText ?? mainMinutes.map(HealthDashboard.formatDuration(minutes:))
            self.efficiencyPercent = efficiencyPercent
            self.inBedText = inBedText
            self.stages = stages
            self.primarySource = primarySource
            self.overlapNote = overlapNote
            self.naps = naps
            self.sevenDayHours = sevenDayHours
            self.unavailableReason = unavailableReason
        }
    }

    enum WorkoutCategory: String, Codable, Equatable, Sendable {
        case strength
        case cardio
    }

    struct StrainContributor: Identifiable, Equatable, Sendable {
        let id: String
        let workoutID: String?
        let title: String
        let category: WorkoutCategory
        let subtitle: String
        let activeMinutes: Int?
        let minutesSource: String?
        var reviewedEffort: Int?

        init(
            id: String,
            workoutID: String? = nil,
            title: String,
            category: WorkoutCategory,
            subtitle: String,
            activeMinutes: Int?,
            minutesSource: String? = nil,
            reviewedEffort: Int? = nil
        ) {
            self.id = id
            self.workoutID = workoutID
            self.title = title
            self.category = category
            self.subtitle = subtitle
            self.activeMinutes = activeMinutes
            self.minutesSource = minutesSource
            self.reviewedEffort = reviewedEffort
        }

        var effort: Int { reviewedEffort ?? 5 }
        var isReviewed: Bool { reviewedEffort != nil }

        var load: Double? {
            guard let activeMinutes, activeMinutes > 0 else { return nil }
            let raw = Double(activeMinutes) * Double(effort) / 5.0
            return (raw * 10).rounded() / 10
        }

        var reviewLabel: String {
            if isReviewed {
                return "Effort \(effort)/10 (reviewed) · Edit review"
            }
            return "Effort 5/10 (default) · Add review"
        }

        var overviewReviewLabel: String {
            if isReviewed {
                return "\(title) · Effort \(effort)/10 · Edit"
            }
            return "\(title) · Effort 5/10 (default) · Add review"
        }
    }

    struct ActivitySnapshot: Equatable, Sendable {
        var steps: Int?
        var stepsSource: String?
        var distanceText: String?
        var activeEnergyText: String?
        var strainAverage7d: Double?

        init(
            steps: Int? = nil,
            stepsSource: String? = nil,
            distanceText: String? = nil,
            activeEnergyText: String? = nil,
            strainAverage7d: Double? = nil
        ) {
            self.steps = steps
            self.stepsSource = stepsSource
            self.distanceText = distanceText
            self.activeEnergyText = activeEnergyText
            self.strainAverage7d = strainAverage7d
        }
    }

    struct VitalsSnapshot: Equatable, Sendable {
        var hrvSDNN: Int?
        var hrvSDNNMedian: Int?
        var hrvSDNNIQR: ClosedRange<Int>?
        var hrvSDNNSubtitle: String
        var hrvRMSSD: Int?
        var hrvRMSSDMedian: Int?
        var hrvRMSSDIQR: ClosedRange<Int>?
        var hrvRMSSDSubtitle: String
        var rhrBPM: Int?
        var rhrMedian: Int?
        var rhrIQR: ClosedRange<Int>?
        var rhrSubtitle: String

        init(
            hrvSDNN: Int? = nil,
            hrvSDNNMedian: Int? = nil,
            hrvSDNNIQR: ClosedRange<Int>? = nil,
            hrvSDNNSubtitle: String = "No data yet",
            hrvRMSSD: Int? = nil,
            hrvRMSSDMedian: Int? = nil,
            hrvRMSSDIQR: ClosedRange<Int>? = nil,
            hrvRMSSDSubtitle: String = "Separate baseline",
            rhrBPM: Int? = nil,
            rhrMedian: Int? = nil,
            rhrIQR: ClosedRange<Int>? = nil,
            rhrSubtitle: String = "No data yet"
        ) {
            self.hrvSDNN = hrvSDNN
            self.hrvSDNNMedian = hrvSDNNMedian
            self.hrvSDNNIQR = hrvSDNNIQR
            self.hrvSDNNSubtitle = hrvSDNNSubtitle
            self.hrvRMSSD = hrvRMSSD
            self.hrvRMSSDMedian = hrvRMSSDMedian
            self.hrvRMSSDIQR = hrvRMSSDIQR
            self.hrvRMSSDSubtitle = hrvRMSSDSubtitle
            self.rhrBPM = rhrBPM
            self.rhrMedian = rhrMedian
            self.rhrIQR = rhrIQR
            self.rhrSubtitle = rhrSubtitle
        }
    }

    struct MorningBriefLine: Identifiable, Equatable, Sendable {
        let id: String
        let code: String
        let text: String
    }

    enum WhyTopic: String, Identifiable, Hashable, Sendable {
        case readiness
        case sleep
        case strain
        case hrv
        case rhr

        var id: String { rawValue }
    }

    struct WhyRow: Identifiable, Equatable, Sendable {
        let id: String
        let title: String
        let detail: String
        let value: String
    }

    struct WhyBreakdown: Equatable, Sendable {
        let title: String
        let subtitle: String
        let rows: [WhyRow]
        let footer: String
    }

    var hasPermission: Bool
    var offline: Bool
    var offlineDurationText: String?
    var baselineDays: Int
    var readings: [Metric: String]
    var workouts: [UnifiedWorkout]

    var sleepGoalMinutes: Int
    var baseReadinessScore: Int?
    var readinessMedian28d: Int?
    var readinessIQRLow: Int?
    var readinessIQRHigh: Int?
    var readinessUnavailableReason: String?

    var sleep: SleepSnapshot
    var contributors: [StrainContributor]
    var activity: ActivitySnapshot
    var vitals: VitalsSnapshot

    var morningBriefOpen: Bool
    var suggestionDismissed: Bool
    var lastSyncedText: String?
    var lastToast: String?
    var autoMergedCount: Int
    var dateHeaderText: String
    var demoState: HealthDemoState?

    private var effortHistory: [[StrainContributor]] = []

    init(
        hasPermission: Bool = true,
        offline: Bool = false,
        offlineDurationText: String? = nil,
        baselineDays: Int = 0,
        readings: [Metric: String] = [:],
        workouts: [UnifiedWorkout] = [],
        sleepGoalMinutes: Int = 480,
        baseReadinessScore: Int? = nil,
        readinessMedian28d: Int? = nil,
        readinessIQRLow: Int? = nil,
        readinessIQRHigh: Int? = nil,
        readinessUnavailableReason: String? = nil,
        sleep: SleepSnapshot = SleepSnapshot(),
        contributors: [StrainContributor] = [],
        activity: ActivitySnapshot = ActivitySnapshot(),
        vitals: VitalsSnapshot = VitalsSnapshot(),
        morningBriefOpen: Bool = false,
        suggestionDismissed: Bool = false,
        lastSyncedText: String? = nil,
        lastToast: String? = nil,
        autoMergedCount: Int = 0,
        dateHeaderText: String = "TODAY",
        demoState: HealthDemoState? = nil
    ) {
        self.hasPermission = hasPermission
        self.offline = offline
        self.offlineDurationText = offlineDurationText
        self.baselineDays = baselineDays
        self.readings = readings
        self.workouts = workouts
        self.sleepGoalMinutes = Self.clampedSleepGoalMinutes(sleepGoalMinutes)
        self.baseReadinessScore = baseReadinessScore
        self.readinessMedian28d = readinessMedian28d
        self.readinessIQRLow = readinessIQRLow
        self.readinessIQRHigh = readinessIQRHigh
        self.readinessUnavailableReason = readinessUnavailableReason
        self.sleep = sleep
        self.contributors = contributors
        self.activity = activity
        self.vitals = vitals
        self.morningBriefOpen = morningBriefOpen
        self.suggestionDismissed = suggestionDismissed
        self.lastSyncedText = lastSyncedText
        self.lastToast = lastToast
        self.autoMergedCount = autoMergedCount
        self.dateHeaderText = dateHeaderText
        self.demoState = demoState
    }

    // MARK: - Status & Availability

    private var hasAnyData: Bool {
        baselineDays > 0
            || !readings.isEmpty
            || !workouts.isEmpty
            || !contributors.isEmpty
            || sleep.mainMinutes != nil
            || vitals.hrvSDNN != nil
            || vitals.rhrBPM != nil
            || activity.steps != nil
    }

    var status: Status {
        if !hasPermission { return .missingPermission }
        if !hasAnyData { return .empty }
        return baselineDays < 7 ? .buildingBaseline(days: baselineDays) : .ready
    }

    var sleepGoalHours: Double {
        Double(sleepGoalMinutes) / 60.0
    }

    var sleepGoalFormatted: String {
        if sleepGoalMinutes % 60 == 0 {
            return String(format: "%.1fh", sleepGoalHours)
        }
        if sleepGoalMinutes % 30 == 0 {
            return String(format: "%.1fh", sleepGoalHours)
        }
        return String(format: "%.2fh", sleepGoalHours)
    }

    mutating func setSleepGoal(minutes: Int) {
        sleepGoalMinutes = Self.clampedSleepGoalMinutes(minutes)
    }

    mutating func resetSleepGoal() {
        sleepGoalMinutes = 480
    }

    private static func clampedSleepGoalMinutes(_ minutes: Int) -> Int {
        let clamped = min(600, max(360, minutes))
        return ((clamped + 7) / 15) * 15
    }

    // MARK: - Readiness (No Partial Scoring)

    var readiness: ReadinessSnapshot {
        let hrvText = vitals.hrvSDNN.map { "\($0) ms" }
        let rhrText = vitals.rhrBPM.map { "\($0) bpm" }
        let sleepText = sleep.mainDurationText

        if !hasPermission {
            let reason = readinessUnavailableReason ?? "Sleep & HRV read permission off (no partial score)"
            return ReadinessSnapshot(
                score: nil,
                bandLabel: "Unavailable",
                tone: .unavailable,
                deltaLabel: reason,
                median28d: nil,
                iqrLow: nil,
                iqrHigh: nil,
                hrvText: hrvText,
                rhrText: rhrText,
                sleepText: sleepText,
                unavailableReason: reason
            )
        }

        if status == .empty {
            let reason = readinessUnavailableReason ?? "No nights synced yet"
            return ReadinessSnapshot(
                score: nil,
                bandLabel: "Not linked",
                tone: .unavailable,
                deltaLabel: reason,
                median28d: nil,
                iqrLow: nil,
                iqrHigh: nil,
                hrvText: nil,
                rhrText: nil,
                sleepText: nil,
                unavailableReason: reason
            )
        }

        if baselineDays < 7 {
            let remaining = max(1, 7 - baselineDays)
            let reason = "\(baselineDays) of 7 nights collected · \(remaining) more needed"
            return ReadinessSnapshot(
                score: nil,
                bandLabel: "Building baseline",
                tone: .unavailable,
                deltaLabel: reason,
                median28d: nil,
                iqrLow: nil,
                iqrHigh: nil,
                hrvText: hrvText,
                rhrText: rhrText,
                sleepText: sleepText,
                unavailableReason: reason
            )
        }

        // Strict no-partial-scoring rule: all 3 inputs (HRV, RHR, Sleep) must exist.
        guard let base = baseReadinessScore,
              vitals.hrvSDNN != nil,
              vitals.rhrBPM != nil,
              sleep.mainMinutes != nil
        else {
            let reason = readinessUnavailableReason ?? "Waiting for HRV, RHR, and Sleep (no partial score)"
            return ReadinessSnapshot(
                score: nil,
                bandLabel: "Unavailable",
                tone: .unavailable,
                deltaLabel: reason,
                median28d: readinessMedian28d,
                iqrLow: readinessIQRLow,
                iqrHigh: readinessIQRHigh,
                hrvText: hrvText,
                rhrText: rhrText,
                sleepText: sleepText,
                unavailableReason: reason
            )
        }

        let goalDelta = Int(((8.0 - sleepGoalHours) * 4.0).rounded())
        let adjusted: Int
        if base < 55 {
            adjusted = min(54, max(25, base + goalDelta))
        } else {
            adjusted = min(98, max(55, base + goalDelta))
        }

        let med = readinessMedian28d ?? 76
        let delta = adjusted - med
        let deltaPrefix = delta >= 0 ? "+\(delta)" : "\(delta)"
        let tone: ReadinessTone
        let bandLabel: String
        if adjusted < 55 {
            tone = .low
            bandLabel = "Below baseline"
        } else if adjusted >= 75 {
            tone = .high
            bandLabel = "Ready"
        } else {
            tone = .moderate
            bandLabel = "Steady"
        }

        return ReadinessSnapshot(
            score: adjusted,
            bandLabel: bandLabel,
            tone: tone,
            deltaLabel: "\(deltaPrefix) vs 28d med \(med)",
            median28d: med,
            iqrLow: readinessIQRLow ?? 68,
            iqrHigh: readinessIQRHigh ?? 84,
            hrvText: hrvText,
            rhrText: rhrText,
            sleepText: sleepText,
            unavailableReason: nil
        )
    }

    // MARK: - Linear Additive Strain (Explicitly NOT WHOOP 0-21)

    var strengthLoad: Double? {
        let loads = contributors.filter { $0.category == .strength }.compactMap(\.load)
        guard !loads.isEmpty else { return nil }
        return Self.round1(loads.reduce(0, +))
    }

    var cardioLoad: Double? {
        let loads = contributors.filter { $0.category == .cardio }.compactMap(\.load)
        guard !loads.isEmpty else { return nil }
        return Self.round1(loads.reduce(0, +))
    }

    var stepsLoad: Double? {
        guard let steps = activity.steps else { return nil }
        return Self.round1(Double(steps) / 1000.0)
    }

    var strain: Double? {
        let s = strengthLoad ?? 0
        let c = cardioLoad ?? 0
        let st = stepsLoad ?? 0
        guard strengthLoad != nil || cardioLoad != nil || stepsLoad != nil else { return nil }
        return Self.round1(s + c + st)
    }

    var strainAverage: Double? {
        guard baselineDays >= 7 else { return nil }
        return activity.strainAverage7d
    }

    var canUndoEffort: Bool { !effortHistory.isEmpty }

    mutating func review(_ id: String, effort: Int) {
        guard let idx = contributors.firstIndex(where: { $0.id == id }) else { return }
        let clamped = min(10, max(1, effort))
        effortHistory.append(contributors)
        contributors[idx].reviewedEffort = clamped
        lastToast = "Updated \(contributors[idx].title) effort to \(clamped)/10"
    }

    mutating func resetEffort(_ id: String) {
        guard let idx = contributors.firstIndex(where: { $0.id == id }) else { return }
        effortHistory.append(contributors)
        contributors[idx].reviewedEffort = nil
        lastToast = "Reset \(contributors[idx].title) effort to 5/10 (default)"
    }

    mutating func undoEffort() {
        guard let previous = effortHistory.popLast() else { return }
        contributors = previous
        lastToast = nil
    }

    // MARK: - Triage, Conflicts & Today's Call

    var pendingCount: Int {
        workouts.filter(\.isPending).count
    }

    var conflictCount: Int {
        workouts.filter(\.isConflict).count
    }

    var hasConflict: Bool { conflictCount > 0 }

    var badgeCount: Int {
        hasConflict ? conflictCount : pendingCount
    }

    var suggestLightDay: Bool {
        !suggestionDismissed && readiness.score.map { $0 < 55 } == true
    }

    mutating func dismissSuggestion() {
        suggestionDismissed = true
    }

    var syncChipLabel: String {
        if !hasPermission { return "Permission off" }
        if status == .empty { return "Not linked" }
        if hasConflict { return "\(conflictCount) conflict" }
        if offline {
            if let offlineDurationText {
                return "Vault offline · \(offlineDurationText)"
            }
            return "Vault offline"
        }
        if pendingCount > 0 { return "\(pendingCount) to review" }
        return "Vault synced"
    }

    var syncChipTone: ReadinessTone {
        if !hasPermission { return .low }
        if status == .empty { return .unavailable }
        if hasConflict { return .low }
        if offline || pendingCount > 0 { return .low }
        return .high
    }

    var stepsFormatted: String? {
        guard let steps = activity.steps else { return nil }
        return Self.formatInteger(steps)
    }

    var morningBriefLines: [MorningBriefLine] {
        let overnight: String
        let training: String
        let vault: String

        if !hasPermission {
            let rhrPart = vitals.rhrBPM.map { " · RHR \($0) bpm" } ?? ""
            overnight = "Sleep & HRV read access off in Apple Health\(rhrPart)."
            training = "Plan as scheduled (Readiness waits for all 3 signals) — non-binding."
            vault = "Read-only access needed · Hearth Fit never writes back to Apple Health."
        } else if status == .empty {
            overnight = "No sleep or overnight vitals synced yet (0 days collected)."
            training = "Plan as scheduled — strictly non-binding."
            vault = "Not linked · Pair your local Mac mini Vault for read-only sync."
        } else if case .buildingBaseline(let days) = status {
            let sleepStr = sleep.mainDurationText ?? "—"
            let effStr = sleep.efficiencyPercent.map { " (\($0)% eff)" } ?? ""
            let hrvStr = vitals.hrvSDNN.map { "\($0) ms" } ?? "—"
            let rhrStr = vitals.rhrBPM.map { "\($0) bpm" } ?? "—"
            overnight = "\(sleepStr) sleep\(effStr) · HRV \(hrvStr) · RHR \(rhrStr) (\(days)/7 nights toward baseline)."
            training = "Plan as scheduled (Readiness unlocks after 7 nights) — non-binding."
            vault = "Mac mini Vault synced · \(pendingCount) duplicates open."
        } else if readiness.tone == .low {
            let sleepStr = sleep.mainDurationText ?? "—"
            let effStr = sleep.efficiencyPercent.map { " (\($0)% eff)" } ?? ""
            let hrvStr = vitals.hrvSDNN.map { "\($0) ms" } ?? "—"
            let rhrStr = vitals.rhrBPM.map { "\($0) bpm" } ?? "—"
            overnight = "\(sleepStr) sleep\(effStr) · HRV \(hrvStr) (-14) · RHR \(rhrStr) (+6 vs 28d)."
            training = "Lighter option suggested — strictly non-binding; never edits active workouts."
            vault = "Mac mini Vault synced · \(pendingCount) duplicates open."
        } else {
            let sleepStr = sleep.mainDurationText ?? "—"
            let effStr = sleep.efficiencyPercent.map { " (\($0)% eff)" } ?? ""
            let hrvStr = vitals.hrvSDNN.map { "\($0) ms" } ?? "—"
            let rhrStr = vitals.rhrBPM.map { "\($0) bpm" } ?? "—"
            overnight = "\(sleepStr) sleep\(effStr) · HRV \(hrvStr) (+6) · RHR \(rhrStr) (-2 vs 28d)."
            training = offline
                ? "Full plan (cached) — strictly non-binding."
                : "Full plan (9 sets · 14,520 lb target) — strictly non-binding."
            if hasConflict {
                vault = "Offline triage conflict (iPhone: Merge vs Pixel: Keep separate) — pick one."
            } else if offline {
                vault = "Vault offline (\(offlineDurationText ?? "3h") ago) · Cached signals shown; triage actions queue locally."
            } else if pendingCount > 0 {
                vault = "\(pendingCount) possible duplicate workouts waiting in Triage · Totals flagged."
            } else {
                vault = "Mac mini Vault synced \(lastSyncedText ?? "2m ago") · 0 duplicates open."
            }
        }

        return [
            MorningBriefLine(id: "overnight", code: "01 OVERNIGHT", text: overnight),
            MorningBriefLine(id: "training", code: "02 TRAINING", text: training),
            MorningBriefLine(id: "vault", code: "03 VAULT", text: vault)
        ]
    }

    func whyBreakdown(for topic: WhyTopic) -> WhyBreakdown {
        let footer = "Computed locally (<180ms) · Not medical advice"
        switch topic {
        case .readiness:
            let scoreText = readiness.score.map(String.init) ?? "—"
            let hrvVal = vitals.hrvSDNN.map { "\($0) ms" } ?? "—"
            let hrvDetail: String
            if let hrv = vitals.hrvSDNN, let med = vitals.hrvSDNNMedian {
                let d = hrv - med
                hrvDetail = "28d med \(med) ms (\(d >= 0 ? "+\(d)" : "\(d)") ms)"
            } else {
                hrvDetail = vitals.hrvSDNNSubtitle
            }
            let rhrVal = vitals.rhrBPM.map { "\($0) bpm" } ?? "—"
            let rhrDetail: String
            if let rhr = vitals.rhrBPM, let med = vitals.rhrMedian {
                let d = rhr - med
                rhrDetail = "28d med \(med) bpm (\(d >= 0 ? "+\(d)" : "\(d)") bpm)"
            } else {
                rhrDetail = vitals.rhrSubtitle
            }
            return WhyBreakdown(
                title: "Why Readiness is \(scoreText)",
                subtitle: "Local baseline calculation · Zero cloud AI",
                rows: [
                    WhyRow(id: "hrv", title: "Overnight HRV (40%)", detail: hrvDetail, value: hrvVal),
                    WhyRow(id: "rhr", title: "Overnight RHR (30%)", detail: rhrDetail, value: rhrVal),
                    WhyRow(id: "sleep", title: "Main Sleep (30%)", detail: "Global goal \(sleepGoalFormatted)", value: sleep.mainDurationText ?? "—"),
                    WhyRow(id: "source", title: "Primary Source", detail: "SDNN only (Fitbit RMSSD separate)", value: "Apple Watch Ultra 3"),
                    WhyRow(id: "rule", title: "Partial Rule", detail: "Never computes partial readiness", value: "All 3 required")
                ],
                footer: footer
            )

        case .sleep:
            let sleepText = sleep.mainDurationText ?? "—"
            let mainDetail: String
            if let eff = sleep.efficiencyPercent, let inBed = sleep.inBedText {
                mainDetail = "\(eff)% efficiency · \(inBed) in bed"
            } else {
                mainDetail = sleep.unavailableReason ?? "No overnight stages available"
            }
            return WhyBreakdown(
                title: "Why Sleep is \(sleepText)",
                subtitle: "Overnight deduplication & global goal",
                rows: [
                    WhyRow(id: "main", title: "Main Sleep", detail: mainDetail, value: sleepText),
                    WhyRow(id: "goal", title: "Global Sleep Goal", detail: "Single editable target (6.0h–10.0h)", value: sleepGoalFormatted),
                    WhyRow(id: "overlap", title: "Overlap Handling", detail: sleep.overlapNote ?? "Ultra 3 primary · Fitbit Air collapsed", value: sleep.mainMinutes != nil ? "1 canonical night" : "—"),
                    WhyRow(id: "nap", title: "Daytime Nap", detail: "Naps never merge into overnight sleep", value: sleep.naps.first.map { "\($0.durationText) separate" } ?? "—")
                ],
                footer: footer
            )

        case .strain:
            let strainText = strain.map { String(format: "%.1f", $0) } ?? "—"
            let strengthDetail = contributors.first(where: { $0.category == .strength }).map {
                "\($0.title) · \($0.activeMinutes ?? 0)m × \($0.effort)/5 (\($0.subtitle))"
            } ?? "No lifting synced"
            let cardioDetail = contributors.first(where: { $0.category == .cardio }).map {
                "\($0.title) · \($0.activeMinutes ?? 0)m × \($0.effort)/5"
            } ?? "No cardio today"
            let stepsDetail = activity.steps.map {
                "\(Self.formatInteger($0)) steps / 1,000 (\(activity.stepsSource ?? "Watch-first Ultra 3"))"
            } ?? "No steps synced"
            let avgValue = strainAverage.map { String(format: "%.1f", $0) } ?? "—"
            let avgDetail: String
            if let total = strain, let avg = strainAverage {
                let d = total - avg
                avgDetail = String(format: "Delta %+.1f vs 7d avg", d)
            } else {
                avgDetail = baselineDays > 0 && baselineDays < 7 ? "Building 7d baseline" : "No 7d baseline yet"
            }
            return WhyBreakdown(
                title: "Why Strain is \(strainText)",
                subtitle: "Linear additive load · NOT WHOOP 0–21",
                rows: [
                    WhyRow(id: "formula", title: "Formula", detail: "(Active min × Effort / 5) + (Steps / 1,000)", value: "Linear additive"),
                    WhyRow(id: "strength", title: "Strength Load", detail: strengthDetail, value: strengthLoad.map { String(format: "+%.1f", $0) } ?? "—"),
                    WhyRow(id: "cardio", title: "Cardio Load", detail: cardioDetail, value: cardioLoad.map { String(format: "+%.1f", $0) } ?? "—"),
                    WhyRow(id: "steps", title: "Daily Steps", detail: stepsDetail, value: stepsLoad.map { String(format: "+%.1f", $0) } ?? "—"),
                    WhyRow(id: "avg", title: "7-Day Average", detail: avgDetail, value: avgValue)
                ],
                footer: footer
            )

        case .hrv:
            let hrvText = vitals.hrvSDNN.map { "\($0) ms" } ?? "—"
            let medText = vitals.hrvSDNNMedian.map { "\($0) ms" } ?? "—"
            let iqrDetail = vitals.hrvSDNNIQR.map { "IQR range \($0.lowerBound)–\($0.upperBound) ms" } ?? "Building 28d range"
            let rmssdValue = vitals.hrvRMSSD.map { "\($0) ms (separate)" } ?? "—"
            let rmssdDetail = vitals.hrvRMSSDMedian.map { "Own 28d med \($0) ms · Never mixed with SDNN" } ?? "Never mixed with SDNN"
            return WhyBreakdown(
                title: "Why HRV is \(hrvText)",
                subtitle: "Strict SDNN vs RMSSD separation",
                rows: [
                    WhyRow(id: "sdnn", title: "Today (SDNN)", detail: "Apple Watch Ultra 3 overnight samples", value: hrvText),
                    WhyRow(id: "med", title: "28-Day Median", detail: iqrDetail, value: medText),
                    WhyRow(id: "rmssd", title: "Fitbit Air (RMSSD)", detail: rmssdDetail, value: rmssdValue),
                    WhyRow(id: "weight", title: "Readiness Weight", detail: "Normalized against your 28d IQR", value: "40%")
                ],
                footer: footer
            )

        case .rhr:
            let rhrText = vitals.rhrBPM.map { "\($0) bpm" } ?? "—"
            let medText = vitals.rhrMedian.map { "\($0) bpm" } ?? "—"
            let iqrDetail = vitals.rhrIQR.map { "IQR range \($0.lowerBound)–\($0.upperBound) bpm" } ?? "Building 28d range"
            let deltaValue: String
            if let rhr = vitals.rhrBPM, let med = vitals.rhrMedian {
                let d = rhr - med
                deltaValue = "\(d >= 0 ? "+\(d)" : "\(d)") bpm"
            } else {
                deltaValue = "—"
            }
            return WhyBreakdown(
                title: "Why RHR is \(rhrText)",
                subtitle: "Overnight resting baseline",
                rows: [
                    WhyRow(id: "today", title: "Today Overnight", detail: "Apple Watch Ultra 3 sleep window", value: rhrText),
                    WhyRow(id: "med", title: "28-Day Median", detail: iqrDetail, value: medText),
                    WhyRow(id: "delta", title: "Delta", detail: "Lower overnight RHR trends positively", value: deltaValue),
                    WhyRow(id: "weight", title: "Readiness Weight", detail: "Combined with HRV & Sleep when all 3 exist", value: "30%")
                ],
                footer: footer
            )
        }
    }

    func value(for metric: Metric) -> String? {
        guard hasPermission else { return nil }
        switch metric {
        case .readiness:
            guard baselineDays >= 7 else { return nil }
            if let score = readiness.score { return String(score) }
            return readings[.readiness]
        case .sleep:
            return sleep.mainDurationText ?? readings[.sleep]
        case .strain:
            return strain.map { String(format: "%.1f", $0) } ?? readings[.strain]
        case .hrv:
            return vitals.hrvSDNN.map { "\($0) ms" } ?? readings[.hrv]
        case .restingHR:
            return vitals.rhrBPM.map { "\($0) bpm" } ?? readings[.restingHR]
        case .activity:
            return stepsFormatted.map { "\($0) steps" } ?? readings[.activity]
        }
    }

    mutating func grantPermissionPreview() {
        #if DEBUG || SWIFT_PACKAGE
        if demoState == .permission {
            let openBrief = morningBriefOpen
            let goal = sleepGoalMinutes
            self = .fixture(.normal)
            self.morningBriefOpen = openBrief
            self.sleepGoalMinutes = goal
            self.lastToast = "Read-only access granted · Readiness recalculated"
            return
        }
        #endif
        hasPermission = true
        lastToast = "Read-only access granted"
    }

    static func effortDescriptor(for effort: Int) -> String {
        switch min(10, max(1, effort)) {
        case 1: "Very light"
        case 2: "Light recovery"
        case 3: "Easy steady"
        case 4: "Controlled"
        case 5: "Moderate (default)"
        case 6: "Moderately hard"
        case 7: "Hard working"
        case 8: "Very hard"
        case 9: "Near max"
        default: "All-out max"
        }
    }

    static func formatDuration(minutes: Int) -> String {
        let hrs = minutes / 60
        let mins = minutes % 60
        if hrs == 0 { return "\(mins)m" }
        return String(format: "%dh %02dm", hrs, mins)
    }

    static func formatInteger(_ value: Int) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .decimal
        formatter.locale = Locale(identifier: "en_US")
        return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
    }

    private static func round1(_ value: Double) -> Double {
        (value * 10).rounded() / 10
    }
}

/// A group of candidate recordings. Decisions stay local to this dashboard session
/// in PR #12 while keeping the exact seam PR #25 binds to persistent Vault state.
struct UnifiedWorkout: Identifiable, Equatable, Hashable, Sendable {
    struct Recording: Identifiable, Equatable, Hashable, Sendable {
        let id: String
        let source: String
        let summary: String
        let richness: Int
        let windowText: String
        let durationText: String
        let plainCapabilities: String
        let scoreBreakdown: String

        init(
            id: String,
            source: String,
            summary: String,
            richness: Int,
            windowText: String = "",
            durationText: String = "",
            plainCapabilities: String = "",
            scoreBreakdown: String = ""
        ) {
            self.id = id
            self.source = source
            self.summary = summary
            self.richness = richness
            self.windowText = windowText
            self.durationText = durationText
            self.plainCapabilities = plainCapabilities
            self.scoreBreakdown = scoreBreakdown
        }
    }

    enum Choice: Equatable, Hashable, Sendable {
        case separate
        case merged(primary: Recording.ID)
    }

    struct Conflict: Equatable, Hashable, Sendable {
        let local: Choice
        let remote: Choice
        let localDevice: String
        let localTime: String
        let remoteDevice: String
        let remoteTime: String

        init(
            local: Choice,
            remote: Choice,
            localDevice: String = "iPhone",
            localTime: String = "08:14 local",
            remoteDevice: String = "Pixel",
            remoteTime: String = "08:19 local"
        ) {
            self.local = local
            self.remote = remote
            self.localDevice = localDevice
            self.localTime = localTime
            self.remoteDevice = remoteDevice
            self.remoteTime = remoteTime
        }
    }

    enum Decision: Equatable, Hashable, Sendable {
        case pending
        case separate
        case merged(primary: Recording.ID)
        case conflict(Conflict)
    }

    struct FieldAttribution: Identifiable, Equatable, Hashable, Sendable {
        let id: String
        let field: String
        let value: String
        let sourceOrReason: String
    }

    let id: String
    let title: String
    let category: HealthDashboard.WorkoutCategory
    let subtitle: String
    let recordings: [Recording]
    let plainSourceReason: String
    let richnessDisclosure: String
    let fieldAttributions: [FieldAttribution]
    let triageReason: String?
    let isAutoMerged: Bool
    private(set) var manualPrimaryOverride: Bool
    private(set) var decision: Decision
    private var history: [Decision] = []

    init(
        id: String,
        title: String,
        recordings: [Recording],
        category: HealthDashboard.WorkoutCategory = .strength,
        subtitle: String = "",
        plainSourceReason: String = "",
        richnessDisclosure: String = "",
        fieldAttributions: [FieldAttribution] = [],
        triageReason: String? = nil,
        isAutoMerged: Bool = false,
        manualPrimaryOverride: Bool = false,
        decision: Decision = .pending
    ) {
        self.id = id
        self.title = title
        self.recordings = recordings
        self.category = category
        self.subtitle = subtitle
        self.plainSourceReason = plainSourceReason
        self.richnessDisclosure = richnessDisclosure
        self.fieldAttributions = fieldAttributions
        self.triageReason = triageReason
        self.isAutoMerged = isAutoMerged
        self.manualPrimaryOverride = manualPrimaryOverride
        self.decision = decision
    }

    var canUndo: Bool { !history.isEmpty }
    var isPending: Bool { decision == .pending }

    var isConflict: Bool {
        if case .conflict = decision { return true }
        return false
    }

    var conflictDetail: Conflict? {
        if case .conflict(let conflict) = decision { return conflict }
        return nil
    }

    var primaryRecording: Recording? {
        switch decision {
        case .merged(let id):
            return recordings.first(where: { $0.id == id }) ?? recordings.first
        case .pending, .separate, .conflict:
            return recordings.first
        }
    }

    var primarySourceName: String {
        primaryRecording?.source ?? "Unknown source"
    }

    mutating func merge(primary: Recording.ID? = nil) {
        guard decision == .pending || decision == .separate, recordings.count > 1 else { return }
        let chosen: Recording.ID?
        if let primary, recordings.contains(where: { $0.id == primary }) {
            chosen = primary
        } else {
            chosen = recordings.max(by: { $0.richness < $1.richness })?.id
        }
        guard let chosen else { return }
        change(to: .merged(primary: chosen))
    }

    mutating func keepSeparate() {
        guard decision == .pending else { return }
        change(to: .separate)
    }

    mutating func split() {
        guard case .merged = decision else { return }
        change(to: .separate)
    }

    mutating func pickPrimary(_ id: Recording.ID) {
        guard case .merged = decision, recordings.contains(where: { $0.id == id }) else { return }
        change(to: .merged(primary: id))
        manualPrimaryOverride = true
    }

    mutating func resolveConflict(useLocal: Bool) {
        guard case .conflict(let conflict) = decision else { return }
        let chosen = useLocal ? conflict.local : conflict.remote
        switch chosen {
        case .separate:
            change(to: .separate)
        case .merged(let primary):
            change(to: .merged(primary: primary))
        }
    }

    mutating func undo() {
        if let previous = history.popLast() {
            decision = previous
            if case .pending = previous { manualPrimaryOverride = false }
        }
    }

    private mutating func change(to next: Decision) {
        guard next != decision else { return }
        history.append(decision)
        decision = next
    }
}

#if DEBUG || SWIFT_PACKAGE
extension HealthDashboard {
    static func fixture(_ state: HealthDemoState) -> HealthDashboard {
        switch state {
        case .empty:
            return HealthDashboard(
                hasPermission: true,
                offline: false,
                baselineDays: 0,
                sleep: SleepSnapshot(unavailableReason: "No nights synced yet"),
                vitals: VitalsSnapshot(
                    hrvSDNNSubtitle: "Connect Vault",
                    hrvRMSSDSubtitle: "Connect Vault",
                    rhrSubtitle: "Connect Vault"
                ),
                dateHeaderText: "WED · DEC 30",
                demoState: .empty
            )

        case .building:
            return HealthDashboard(
                hasPermission: true,
                offline: false,
                baselineDays: 5,
                workouts: [Self.pushWorkoutFixture(durationMinutes: 48)],
                baseReadinessScore: nil,
                sleep: Self.buildingSleepFixture(),
                contributors: [
                    StrainContributor(
                        id: "push",
                        workoutID: "workout-push",
                        title: "Push A",
                        category: .strength,
                        subtitle: "9 sets · 14,520 lb",
                        activeMinutes: 48,
                        minutesSource: "Apple Watch Ultra 3"
                    )
                ],
                activity: ActivitySnapshot(
                    steps: 8140,
                    stepsSource: "Watch-first · Ultra 3",
                    distanceText: "6.1 km",
                    activeEnergyText: "540",
                    strainAverage7d: nil
                ),
                vitals: VitalsSnapshot(
                    hrvSDNN: 61,
                    hrvSDNNMedian: nil,
                    hrvSDNNIQR: nil,
                    hrvSDNNSubtitle: "SDNN · Ultra 3 · Building 28d",
                    hrvRMSSD: 68,
                    hrvRMSSDMedian: nil,
                    hrvRMSSDIQR: nil,
                    hrvRMSSDSubtitle: "RMSSD · Fitbit Air · Building 28d",
                    rhrBPM: 52,
                    rhrMedian: nil,
                    rhrIQR: nil,
                    rhrSubtitle: "Overnight · Ultra 3 · Building 28d"
                ),
                lastSyncedText: "2m ago",
                autoMergedCount: 1,
                dateHeaderText: "WED · DEC 30",
                demoState: .building
            )

        case .permission:
            return HealthDashboard(
                hasPermission: false,
                offline: false,
                baselineDays: 28,
                workouts: [
                    Self.pushWorkoutFixture(durationMinutes: 52),
                    Self.hiitWorkoutFixture()
                ],
                baseReadinessScore: nil,
                readinessUnavailableReason: "Sleep & HRV read permission off (no partial score)",
                sleep: SleepSnapshot(unavailableReason: "Read permission off (Apple Health)"),
                contributors: [
                    StrainContributor(
                        id: "push",
                        workoutID: "workout-push",
                        title: "Push A",
                        category: .strength,
                        subtitle: "9 sets · 14,520 lb",
                        activeMinutes: 52,
                        minutesSource: "Apple Watch Ultra 3"
                    ),
                    StrainContributor(
                        id: "hiit",
                        workoutID: "workout-hiit",
                        title: "30 min HIIT Ride",
                        category: .cardio,
                        subtitle: "14.2 km",
                        activeMinutes: 30,
                        minutesSource: "Peloton"
                    )
                ],
                activity: ActivitySnapshot(
                    steps: 9420,
                    stepsSource: "Watch-first · Ultra 3",
                    distanceText: "7.2 km",
                    activeEnergyText: "680",
                    strainAverage7d: 84.0
                ),
                vitals: VitalsSnapshot(
                    hrvSDNN: nil,
                    hrvSDNNMedian: 58,
                    hrvSDNNIQR: 52...64,
                    hrvSDNNSubtitle: "Read permission off",
                    hrvRMSSD: nil,
                    hrvRMSSDMedian: 66,
                    hrvRMSSDIQR: 60...72,
                    hrvRMSSDSubtitle: "Read permission off",
                    rhrBPM: 52,
                    rhrMedian: 53,
                    rhrIQR: 51...55,
                    rhrSubtitle: "-1 vs 28d med 53 · Ultra 3"
                ),
                lastSyncedText: "2m ago",
                autoMergedCount: 2,
                dateHeaderText: "WED · DEC 30",
                demoState: .permission
            )

        case .low:
            return HealthDashboard(
                hasPermission: true,
                offline: false,
                baselineDays: 28,
                workouts: [Self.pushWorkoutFixture(durationMinutes: 36)],
                baseReadinessScore: 41,
                readinessMedian28d: 76,
                readinessIQRLow: 68,
                readinessIQRHigh: 84,
                sleep: Self.lowSleepFixture(),
                contributors: [
                    StrainContributor(
                        id: "push",
                        workoutID: "workout-push",
                        title: "Push A",
                        category: .strength,
                        subtitle: "9 sets · 14,520 lb",
                        activeMinutes: 36,
                        minutesSource: "Apple Watch Ultra 3"
                    )
                ],
                activity: ActivitySnapshot(
                    steps: 5480,
                    stepsSource: "Watch-first · Ultra 3",
                    distanceText: "4.1 km",
                    activeEnergyText: "390",
                    strainAverage7d: 84.0
                ),
                vitals: VitalsSnapshot(
                    hrvSDNN: 44,
                    hrvSDNNMedian: 58,
                    hrvSDNNIQR: 52...64,
                    hrvSDNNSubtitle: "-14 vs 28d med 58 · SDNN",
                    hrvRMSSD: 52,
                    hrvRMSSDMedian: 66,
                    hrvRMSSDIQR: 60...72,
                    hrvRMSSDSubtitle: "-14 vs 28d med 66 · RMSSD",
                    rhrBPM: 59,
                    rhrMedian: 53,
                    rhrIQR: 51...55,
                    rhrSubtitle: "+6 vs 28d med 53 · Ultra 3"
                ),
                lastSyncedText: "2m ago",
                autoMergedCount: 1,
                dateHeaderText: "WED · DEC 30",
                demoState: .low
            )

        case .normal, .triage, .offline, .conflict:
            var workouts = [
                Self.pushWorkoutFixture(durationMinutes: 52),
                Self.hiitWorkoutFixture()
            ]
            if state == .triage {
                workouts.append(contentsOf: Self.triagePendingFixtures())
            } else if state == .conflict {
                workouts.append(Self.conflictWorkoutFixture())
            }

            return HealthDashboard(
                hasPermission: true,
                offline: state == .offline,
                offlineDurationText: state == .offline ? "3h" : nil,
                baselineDays: 28,
                workouts: workouts,
                baseReadinessScore: 82,
                readinessMedian28d: 76,
                readinessIQRLow: 68,
                readinessIQRHigh: 84,
                sleep: Self.normalSleepFixture(),
                contributors: [
                    StrainContributor(
                        id: "push",
                        workoutID: "workout-push",
                        title: "Push A",
                        category: .strength,
                        subtitle: "9 sets · 14,520 lb",
                        activeMinutes: 52,
                        minutesSource: "Apple Watch Ultra 3"
                    ),
                    StrainContributor(
                        id: "hiit",
                        workoutID: "workout-hiit",
                        title: "30 min HIIT Ride",
                        category: .cardio,
                        subtitle: "14.2 km",
                        activeMinutes: 30,
                        minutesSource: "Peloton"
                    )
                ],
                activity: ActivitySnapshot(
                    steps: 9420,
                    stepsSource: "Watch-first · Ultra 3",
                    distanceText: "7.2 km",
                    activeEnergyText: "680",
                    strainAverage7d: 84.0
                ),
                vitals: VitalsSnapshot(
                    hrvSDNN: 64,
                    hrvSDNNMedian: 58,
                    hrvSDNNIQR: 52...64,
                    hrvSDNNSubtitle: "+6 vs 28d med 58 · SDNN",
                    hrvRMSSD: 71,
                    hrvRMSSDMedian: 66,
                    hrvRMSSDIQR: 60...72,
                    hrvRMSSDSubtitle: "+5 vs 28d med 66 · RMSSD",
                    rhrBPM: 51,
                    rhrMedian: 53,
                    rhrIQR: 51...55,
                    rhrSubtitle: "-2 vs 28d med 53 · Ultra 3"
                ),
                lastSyncedText: state == .offline ? "3h ago" : "2m ago",
                autoMergedCount: 2,
                dateHeaderText: "WED · DEC 30",
                demoState: state
            )
        }
    }

    private static let sevenDaySleepHistory: [DayHours] = [
        DayHours(id: "wed", label: "Wed", hours: 7.4),
        DayHours(id: "thu", label: "Thu", hours: 7.8),
        DayHours(id: "fri", label: "Fri", hours: 6.9),
        DayHours(id: "sat", label: "Sat", hours: 8.2),
        DayHours(id: "sun", label: "Sun", hours: 8.0),
        DayHours(id: "mon", label: "Mon", hours: 7.5),
        DayHours(id: "tue", label: "Tue", hours: 7.7)
    ]

    private static func normalSleepFixture() -> SleepSnapshot {
        SleepSnapshot(
            mainMinutes: 462,
            mainDurationText: "7h 42m",
            efficiencyPercent: 92,
            inBedText: "8h 22m",
            stages: SleepStages(deepMinutes: 92, coreMinutes: 245, remMinutes: 102, awakeMinutes: 23),
            primarySource: "Apple Watch Ultra 3",
            overlapNote: "Overlapping night sleep from Fitbit Air (23:18–07:04) is collapsed into this single entry so sleep is never double-counted. The raw Fitbit record stays intact in Vault.",
            naps: [
                NapEntry(
                    id: "nap-1",
                    title: "Afternoon Nap",
                    durationText: "28m",
                    windowText: "14:12–14:40",
                    source: "Apple Watch Ultra 3"
                )
            ],
            sevenDayHours: sevenDaySleepHistory
        )
    }

    private static func lowSleepFixture() -> SleepSnapshot {
        SleepSnapshot(
            mainMinutes: 318,
            mainDurationText: "5h 18m",
            efficiencyPercent: 81,
            inBedText: "6h 32m",
            stages: SleepStages(deepMinutes: 41, coreMinutes: 184, remMinutes: 54, awakeMinutes: 39),
            primarySource: "Apple Watch Ultra 3",
            overlapNote: "Overlapping night sleep from Fitbit Air is collapsed into this single entry. The raw Fitbit record stays intact in Vault.",
            naps: [],
            sevenDayHours: [
                DayHours(id: "wed", label: "Wed", hours: 7.4),
                DayHours(id: "thu", label: "Thu", hours: 7.8),
                DayHours(id: "fri", label: "Fri", hours: 6.9),
                DayHours(id: "sat", label: "Sat", hours: 8.2),
                DayHours(id: "sun", label: "Sun", hours: 8.0),
                DayHours(id: "mon", label: "Mon", hours: 6.4),
                DayHours(id: "tue", label: "Tue", hours: 5.3)
            ]
        )
    }

    private static func buildingSleepFixture() -> SleepSnapshot {
        SleepSnapshot(
            mainMinutes: 450,
            mainDurationText: "7h 30m",
            efficiencyPercent: 90,
            inBedText: "8h 18m",
            stages: SleepStages(deepMinutes: 81, coreMinutes: 248, remMinutes: 95, awakeMinutes: 26),
            primarySource: "Apple Watch Ultra 3",
            overlapNote: "Overlapping night sleep from Fitbit Air is collapsed into Entry 1 while the 28m Afternoon Nap stays separate.",
            naps: [
                NapEntry(
                    id: "nap-1",
                    title: "Afternoon Nap",
                    durationText: "28m",
                    windowText: "14:12–14:40",
                    source: "Apple Watch Ultra 3"
                )
            ],
            sevenDayHours: Array(sevenDaySleepHistory.suffix(5))
        )
    }

    private static func pushWorkoutFixture(durationMinutes: Int) -> UnifiedWorkout {
        UnifiedWorkout(
            id: "workout-push",
            title: "Push A",
            recordings: [
                .init(
                    id: "ultra3",
                    source: "Apple Watch Ultra 3",
                    summary: "06:15–07:07 · \(durationMinutes)m",
                    richness: 5,
                    windowText: "06:15–07:07",
                    durationText: "\(durationMinutes)m",
                    plainCapabilities: "Heart rate, active energy, and pause timestamps",
                    scoreBreakdown: "HR +3, Energy +1, Pauses +1 (5 pts); Watch tie-breaker"
                ),
                .init(
                    id: "hearthfit",
                    source: "Hearth Fit",
                    summary: "06:15–07:07 · 9 sets · 14,520 lb",
                    richness: 5,
                    windowText: "06:15–07:07",
                    durationText: "\(durationMinutes)m",
                    plainCapabilities: "Completed lifting sets, reps, and weights stay attached",
                    scoreBreakdown: "Completed sets +5 (5 pts)"
                )
            ],
            category: .strength,
            subtitle: "\(durationMinutes)m · 9 sets · 14,520 lb",
            plainSourceReason: "Has heart rate, energy and pauses; your completed sets stay attached.",
            richnessDisclosure: "Apple Watch Ultra 3: HR +3, Energy +1, Pauses +1 (5 pts; watch tie-breaker). Hearth Fit: Completed sets +5 (5 pts) attached as strength overlay.",
            fieldAttributions: [
                .init(id: "duration", field: "Active duration", value: "\(durationMinutes)m", sourceOrReason: "Apple Watch Ultra 3"),
                .init(id: "sets", field: "Completed sets", value: "9 sets · 14,520 lb", sourceOrReason: "Hearth Fit"),
                .init(id: "hr", field: "Avg heart rate", value: "134 bpm", sourceOrReason: "Apple Watch Ultra 3"),
                .init(id: "energy", field: "Active energy", value: "362 kcal", sourceOrReason: "Apple Watch Ultra 3"),
                .init(id: "distance", field: "Distance", value: "—", sourceOrReason: "Indoor strength · Not recorded")
            ],
            isAutoMerged: true,
            decision: .merged(primary: "ultra3")
        )
    }

    private static func hiitWorkoutFixture() -> UnifiedWorkout {
        UnifiedWorkout(
            id: "workout-hiit",
            title: "30 min HIIT Ride",
            recordings: [
                .init(
                    id: "peloton",
                    source: "Peloton",
                    summary: "07:12–07:42 · 30m · 14.2 km",
                    richness: 6,
                    windowText: "07:12–07:42",
                    durationText: "30m",
                    plainCapabilities: "Heart rate, cadence, distance, and energy",
                    scoreBreakdown: "HR +3, Distance +2, Energy +1 (6 pts)"
                ),
                .init(
                    id: "pixel-hc",
                    source: "Pixel / Health Connect",
                    summary: "07:13–07:42 · 29m",
                    richness: 2,
                    windowText: "07:13–07:42",
                    durationText: "29m",
                    plainCapabilities: "Duration and active energy",
                    scoreBreakdown: "Energy +1, Duration +1 (2 pts)"
                )
            ],
            category: .cardio,
            subtitle: "30m · 14.2 km",
            plainSourceReason: "Has heart rate, distance, cadence and energy; duplicate Pixel entry collapsed cleanly.",
            richnessDisclosure: "Peloton: HR +3, Distance +2, Energy +1 (6 pts). Pixel / Health Connect: Energy +1, Duration +1 (2 pts).",
            fieldAttributions: [
                .init(id: "duration", field: "Active duration", value: "30m", sourceOrReason: "Peloton"),
                .init(id: "distance", field: "Distance", value: "14.2 km", sourceOrReason: "Peloton"),
                .init(id: "hr", field: "Avg heart rate", value: "156 bpm", sourceOrReason: "Peloton"),
                .init(id: "energy", field: "Active energy", value: "318 kcal", sourceOrReason: "Peloton"),
                .init(id: "sets", field: "Completed sets", value: "—", sourceOrReason: "Cardio ride · Not applicable")
            ],
            isAutoMerged: true,
            decision: .merged(primary: "peloton")
        )
    }

    private static func triagePendingFixtures() -> [UnifiedWorkout] {
        [
            UnifiedWorkout(
                id: "triage-1",
                title: "Indoor Cycling",
                recordings: [
                    .init(
                        id: "t1-peloton",
                        source: "Peloton",
                        summary: "07:12–07:42 · 30m",
                        richness: 6,
                        windowText: "07:12–07:42",
                        durationText: "30m",
                        plainCapabilities: "Has heart rate, distance and energy",
                        scoreBreakdown: "HR +3, Distance +2, Energy +1 (6 pts)"
                    ),
                    .init(
                        id: "t1-ultra3",
                        source: "Apple Watch Ultra 3",
                        summary: "07:30–07:58 · 28m",
                        richness: 4,
                        windowText: "07:30–07:58",
                        durationText: "28m",
                        plainCapabilities: "Has heart rate and energy",
                        scoreBreakdown: "HR +3, Energy +1 (4 pts)"
                    )
                ],
                category: .cardio,
                subtitle: "30m vs 28m · Possible duplicate",
                plainSourceReason: "Peloton includes heart rate, distance and energy.",
                richnessDisclosure: "Peloton: HR +3, Distance +2, Energy +1 (6 pts) · Apple Watch Ultra 3: HR +3, Energy +1 (4 pts).",
                triageReason: "Start times differ by 18m (outside 15m auto-merge window) with 53% overlap.",
                decision: .pending
            ),
            UnifiedWorkout(
                id: "triage-2",
                title: "Core & Strength",
                recordings: [
                    .init(
                        id: "t2-hearthfit",
                        source: "Hearth Fit",
                        summary: "17:05–17:50 · 45m",
                        richness: 5,
                        windowText: "17:05–17:50",
                        durationText: "45m",
                        plainCapabilities: "Has completed sets and lifting volume",
                        scoreBreakdown: "Completed sets +5 (5 pts)"
                    ),
                    .init(
                        id: "t2-pixel",
                        source: "Pixel / Health Connect",
                        summary: "17:10–17:48 · 38m",
                        richness: 2,
                        windowText: "17:10–17:48",
                        durationText: "38m",
                        plainCapabilities: "Has duration and active energy",
                        scoreBreakdown: "Active energy +1, Core tag +1 (2 pts)"
                    )
                ],
                category: .strength,
                subtitle: "45m vs 38m · Possible duplicate",
                plainSourceReason: "Hearth Fit includes completed sets and lifting volume.",
                richnessDisclosure: "Hearth Fit: Completed sets +5 (5 pts) · Pixel / Health Connect: Active energy +1, Core tag +1 (2 pts).",
                triageReason: "Strength and Core activity types require your review before merging.",
                decision: .pending
            )
        ]
    }

    private static func conflictWorkoutFixture() -> UnifiedWorkout {
        UnifiedWorkout(
            id: "conflict-1",
            title: "Indoor Cycling",
            recordings: [
                .init(
                    id: "c1-peloton",
                    source: "Peloton",
                    summary: "07:12–07:42 · 30m",
                    richness: 6,
                    windowText: "07:12–07:42",
                    durationText: "30m",
                    plainCapabilities: "Has heart rate, distance and energy",
                    scoreBreakdown: "HR +3, Distance +2, Energy +1 (6 pts)"
                ),
                .init(
                    id: "c1-ultra3",
                    source: "Apple Watch Ultra 3",
                    summary: "07:30–07:58 · 28m",
                    richness: 4,
                    windowText: "07:30–07:58",
                    durationText: "28m",
                    plainCapabilities: "Has heart rate and energy",
                    scoreBreakdown: "HR +3, Energy +1 (4 pts)"
                )
            ],
            category: .cardio,
            subtitle: "Peloton (07:12–07:42) vs Apple Watch Ultra 3 (07:30–07:58)",
            plainSourceReason: "Two devices resolved this pair offline before syncing.",
            richnessDisclosure: "Peloton: HR +3, Distance +2, Energy +1 (6 pts) · Apple Watch Ultra 3: HR +3, Energy +1 (4 pts).",
            triageReason: "Two devices resolved this pair offline before syncing. Newest never wins silently — both decisions stay preserved until you choose one.",
            decision: .conflict(
                .init(
                    local: .merged(primary: "c1-peloton"),
                    remote: .separate,
                    localDevice: "iPhone",
                    localTime: "08:14 local",
                    remoteDevice: "Pixel",
                    remoteTime: "08:19 local"
                )
            )
        )
    }
}
#endif
