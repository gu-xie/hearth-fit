import Foundation

extension WeekActivity {
    var glyph: String {
        switch self {
        case .push: "↑"
        case .pull: "↙"
        case .legs: "▲"
        case .upper: "◇"
        case .lower: "▽"
        case .fullBody: "✦"
        case .cardio: "♥"
        case .rest: "☾"
        }
    }

    var token: KeyPath<ThemePaletteTokens, ThemeRGBA> {
        switch self {
        case .push: \.activityPush
        case .pull: \.activityPull
        case .legs: \.activityLegs
        case .upper: \.activityUpper
        case .lower: \.activityLower
        case .fullBody: \.activityFullBody
        case .cardio: \.activityCardio
        case .rest: \.activityRest
        }
    }
}

extension WeekActivitySummary {
    /// Use the classifier's recommendation only on the next calendar day.
    func rings(showSuggestion: Bool = true) -> [WeekRingModel] {
        days.map { day in
            WeekRingModel(day: day, suggestion: showSuggestion && day.date == tomorrow ? suggestion : nil)
        }
    }
}

struct WeekRingModel {
    let day: WeekActivityDay
    let suggestion: WeekActivity?
    var activity: WeekActivity? { suggestion ?? day.activity }
    var glyph: String { activity?.glyph ?? "—" }
    var title: String { suggestion != nil ? "Suggested" : day.kind.rawValue }
    struct Caption {
        let activity: WeekActivity
        let text: String
    }

    var names: [String] { captions.map(\.text) }
    var captions: [Caption] {
        if day.trainingSessions.isEmpty {
            return activity.map { [Caption(activity: $0, text: glyph + " " + $0.rawValue)] } ?? []
        }
        return day.trainingSessions.map { session in
            Caption(activity: session.activity, text: session.activity.glyph + " " + session.name)
        }
    }
    var walkNote: String? { day.walkMinutes.map { "◌ Walk \($0) min" } }
    var percent: Int { day.trainingStrain > 0 ? Int((100 * day.strength / day.trainingStrain).rounded()) : 0 }
    var shares: String {
        day.cardioActivity == nil ? "100% strength" : "\(percent)% strength · \(100 - percent)% cardio"
    }
    var amount: String {
        if day.kind == .rest { return "0 sets" }
        if day.kind == .cardio {
            let minutes = day.trainingSessions.reduce(0) { $0 + $1.minutes }
            return minutes > 0 ? "\(minutes) min" : "—"
        }
        return day.sets > 0 ? "\(day.sets) sets" : "—"
    }
    var metric: String { day.trainingSessions.count > 1 ? "\(day.trainingSessions.count) sessions" : amount }
    var strain: String {
        if day.readings.authoritative && day.readings.canonicalLoad == nil { return "– strain" }
        return "\(TodayStrainFormatter.format(day.total)) of \(TodayStrainFormatter.format(day.target)) strain"
    }
    var spoken: String {
        var parts = [day.date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day())]
        if let suggestion {
            parts += ["Tomorrow’s suggestion", suggestion.rawValue + " day", "non-binding"]
        } else if day.kind.isRecorded {
            parts.append(title)
            if day.trainingSessions.count > 1 { parts.append(metric) }
            parts.append(day.trainingSessions.isEmpty ? activity?.rawValue ?? "" : day.trainingSessions.map(\.name).joined(separator: " and "))
            if amount != "—" { parts.append(amount.replacingOccurrences(of: " min", with: " active minutes")) }
            if let minutes = day.walkMinutes { parts.append("with a \(minutes) minute walk") }
            parts.append(strain)
            if day.cardioActivity != nil { parts.append(shares) }
            if day.inProgress { parts.append("Workout in progress now") }
        } else {
            parts.append(day.kind == .planned ? "Planned, not logged" : day.kind == .ahead ? "Ahead" : "No data recorded")
        }
        return parts.joined(separator: ", ")
    }
}
