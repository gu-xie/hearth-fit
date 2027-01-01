#if DEBUG
import Foundation

/// Fixed synthetic observations exercise the same local report path as unpaired phones.
enum SleepFixture {
    static func history(now: Date, calendar: Calendar, goal: Int, scenario: String) -> SleepHistory {
        var store = LocalHealthStoreData()
        let today = calendar.startOfDay(for: now)
        var rows: [AppleReadType: [AppleObservation]] = [:]
        let count = Int(scenario) ?? 89
        for back in 0...count {
            guard let day = calendar.date(byAdding: .day, value: -back, to: today) else { continue }
            let end = day.addingTimeInterval(430 * 60)
            func record(_ type: AppleReadType, _ start: Int, _ stop: Int, _ payload: AppleObservation.Payload, device: String = "watch") {
                rows[type, default: []].append(AppleObservation(kind: type, id: "\(back)-\(start)-\(stop)-\(device)",
                    device: device, product: device, source: "fixture", start: end.addingTimeInterval(Double(start - 490) * 60),
                    end: end.addingTimeInterval(Double(stop - 490) * 60), zone: calendar.timeZone,
                    manual: false, payload: payload, zoneSupplied: true))
            }
            if back == 0 && ["late", "naps", "split"].contains(scenario) {
                record(.sleepAnalysis, 900, 932, .sleep("asleep"))
                if scenario == "split" { record(.sleepAnalysis, 550, 630, .sleep("asleep")) }
            }
            if scenario == "naps" || scenario == "empty" || (scenario == "late" && back == 0) { continue }
            if count > 30 && [5, 19].contains(back) { continue }
            if back == 0 {
                if scenario == "unstaged" {
                    record(.sleepAnalysis, 0, 210, .sleep("asleep"))
                    record(.sleepAnalysis, 230, 490, .sleep("asleep"))
                    continue
                }
                for (start, stop, stage) in [(0, 10, "awake"), (10, 220, "core"), (220, 280, "deep"),
                                             (280, 300, "rem"), (300, 340, "awake"), (340, 490, "rem")] {
                    record(.sleepAnalysis, start, stop, .sleep(stage))
                }
                record(.sleepAnalysis, 4, 425, .sleep("asleep"), device: "phone")
                if scenario == "missing-vitals" { continue }
                for t in stride(from: 0, to: 490, by: 5) where !(190..<210).contains(t) {
                    let bpm = (300..<340).contains(t) ? 66 : 55 + 6 * sin(Double(t) / 49)
                    record(.heartRate, t, t, .quantity(bpm))
                }
                if scenario != "rmssd-only" { record(.heartRateVariabilitySDNN, 130, 130, .quantity(62)) }
                if scenario == "both-hrv" || scenario == "rmssd-only" {
                    record(.heartRateVariabilityRMSSD, 160, 160, .quantity(41))
                }
                record(.respiratoryRate, 250, 250, .quantity(14.2))
                record(.oxygenSaturation, 120, 120, .quantity(97))
            } else {
                let minutes = [2: 480, 3: 360, 4: 540][back] ?? (420 + (back * 23) % 70)
                let awake = 20 + back % 18
                let start = 490 - minutes - awake
                record(.sleepAnalysis, start, 205, .sleep("core"))
                record(.sleepAnalysis, 205, 205 + awake, .sleep("awake"))
                record(.sleepAnalysis, 205 + awake, 310, .sleep("deep"))
                record(.sleepAnalysis, 310, 380, .sleep("core"))
                record(.sleepAnalysis, 380, 490, .sleep("rem"))
            }
            record(.appleSleepingWristTemperature, 470, 470, .quantity(back == 0 ? 34.1 : 34))
        }
        for (kind, items) in rows { store.ingest(kind: kind, observations: items, now: now) }
        var history = store.sleepHistory(now: now, calendar: calendar, goal: goal)
        // The canonical fixture has independently recorded in-bed time longer than the stage window.
        if scenario != "missing-vitals" {
            for i in history.days.indices {
                guard let item = history.days[i].night else { continue }
                var session = item.session
                session.inBedDurationMs = session.asleepDurationMs + (i == history.days.count - 1 ? 110 : 60) * 60_000
                var night = SleepNight(session, goal: goal, zone: calendar.timeZone)
                night.source = item.source
                night.vitals = item.vitals
                night.otherRecordings = item.otherRecordings
                night.comparisons = SleepHistory.compare(history.days[..<i].suffix(30).compactMap(\.night))
                history.days[i].night = night
            }
        }
        if scenario == "offline" {
            history.offline = true
            history.syncedAt = now.addingTimeInterval(-300)
        }
        return history
    }
}
#endif
