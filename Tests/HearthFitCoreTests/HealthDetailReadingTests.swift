import Foundation
import Testing
@testable import HearthFitCore

struct HealthDetailReadingTests {
    private struct History: HealthV5TrendsRepository {
        var points: [HealthV5TrendPoint]
        func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
            guard range == .d7 else { return .empty(range: range) }
            let series = HealthV5TrendSeries(points: points)
            return .init(range: range, readiness: series, sleepHours: series, activityLoad: .empty,
                         hrvSDNN: series, hrvRMSSD: series, rhrBpm: series)
        }
    }

    private var calendar: Calendar {
        var result = Calendar(identifier: .gregorian)
        result.timeZone = TimeZone(identifier: "America/Chicago")!
        return result
    }

    private func date(_ day: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 3, day: day))!
    }

    private func latest(_ series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>,
                        _ points: [HealthV5TrendPoint], current: Int? = nil) -> HealthDetailReading? {
        .latest(current: current, series: series, repository: History(points: points), now: date(9), calendar: calendar)
    }

    @Test func latestCompletedDaySkipsMissingFutureAndUnorderedReadings() {
        let points: [HealthV5TrendPoint] = [
            .init(id: "empty", label: "Today", value: nil, day: date(9)),
            .init(id: "latest", label: "Sun", value: 72, day: date(8)),
            .init(id: "old", label: "Mon", value: 44, day: date(2)),
            .init(id: "future", label: "Tue", value: 91, day: date(10))
        ]
        for series in [\HealthV5TrendsWindow.readiness, \.hrvSDNN, \.hrvRMSSD, \.rhrBpm] {
            let result = latest(series, points)
            #expect(result?.day == date(8))
            #expect(result?.label == "Mar 8, 2026")
            #expect(result?.value == 72)
        }
    }

    @Test func dailySleepSkipsEmptyTodayAcrossDaylightSaving() {
        let points = (0..<7).map { HealthV5TrendPoint(id: String($0), label: "", value: $0 == 5 ? 7.5 : nil) }
        let sleep = latest(\.sleepHours, points)
        #expect(sleep?.value == 450)
        #expect(sleep?.label == "Mar 8, 2026")
        #expect(latest(\.sleepHours, points, current: 420)?.label == "Last night")
        #expect(latest(\.readiness, points, current: 0)?.label == "Today")
    }

    @Test func noReadingOrAmbiguousChartDoesNotInventADate() {
        #expect(latest(\.readiness, []) == nil)
        #expect(latest(\.sleepHours, [.init(id: "x", label: "Week", value: 8)]) == nil)
        #expect(latest(\.rhrBpm, [.init(id: "x", label: "", value: 0, day: date(8))]) == nil)
    }

    @Test func mostRecentHRVMethodWinsWithoutCombiningSeries() {
        let old = latest(\.hrvSDNN, [.init(id: "s", label: "", value: 40, day: date(5))])
        let recent = latest(\.hrvRMSSD, [], current: 62)
        #expect(HealthDetailReading.preferredMethod(sdnn: old, rmssd: recent) == .rmssd)
        #expect(HealthDetailReading.preferredMethod(sdnn: nil, rmssd: recent) == .rmssd)
        #expect(HealthDetailReading.preferredMethod(sdnn: recent, rmssd: old) == .sdnn)
        #expect(HealthDetailReading.preferredMethod(sdnn: nil, rmssd: nil, hasSDNN: false, hasRMSSD: true) == .rmssd)
        #expect(HealthDetailReading.preferredMethod(sdnn: nil, rmssd: nil, hasSDNN: true, hasRMSSD: true) == .sdnn)
    }

    @Test func labelsMatchReadinessTodayAndOvernightLastNightOrDate() {
        let readinessToday = latest(\.readiness, [], current: 82)
        let sleepToday = latest(\.sleepHours, [], current: 458)
        let sdnnToday = latest(\.hrvSDNN, [], current: 62)
        let rmssdToday = latest(\.hrvRMSSD, [], current: 49)
        let rhrToday = latest(\.rhrBpm, [], current: 51)

        #expect(readinessToday?.label == "Today")
        #expect(readinessToday?.historical == false)
        #expect(sleepToday?.label == "Last night")
        #expect(sleepToday?.historical == false)
        #expect(sdnnToday?.label == "Last night")
        #expect(sdnnToday?.historical == false)
        #expect(rmssdToday?.label == "Last night")
        #expect(rmssdToday?.historical == false)
        #expect(rhrToday?.label == "Last night")
        #expect(rhrToday?.historical == false)

        let historicalPoint = [HealthV5TrendPoint(id: "past", label: "Sat", value: 7, day: date(7))]
        let readinessPast = latest(\.readiness, historicalPoint)
        let sleepPast = latest(\.sleepHours, historicalPoint)
        let sdnnPast = latest(\.hrvSDNN, historicalPoint)
        let rmssdPast = latest(\.hrvRMSSD, historicalPoint)
        let rhrPast = latest(\.rhrBpm, historicalPoint)

        for reading in [readinessPast, sleepPast, sdnnPast, rmssdPast, rhrPast] {
            #expect(reading?.label == "Mar 7, 2026")
            #expect(reading?.historical == true)
        }

        #expect(HealthDetailLabels.readinessOverviewHeader(label: readinessToday?.label) == "Readiness · Today · Training estimate")
        #expect(HealthDetailLabels.readinessOverviewHeader(label: nil) == "Readiness · Training estimate")
        #expect(HealthDetailLabels.readinessDetailSubtitle(reading: readinessToday) == "Today · Training estimate")
        #expect(HealthDetailLabels.readinessDetailSubtitle(reading: readinessPast) == "Mar 7, 2026 · Training estimate")
        #expect(HealthDetailLabels.readinessDetailSubtitle(reading: nil) == "Training estimate · 28-day median")

        #expect(HealthDetailLabels.sleepOverviewHeader(label: sleepToday?.label) == "Sleep · Last night")
        #expect(HealthDetailLabels.sleepOverviewHeader(label: nil) == "Sleep")
        #expect(HealthDetailLabels.sleepDetailSubtitle(reading: sleepToday) == "Last night")
        #expect(HealthDetailLabels.sleepDetailSubtitle(reading: sleepPast) == "Mar 7, 2026")
        #expect(HealthDetailLabels.sleepDetailSubtitle(reading: nil) == "Sleep and naps")
    }

    @Test func emptyVitalsDetailsUseStoredReasonOrConnectionSpecificFallback() {
        var linkedBuilding = HealthV5Snapshot.empty
        linkedBuilding.connection = .linked
        linkedBuilding.hrvSeries = [
            HealthV5HRVSeries(
                id: "sdnn-empty",
                deviceID: "watch-1",
                deviceName: "Apple Watch",
                method: .sdnn,
                todayMs: nil,
                unavailableReason: "Collecting overnight baseline"
            )
        ]
        linkedBuilding.rhr = HealthV5RHRReading(unavailableReason: "Collecting overnight baseline")

        #expect(linkedBuilding.emptyHRVReason(for: .sdnn) == "Collecting overnight baseline")
        #expect(linkedBuilding.emptyHRVReason(for: .rmssd) == HealthDetailEmptyReason.noReadingsYet)
        #expect(linkedBuilding.emptyRHRReason == "Collecting overnight baseline")

        var notLinked = HealthV5Snapshot.empty
        notLinked.connection = .notLinked
        notLinked.rhr = HealthV5RHRReading(unavailableReason: "Collecting overnight baseline")
        #expect(notLinked.emptyHRVReason(for: .sdnn) == HealthDetailEmptyReason.notLinked)
        #expect(notLinked.emptyRHRReason == HealthDetailEmptyReason.notLinked)

        var permissionMissing = HealthV5Snapshot.empty
        permissionMissing.connection = .permissionMissing
        #expect(permissionMissing.emptyHRVReason(for: .sdnn) == HealthDetailEmptyReason.permissionMissing)
        #expect(permissionMissing.emptyRHRReason == HealthDetailEmptyReason.permissionMissing)

        permissionMissing.rhr = HealthV5RHRReading(unavailableReason: "Turn on heart rate access")
        #expect(permissionMissing.emptyRHRReason == "Turn on heart rate access")

        var linkedNoReadings = HealthV5Snapshot.empty
        linkedNoReadings.connection = .linked
        linkedNoReadings.rhr = HealthV5RHRReading(unavailableReason: "   ")
        #expect(linkedNoReadings.emptyHRVReason(for: .sdnn) == HealthDetailEmptyReason.noReadingsYet)
        #expect(linkedNoReadings.emptyRHRReason == HealthDetailEmptyReason.noReadingsYet)

        var offlineNoReadings = HealthV5Snapshot.empty
        offlineNoReadings.connection = .offline
        #expect(offlineNoReadings.emptyHRVReason(for: .rmssd) == HealthDetailEmptyReason.offline)
        #expect(offlineNoReadings.emptyHRVReason(for: .sdnn) == HealthDetailEmptyReason.offline)
        #expect(offlineNoReadings.emptyRHRReason == HealthDetailEmptyReason.offline)
        #expect(offlineNoReadings.emptyHRVReason(for: .rmssd) == "Can't reach your Mac vault")
        #expect(offlineNoReadings.emptyRHRReason == "Can't reach your Mac vault")
        #expect(offlineNoReadings.emptyHRVReason(for: .rmssd) != HealthDetailEmptyReason.noReadingsYet)
        #expect(offlineNoReadings.emptyRHRReason != HealthDetailEmptyReason.noReadingsYet)

        // Even if a stale cached unavailableReason exists, unreachable vault surfaces the offline cause.
        var offlineWithStaleReason = offlineNoReadings
        offlineWithStaleReason.rhr = HealthV5RHRReading(unavailableReason: "Collecting overnight baseline")
        #expect(offlineWithStaleReason.emptyRHRReason == "Can't reach your Mac vault")

        // Readiness & Sleep empty reasons across connection states.
        #expect(offlineNoReadings.readinessBand == .noScore)
        #expect(offlineNoReadings.emptyReadinessReason == "Can't reach your Mac vault")
        #expect(offlineNoReadings.emptySleepReason == "Can't reach your Mac vault")

        #expect(notLinked.emptyReadinessReason == HealthDetailEmptyReason.notLinkedReadiness)
        #expect(notLinked.emptySleepReason == HealthDetailEmptyReason.notLinkedSleep)

        #expect(permissionMissing.emptyReadinessReason == HealthDetailEmptyReason.permissionMissingReadiness)
        #expect(permissionMissing.emptySleepReason == HealthDetailEmptyReason.permissionMissingSleep)

        var linkedBuildingReadiness = HealthV5Snapshot.empty
        linkedBuildingReadiness.connection = .linked
        linkedBuildingReadiness.readiness = HealthV5ReadinessInput(recordedNights: 4)
        #expect(linkedBuildingReadiness.readinessBand == .building)
        #expect(linkedBuildingReadiness.emptyReadinessReason == "Baseline in 3 nights")
        #expect(linkedBuildingReadiness.emptySleepReason == HealthV5Copy.noSleepRecordedLastNight)

        linkedBuildingReadiness.sleepUnavailableReason = HealthV5Copy.waitingForFirstNight
        #expect(linkedBuildingReadiness.emptySleepReason == HealthV5Copy.waitingForFirstNight)

        #if DEBUG
        let buildingFixture = HealthV5DebugFixtures.snapshot(for: .building)
        #expect(buildingFixture.emptyRHRReason == "Collecting overnight baseline")
        #expect(buildingFixture.emptyHRVReason(for: .sdnn) == HealthDetailEmptyReason.noReadingsYet)
        #endif
    }
}
