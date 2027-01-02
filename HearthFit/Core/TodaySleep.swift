import Foundation

/// Only main sessions enter this projection. History keeps its own selection and naps.
/// See vault/contracts/today-last-night.json. Compare instants for age, local dates for rollover.
struct TodaySleep {
    static let missing = "No sleep recorded last night"
    let night: SleepNight
    let wake: Int
    func bedtime(goal: Int) -> Int { (wake - goal + 1440) % 1440 }

    static func select(_ mains: [SleepNight], now: Date, calendar: Calendar) -> Self? {
        let end = now.healthMilliseconds
        let start = max(calendar.startOfDay(for: now).healthMilliseconds, end - 36 * 3_600_000)
        let eligible = mains.filter {
            let s = $0.session
            return s.startMs < s.endMs && s.asleepDurationMs > 0 && (start...end).contains(s.endMs)
        }
        guard let night = eligible.min(by: preferred) else { return nil }
        let date = Date(timeIntervalSince1970: Double(night.session.endMs) / 1000)
        return Self(night: night, wake: calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date))
    }

    // Prefer recorded stages, more sleep, then a watch. Make ties independent of input order.
    static func preferred(_ a: SleepNight, _ b: SleepNight) -> Bool {
        if a.detailed != b.detailed { return a.detailed }
        let x = a.session, y = b.session
        if x.asleepDurationMs != y.asleepDurationMs { return x.asleepDurationMs > y.asleepDurationMs }
        let watch = ["Apple Watch", "Android watch", "Pixel Watch"]
        if watch.contains(a.source) != watch.contains(b.source) { return watch.contains(a.source) }
        return (x.startMs, x.endMs, a.source) < (y.startMs, y.endMs, b.source)
    }

    static func clock(_ minutes: Int) -> String {
        String(format: "%d:%02d %@", (minutes / 60 + 11) % 12 + 1, minutes % 60, minutes < 720 ? "AM" : "PM")
    }
}

struct TodayHealth {
    let sleep: TodaySleep?
    let snapshot: HealthV5Snapshot
    let recovery: Int?
    let steps: Int?

    var band: HealthV5ReadinessBand {
        HealthV5ReadinessBand.from(vaultScore: recovery, recordedNights: snapshot.readiness.recordedNights,
                                   connection: snapshot.connection)
    }

    func headline(dayPlanOverride: DayPlanKind?) -> String {
        HealthV5Verdict.headline(band: band, isScheduledDayOff: snapshot.isEffectiveRestDay(dayPlanOverride: dayPlanOverride))
    }

    var whyLabel: String? { recovery.map { "Why \($0)?" } ?? snapshot.readinessWhyButtonLabel }
}

extension HealthV5Store {
    func todayHealth(at date: Date) -> TodayHealth {
        let day = calendar.startOfDay(for: date)
        let repository = trendsRepository as? VaultBackedHealthV5TrendsRepository
        let daily = try? repository?.dailyReadings(from: day, through: day)[day]
        let sleep = TodaySleep.select(sleepHistory.days.compactMap(\.night), now: date, calendar: calendar)
        var current = snapshot
        let goal = current.bedtime.sleepGoal
        current.wakeTimeText = sleep.map { TodaySleep.clock($0.wake) }
        current.bedtime = HealthV5BedtimeSummary(
            targetTimeText: sleep.map { TodaySleep.clock($0.bedtime(goal: goal.minutes)) },
            wakeTimeText: current.wakeTimeText, sleepGoal: goal,
            unavailableReason: sleep == nil ? TodaySleep.missing : nil)
        // Snapshot sessions contain only clock minutes, never proof of a completed night.
        current.sleepSessions = []
        if sleep == nil || readinessDay != currentDayKey(at: date) {
            current.readiness = HealthV5ReadinessInput(recordedNights: snapshot.readiness.recordedNights,
                missingReasons: sleep == nil && snapshot.connection != .notLinked ? [.sleep] : [],
                reasonSummary: sleep == nil ? TodaySleep.missing : nil)
        }
        return TodayHealth(sleep: sleep, snapshot: current,
            recovery: sleep == nil ? nil : daily?.readiness ?? current.readiness.effectiveScore,
            steps: daily?.steps ?? current.activityLoad.steps)
    }
}
