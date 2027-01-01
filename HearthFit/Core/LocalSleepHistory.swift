import Foundation

// Local display fallback only. Never feed these selections back to readiness or the vault.
extension LocalHealthStoreData {
    func sleepHistory(now: Date, calendar: Calendar, goal: Int) -> SleepHistory {
        let grouped = Dictionary(grouping: appleNights(calendar: calendar).filter {
            $0.end <= now && ($0.duration(inBed: false) ?? 0) > 0
        }) { calendar.startOfDay(for: $0.end) }
        var history = SleepHistory()
        var sources = [String: String]()
        let today = calendar.startOfDay(for: now)
        for offset in -119...0 {
            guard let day = calendar.date(byAdding: .day, value: offset, to: today) else { continue }
            let key = VaultTrendsDateFormat.formatDay(day, calendar: calendar)
            let sessions = (grouped[day] ?? []).sorted { $0.first.start < $1.first.start }
            var winners: [AppleNight] = []
            var recordings: [String: [SleepRecording]] = [:]
            var cluster = [AppleNight]()
            var through = Date.distantPast
            func finishCluster() {
                guard let best = cluster.max(by: { a, b in
                    if a.hasStages != b.hasStages { return !a.hasStages }
                    return (a.duration(inBed: false) ?? 0) < (b.duration(inBed: false) ?? 0)
                }) else { return }
                winners.append(best)
                recordings[best.first.id] = cluster.filter { $0.first.id != best.first.id }.map {
                    SleepRecording(selectionReason: best.hasStages && !$0.hasStages ? "Recorded sleep stages" : "Recording priority",
                                   source: $0.friendlySource, asleepMs: $0.duration(inBed: false) ?? 0)
                }
                cluster.removeAll()
            }
            for session in sessions {
                if session.first.start >= through { finishCluster() }
                cluster.append(session)
                through = max(through, session.end)
            }
            finishCluster()
            let main = winners.filter {
                let minute = calendar.component(.hour, from: $0.end) * 60 + calendar.component(.minute, from: $0.end)
                return (180...780).contains(minute) && ($0.duration(inBed: false) ?? 0) >= 10_800_000
            }.max { ($0.duration(inBed: false) ?? 0) < ($1.duration(inBed: false) ?? 0) }
            var night = main.map { $0.display(date: key, calendar: calendar, goal: goal) }
            if let main {
                sources[key] = main.first.device
                night?.otherRecordings = recordings[main.first.id] ?? []
                let prior = history.days.suffix(30).compactMap(\.night)
                night?.comparisons = SleepHistory.compare(prior)
                night?.differentSourceMajority = prior.filter { sources[$0.date] != main.first.device }.count * 2 > prior.count
            }
            let naps = winners.filter { $0.first.id != main?.first.id }.map { session in
                var nap = session.display(date: key, calendar: calendar, goal: goal)
                if let main, main.first.device == session.first.device {
                    let gap = max(main.first.start.timeIntervalSince(session.end), session.first.start.timeIntervalSince(main.end))
                    if (0...7200).contains(gap) { nap.splitGap = Int64(gap * 1000) }
                }
                return nap
            }
            history.days.append(.init(id: key, night: night, naps: naps))
        }
        attachVitals(to: &history, sources: sources)
        history.days = Array(history.days.suffix(90))
        return history
    }

    private func attachVitals(to history: inout SleepHistory, sources: [String: String]) {
        let metrics: [(AppleReadType, String)] = [(.heartRate, "heart_rate"), (.heartRateVariabilitySDNN, "sdnn"),
            (.heartRateVariabilityRMSSD, "rmssd"), (.oxygenSaturation, "oxygen_saturation"),
            (.respiratoryRate, "respiratory_rate"), (.appleSleepingWristTemperature, "skin_temperature")]
        let windows = history.days.compactMap(\.night)
        guard !windows.isEmpty else { return }
        typealias Sample = (time: Int64, value: Double)
        var readings = [String: [String: SleepVital]]()
        var missing = [String: [String: String]]()
        for (type, metric) in metrics {
            var samples: [String: [String: [Sample]]] = [:]
            for item in observations(for: type) {
                guard case .quantity(let value) = item.payload else { continue }
                let start = item.start.healthMilliseconds
                let end = item.end.healthMilliseconds
                var low = 0, high = windows.count
                while low < high {
                    let mid = (low + high) / 2
                    if windows[mid].session.endMs <= start { low = mid + 1 } else { high = mid }
                }
                guard low < windows.count else { continue }
                var selected: String?
                if type == .appleSleepingWristTemperature && end > start {
                    var largest: Int64 = 0
                    for window in windows[low...].prefix(while: { $0.session.startMs < end }) {
                        let session = window.session
                        let overlap = min(end, session.endMs) - max(start, session.startMs)
                        if overlap > largest && (end <= session.endMs || overlap * 2 > end - start) {
                            largest = overlap
                            selected = window.date
                        }
                    }
                } else if start >= windows[low].session.startMs { selected = windows[low].date }
                if let selected { samples[selected, default: [:]][item.device, default: []].append((start, value)) }
            }
            var wrist: [String: [(Int, Double)]] = [:]
            for (index, day) in history.days.enumerated() {
                guard let night = day.night, let groups = samples[day.id], let primary = sources[day.id] else { continue }
                let preferred = groups[primary] != nil ? primary : groups.keys.sorted().max {
                    (groups[$0]?.count ?? 0) < (groups[$1]?.count ?? 0)
                }
                guard let device = preferred, let selected = groups[device] else { continue }
                let points = selected.sorted { $0.time < $1.time }
                let values = points.map(\.value)
                var value = values.reduce(0, +) / Double(values.count)
                var kind = metric
                var series = [SleepHeartPoint]()
                if metric == "heart_rate" {
                    let bins = Dictionary(grouping: points) { ($0.time - night.session.startMs) / 300_000 }
                    var previous: Int64?
                    for bucket in bins.keys.sorted() {
                        guard let bin = bins[bucket], let first = bin.first else { continue }
                        let gap = previous.map { first.time - $0 > 900_000 } ?? false
                        previous = bin.last?.time
                        series.append(.init(startMs: night.session.startMs + bucket * 300_000,
                            mean: bin.reduce(0) { $0 + $1.value } / Double(bin.count), breakBefore: gap))
                    }
                } else if metric == "sdnn" || metric == "rmssd" {
                    value = Self.sleepMedian(values)
                } else if metric == "skin_temperature" {
                    let prior = (wrist[device] ?? []).filter { $0.0 >= index - 28 }.map(\.1)
                    for (id, group) in groups {
                        wrist[id, default: []].append((index, group.reduce(0) { $0 + $1.value } / Double(group.count)))
                    }
                    guard prior.count >= 7 else {
                        missing[day.id, default: [:]][metric] = "Fewer than 7 wrist temperature nights"
                        continue
                    }
                    value -= Self.sleepMedian(prior)
                    kind = "wrist_change_28d"
                }
                readings[day.id, default: [:]][metric] = SleepVital(
                    source: device == primary ? night.source : "Apple Health", fallback: device != primary,
                    value: value, kind: kind, minimum: values.min(), maximum: values.max(), series: series)
            }
        }
        for i in history.days.indices {
            let key = history.days[i].id
            history.days[i].night?.vitals = SleepVitals(readings: readings[key] ?? [:], missing: missing[key] ?? [:])
        }
    }

    private static func sleepMedian(_ values: [Double]) -> Double {
        let sorted = values.sorted()
        return (sorted[(values.count - 1) / 2] + sorted[values.count / 2]) / 2
    }
}

private extension AppleNight {
    var hasStages: Bool { intervals.contains { ["core", "deep", "rem"].contains($0.stage) } }
    var friendlySource: String { first.product?.lowercased().contains("watch") == true ? "Apple Watch" : "Apple Health" }

    func display(date: String, calendar: Calendar, goal: Int) -> SleepNight {
        let last = intervals.last { $0.end == end } ?? first
        let stages = intervals.filter { $0.stage != "in_bed" }.map {
            CanonicalSleepStageSegment(startMs: $0.start.healthMilliseconds, endMs: $0.end.healthMilliseconds,
                                       stage: $0.stage == "asleep" ? "unspecified" : $0.stage)
        }
        let session = CanonicalSleepSessionDetail(date: date, startMs: first.start.healthMilliseconds,
            endMs: end.healthMilliseconds, asleepDurationMs: duration(inBed: false) ?? 0,
            inBedDurationMs: duration(inBed: true), stages: stages,
            startZoneOffsetSec: first.zone.secondsFromGMT(for: first.start), endZoneOffsetSec: last.zone.secondsFromGMT(for: end),
            tzName: first.zone.identifier, startOffsetSupplied: first.zoneSupplied, endOffsetSupplied: last.zoneSupplied, report: nil)
        var night = SleepNight(session, goal: goal, zone: calendar.timeZone)
        night.source = friendlySource
        return night
    }
}
