import Foundation

/// Timing belongs to the sync, independent of which screen is visible.
struct SyncOutage: Equatable {
    enum Cause { case relay, vault }
    let since: Date
    var cause: Cause
    var retries = 1

    mutating func retry(_ cause: Cause) {
        self.cause = cause
        retries += 1
    }

    func visible(at date: Date) -> Bool { date.timeIntervalSince(since) >= 900 }
}

struct SyncStatus: Equatable {
    enum Tone { case neutral, success, caution }
    var title: String
    var detail: String? = nil
    var icon: String
    var tone: Tone = .neutral
    var chip: String? = nil
    var percent: Int? = nil

    static let ready = Self(title: SyncCopy.upToDate, icon: "checkmark.circle", tone: .success)
    static let waiting = Self(title: SyncCopy.waiting, detail: SyncCopy.waitingDetail,
                              icon: "clock", chip: SyncCopy.waiting)
    static let paused = Self(title: SyncCopy.background, detail: SyncCopy.backgroundDetail,
                             icon: "pause.circle", chip: SyncCopy.background)

    static func unavailable(_ cause: SyncOutage.Cause) -> Self {
        let vault = cause == .vault
        let title = vault ? SyncCopy.vault : SyncCopy.relay
        return Self(title: title, detail: vault ? SyncCopy.vaultDetail : SyncCopy.relayDetail,
                    icon: vault ? "laptopcomputer" : "wifi.slash", tone: .caution, chip: title)
    }

    static func idle(last: Date?, queued: Bool, now: Date) -> Self {
        if queued { return .waiting }
        guard let last else { return Self(title: SyncCopy.preparing, icon: "arrow.triangle.2.circlepath") }
        let minutes = Int(now.timeIntervalSince(last) / 60)
        guard minutes >= 15 else { return .ready }
        let age = minutes < 60 ? SyncCopy.minutes(value: String(minutes))
            : minutes < 1440 ? SyncCopy.hours(value: String(minutes / 60))
            : SyncCopy.days(value: String(minutes / 1440))
        let title = SyncCopy.lastSynced(age: age)
        return Self(title: title, icon: "clock", chip: title)
    }

    static func count(_ value: Int) -> String {
        value.formatted(.number.locale(Locale(identifier: "en_US")))
    }
}

struct SyncRun {
    let started: Date
    var manual: Bool
    var windows = 0
    var total = 0
    var indexing = false
    var eta: Int?
    private(set) var records = 0
    private(set) var accepted = 0
    private var receipts: [(date: Date, count: Int)] = []

    init(started: Date, manual: Bool = false) {
        self.started = started
        self.manual = manual
    }

    mutating func acknowledge(_ count: Int, accepted new: Int, at date: Date) {
        records += count
        accepted += new
        receipts.removeAll { date.timeIntervalSince($0.date) >= 10 }
        receipts.append((date, count))
    }

    func rate(at date: Date) -> String {
        let seconds = min(10, date.timeIntervalSince(started))
        guard seconds >= 5 else { return SyncCopy.missing }
        let count = receipts.reduce(0) { sum, receipt in
            date.timeIntervalSince(receipt.date) < 10 ? sum + receipt.count : sum
        }
        return String(Int((Double(count) / seconds).rounded()))
    }

    static func etaLabel(_ seconds: Int) -> String {
        if seconds < 90 { return SyncCopy.minutes(value: "1") }
        if seconds <= 5400 { return SyncCopy.minutes(value: String((seconds + 59) / 60)) }
        return SyncCopy.hours(value: String((seconds + 3599) / 3600))
    }

    func status(at date: Date, retrying: Bool = false) -> SyncStatus {
        let percent = total > 0 ? min(100, windows * 100 / total) : 0
        let number = SyncStatus.count(records)
        let rate = rate(at: date)
        let line: String
        if indexing && percent >= 99 && !retrying {
            line = SyncCopy.finishing
        } else if let eta {
            line = SyncCopy.progress(records: number, windows: String(percent), rate: rate, eta: Self.etaLabel(eta))
        } else {
            line = SyncCopy.estimating(records: number, windows: String(percent), rate: rate)
        }
        let preparing = windows == 0 && records == 0
        let title = manual ? SyncCopy.refreshing(line: line) : preparing ? SyncCopy.preparing : SyncCopy.syncingTitle
        return SyncStatus(title: title, detail: manual || preparing ? nil : line,
                          icon: "arrow.triangle.2.circlepath",
                          chip: date.timeIntervalSince(started) >= 3 ? SyncCopy.syncing : nil,
                          percent: percent)
    }

    var result: SyncStatus {
        SyncStatus(title: accepted == 0 ? SyncCopy.refreshedEmpty : SyncCopy.refreshed(count: SyncStatus.count(accepted)),
                   icon: "checkmark.circle", tone: .success)
    }
}

extension HealthV5Snapshot {
    var reviewWorkouts: [HealthV5CanonicalWorkout] {
        canonicalWorkouts.filter { workout in
            guard workout.recordings.count >= 2 else { return false }
            if let conflict = workout.conflict { return !conflict.isResolved }
            return workout.decision == .pending
        }
    }

    var reviewConflicts: [VaultConflict] {
        vaultSyncConflicts.filter { $0.mergeChoice != nil && $0.status == "open" }
    }

    var reviewCount: Int {
        reviewWorkouts.count + reviewConflicts.filter { !savedChoices.contains($0.id) }.count
    }
}

extension VaultConflict {
    // The vault may have accepted either side first. Never infer the verb from ordering.
    var mergeChoice: VaultChoice? {
        guard entityType == "triage_decision" else { return nil }
        switch (acceptedValue, incomingValue) {
        case ("pair", "keep_separate"): return .keepAccepted
        case ("keep_separate", "pair"): return .applyIncoming
        default: return nil
        }
    }
}
