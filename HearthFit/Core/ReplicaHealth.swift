import Foundation

extension ReplicaDay {
    var summary: VaultTrendsDayRecord {
        let hrv: [VaultTrendsHRVRecord]
        if let hrvMilliMs, let method = hrvMethod {
            hrv = [.init(deviceId: method, method: method, valueMs: Double(hrvMilliMs) / 1000,
                         sourceLabel: sleep.map { ReplicaSources.label($0.ecosystem) } ?? "Vault")]
        } else { hrv = [] }
        return VaultTrendsDayRecord(date: date, readiness: readiness, sleepMinutes: sleep.map { Int(($0.asleepMs + 30000) / 60000) },
            strain: strainMilli.map { Double($0) / 1000 }, hrv: hrv, restingBpm: rhrMilliBpm.map { Double($0) / 1000 },
            steps: steps, distanceKm: distanceMm.map { Double($0) / 1_000_000 },
            activeKcal: activeEnergyMkcal.map { Double($0) / 1000 })
    }

    func sleepDetail(zone: String) -> CanonicalSleepDayDetail {
        let main = sleep.map { night in
            CanonicalSleepSessionDetail(date: date, startMs: night.startMs, endMs: night.endMs,
                asleepDurationMs: night.asleepMs, inBedDurationMs: night.endMs - night.startMs,
                stages: night.stages.map { .init(startMs: $0.startMs, endMs: $0.endMs, stage: $0.stage) },
                startZoneOffsetSec: nil, endZoneOffsetSec: nil, tzName: zone, startOffsetSupplied: false,
                endOffsetSupplied: false, report: nil)
        }
        return .init(date: date, mainSleep: main, naps: [], headline: nil)
    }
}

extension ReplicaProjection {
    func history() -> VaultHistory {
        let workouts = Dictionary(grouping: records.filter { $0.kind == .workout }, by: { $0.date })
        let days = rows(.health).reversed().compactMap { record -> HistoryDay? in
            guard let day = record.day,
                  let date = VaultTrendsDateFormat.parseDay(day.date, calendar: calendar) else { return nil }
            let entries = (workouts[day.date] ?? []).compactMap { row -> HistoryWorkout? in
                guard let item = row.workout else { return nil }
                return HistoryWorkout(id: row.id, title: item.title, subtype: item.subtype, startMs: item.startMs,
                                      durationMs: item.activeMs, primarySourceLabel: item.sourceLabel)
            }
            return HistoryDay(date: date, summary: day.summary, mainSleep: day.sleep.map {
                HistorySleep(startMs: $0.startMs, endMs: $0.endMs, asleepDurationMs: $0.asleepMs)
            }, naps: [], workouts: entries.sorted { $0.startMs > $1.startMs })
        }
        return VaultHistory(revision: revision, through: today.date, timeZone: zone, days: days)
    }
}

extension HealthV5Store {
    func clearReplica() {
        usesCanonicalReplica = false
        replicaProjection = nil
        snapshot.readiness = .init()
        snapshot.sleepSessions = []
        snapshot.sleepUnavailableReason = nil
        snapshot.hrvSeries = []
        snapshot.rhr = .init()
        snapshot.activityLoad = .empty
        snapshot.canonicalWorkouts = []
        snapshot.recordedSources = []
        clearVaultTrendsForUnpair()
    }

    func applyReplica(_ projection: ReplicaProjection, offline: Bool) {
        usesCanonicalReplica = true
        replicaProjection = projection
        let calendar = projection.calendar
        let now = currentDate
        let date = VaultTrendsDateFormat.formatDay(now, calendar: calendar)
        let days = projection.rows(.health).compactMap(\.day)
        let goal = snapshot.bedtime.sleepGoal
        let first = days.first?.date ?? date
        let trends = VaultTrendsResponse(vaultRevision: projection.revision, from: first, through: date,
            tzOffsetMinutes: calendar.timeZone.secondsFromGMT(for: now) / 60, sleepGoalHours: goal.hours,
            days: days.map(\.summary))
        applyVaultTrends(.init(response: trends, calendar: calendar), at: now)
        let sleep = CanonicalHealthSleepResponse(vaultRevision: projection.revision, latestCompleted: nil,
            schedule: nil, from: first, through: date, sleepGoalHours: goal.hours,
            days: days.map { $0.sleepDetail(zone: projection.zone) })
        var history = SleepHistory(sleep, now: now, calendar: calendar, goal: goal.minutes, offline: offline)
        let names = Dictionary(uniqueKeysWithValues: days.map { ($0.date, $0.sleep?.ecosystem) })
        for i in history.days.indices {
            if let name = names[history.days[i].id] ?? nil { history.days[i].night?.source = ReplicaSources.label(name) }
        }
        sleepHistory = history
        let night = projection.lastNight(at: now)
        let daily = days.first { $0.date == date }
        let todayInputs = projection.rows(.today)
        let current = todayInputs.compactMap(\.day).first { $0.date == date }
        let score = night == nil ? nil : current?.readiness
        snapshot.sleepUnavailableReason = night == nil ? "No sleep recorded last night" : nil
        snapshot.readiness = .init(finalScore: score, recordedNights: days.filter { $0.sleep != nil }.count,
                                   reasonSummary: snapshot.sleepUnavailableReason, canonical: true)
        snapshot.sleepSessions = []
        if let night, let item = history.days.last?.night {
            func minutes(_ stage: String) -> Int? { item.totals[stage].map { Int($0 / 60000) } }
            snapshot.sleepSessions = [.init(id: date, deviceName: ReplicaSources.label(night.ecosystem),
                startMinute: item.startMinute, endMinute: item.endMinute, asleepMinutes: item.minutes,
                inBedMinutes: Int(item.window / 60000), deepMinutes: minutes("deep"), coreMinutes: minutes("core"),
                remMinutes: minutes("rem"), awakeMinutes: minutes("awake"), hasDetailedStages: item.detailed)]
        }
        let source = night.map { ReplicaSources.label($0.ecosystem) } ?? "Vault"
        snapshot.rhr = .init(deviceName: source, todayBpm: daily?.rhrMilliBpm.map { ($0 + 500) / 1000 })
        snapshot.hrvSeries = []
        if let value = daily?.hrvMilliMs, let name = daily?.hrvMethod,
           let method = HealthV5HRVMethod(rawValue: name.uppercased()) {
            snapshot.hrvSeries = [.init(id: name, deviceID: name, deviceName: source, method: method,
                                        todayMs: (value + 500) / 1000, isReadinessInput: true)]
        }
        let counts = todayInputs.compactMap(\.counts).first ?? [:]
        snapshot.recordedSources = counts.keys.sorted().map { ecosystem in
            .init(id: ecosystem, name: ReplicaSources.label(ecosystem), category: "Workouts",
                  lastSyncedText: "\(counts[ecosystem, default: 0]) imported", isStale: false)
        }
        let items = projection.records.compactMap { row -> HealthV5WorkoutEffortItem? in
            guard let workout = row.workout, workout.date == date else { return nil }
            return .init(id: row.id, title: workout.title ?? workout.subtype,
                         category: ReplicaSources.activity(workout.subtype).isCardio ? .cardio : .lifting,
                         activeMinutes: Int((workout.activeMs + 30000) / 60000), effortRating: workout.effort,
                         sourceName: workout.sourceLabel, detailSummary: workout.hr.meanBpm.map { "\($0) bpm" } ?? "")
        }
        snapshot.activityLoad = .init(workouts: items, steps: current?.steps,
                                      canonicalMilli: current?.strainMilli, authoritative: true)
        snapshot.canonicalWorkouts = []
        snapshot.connection = offline ? .offline : .linked
        snapshot.statusLabel = offline ? "Offline" : "Synced"
    }
}
