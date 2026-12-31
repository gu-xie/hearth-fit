import CoreLocation
import HealthKit
import Foundation

@MainActor
enum AppleRoutes {
    /// Only attach to a workout linked by HealthKit. Overlapping times alone are ambiguous.
    static func parent(for route: HKWorkoutRoute, store: HKHealthStore,
                       checkAccess: () throws -> Void) async throws -> HKWorkout {
        try checkAccess()
        let dates = HKQuery.predicateForSamples(withStart: route.startDate, end: route.endDate)
        let query = HKSampleQueryDescriptor(predicates: [.workout(dates)], sortDescriptors: [])
        for workout in try await query.result(for: store) {
            try checkAccess()
            let linked = HKQuery.predicateForObjects(from: workout)
            let linkedRoutes = HKSampleQueryDescriptor(predicates: [.workoutRoute(linked)], sortDescriptors: [])
            if try await linkedRoutes.result(for: store).contains(where: { $0.uuid == route.uuid }) { return workout }
        }
        throw AppleImportError.invalidSample
    }

    static func sync(_ page: AppleHealthPage, store: HKHealthStore, transport: AppleVaultTransport,
                     parents: [String: String], checkAccess: () throws -> Void) async throws -> [String: String] {
        var index = parents
        var changed = Set<String>()
        for sample in page.samples {
            guard let route = sample as? HKWorkoutRoute else { throw AppleImportError.invalidSample }
            let workout = try await parent(for: route, store: store, checkAccess: checkAccess)
            index[route.uuid.uuidString] = workout.uuid.uuidString
            changed.insert(workout.uuid.uuidString)
        }
        for removed in page.removed {
            if let id = index.removeValue(forKey: removed.uuidString) { changed.insert(id) }
        }
        for id in changed {
            try checkAccess()
            guard let uuid = UUID(uuidString: id) else { throw AppleImportError.invalidSample }
            let query = HKSampleQueryDescriptor(predicates: [.workout(HKQuery.predicateForObject(with: uuid))], sortDescriptors: [])
            guard let workout = try await query.result(for: store).first else { throw AppleImportError.interrupted }
            try checkAccess()
            let predicate = HKQuery.predicateForObjects(from: workout)
            let routes = HKSampleQueryDescriptor(predicates: [.workoutRoute(predicate)], sortDescriptors: [])
            var points: [CLLocation] = []
            for route in try await routes.result(for: store) {
                try checkAccess()
                for try await location in HKWorkoutRouteQueryDescriptor(route).results(for: store) {
                    try Task.checkCancellation()
                    points.append(location)
                }
            }
            if points.isEmpty && index.values.contains(id) { throw AppleImportError.interrupted }
            let rows = points.sorted { $0.timestamp < $1.timestamp }.map { point -> [String: Double] in
                var row = ["offset_sec": point.timestamp.timeIntervalSince(workout.startDate),
                           "lat": point.coordinate.latitude, "lon": point.coordinate.longitude]
                if point.verticalAccuracy >= 0 { row["alt_m"] = point.altitude }
                if point.horizontalAccuracy >= 0 { row["horiz_acc_m"] = point.horizontalAccuracy }
                if point.speed >= 0 { row["speed_mps"] = point.speed }
                return row
            }
            let body = try JSONSerialization.data(withJSONObject: ["gps_points": rows, "route_revision": Date().healthMilliseconds])
            try checkAccess()
            _ = try await transport.perform(path: "/api/v1/workouts/\(id)/route", body: body)
        }
        return index
    }
}
