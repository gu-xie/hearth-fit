/// Separate scheduling policy from HealthKit so lifecycle transitions can be replayed.
struct BackfillWake {
    private(set) var processing = false
    private(set) var scheduled = false

    mutating func submit(enabled: Bool) -> Bool {
        guard enabled, !scheduled else { return false }
        scheduled = true
        return true
    }
    mutating func rejected() { scheduled = false }

    mutating func begin() {
        scheduled = false
        processing = true
    }

    mutating func finish() -> Bool {
        guard processing else { return false }
        processing = false
        return true
    }
}
