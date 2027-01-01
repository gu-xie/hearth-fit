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
        if day.sessions.isEmpty { return activity.map { [Caption(activity: $0, text: glyph + " " + $0.rawValue)] } ?? [] }
        return day.sessions.map { session in
            let glyph = session.activity == .rest ? "◌" : session.activity.glyph
            return Caption(activity: session.activity, text: glyph + " " + session.name)
        }
    }
    var percent: Int { day.total > 0 ? Int((100 * day.strength / day.total).rounded()) : 0 }
    var shares: String {
        let label = day.cardioActivity == .rest ? "light activity" : "cardio"
        return "\(percent)% strength · \(100 - percent)% \(label)"
    }
    var amount: String {
        if day.kind == .cardio || day.kind == .rest { return day.minutes > 0 ? "\(day.minutes) min" : "—" }
        return day.sets > 0 ? "\(day.sets) sets" : "—"
    }
    var metric: String { day.sessions.count > 1 ? "\(day.sessions.count) sessions" : amount }
    var strain: String { "\(TodayStrainFormatter.format(day.total)) of \(TodayStrainFormatter.format(day.target)) strain" }
    var spoken: String {
        var parts = [day.date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day())]
        if let suggestion {
            parts += ["Tomorrow’s suggestion", suggestion.rawValue + " day", "non-binding"]
        } else if day.kind.isRecorded {
            parts.append(title)
            if day.sessions.count > 1 { parts.append(metric) }
            parts.append(day.sessions.isEmpty ? activity?.rawValue ?? "" : day.sessions.map(\.name).joined(separator: " and "))
            if amount != "—" { parts.append(amount.replacingOccurrences(of: " min", with: " active minutes")) }
            parts.append(strain)
            if day.total > 0 { parts.append(shares) }
            if day.inProgress { parts.append("Workout in progress now") }
        } else {
            parts.append(day.kind == .planned ? "Planned, not logged" : day.kind == .ahead ? "Ahead" : "No data recorded")
        }
        return parts.joined(separator: ", ")
    }
}
