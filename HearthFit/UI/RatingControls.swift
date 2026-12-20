import SwiftUI

extension Preference {
    var symbol: String {
        switch self {
        case .preferred: "hand.thumbsup"
        case .less: "hand.thumbsdown"
        case .excluded: "nosign"
        case .neutral: "minus"
        }
    }

    var label: String {
        switch self {
        case .preferred: "More often"
        case .less: "Less often"
        case .excluded: "Exclude"
        case .neutral: "Neutral"
        }
    }
}

/// Tapping the selected reaction again clears it. A dislike is a ranking
/// signal. Excluding a movement is a distinct, labeled action.
struct RatingControls: View {
    let exercise: Exercise
    let current: Preference
    var labeled = false
    let onChange: (Preference) -> Void
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let layout = labeled && type > .xxLarge
            ? AnyLayout(VStackLayout(spacing: 5))
            : AnyLayout(HStackLayout(spacing: labeled ? 7 : 0))
        layout {
            reaction(.preferred)
            reaction(.less)
            if labeled { reaction(.excluded) }
        }
        .sensoryFeedback(.selection, trigger: current)
    }

    private func reaction(_ preference: Preference) -> some View {
        let active = preference == current
        let animateIcon = active && !reduceMotion
        let ink = preference == .excluded ? Brand.danger : (preference == .less ? Brand.caution : Brand.accent)
        return Button {
            onChange(active ? .neutral : preference)
        } label: {
            let layout = type > .xxLarge
                ? AnyLayout(HStackLayout(spacing: 8))
                : AnyLayout(VStackLayout(spacing: 6))
            layout {
                Image(systemName: preference.symbol)
                    .symbolVariant(active && preference != .excluded ? .fill : .none)
                    .font(.body.weight(.medium))
                    .keyframeAnimator(initialValue: 1.0, trigger: active) { icon, scale in
                        icon.scaleEffect(animateIcon ? scale : 1)
                    } keyframes: { _ in
                        SpringKeyframe(1.24, duration: 0.13)
                        SpringKeyframe(1.0, duration: 0.23)
                    }
                    .accessibilityHidden(true)
                if labeled {
                    Text(preference.label).font(.caption.weight(.semibold))
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .foregroundStyle(active || (labeled && preference == .excluded) ? ink : Brand.secondary)
            .padding(.vertical, labeled ? 9 : 0)
            .frame(minWidth: 44, maxWidth: labeled ? .infinity : 44, minHeight: 44)
            .background {
                if labeled || active {
                    Plate(cut: 7).fill(active ? ink.opacity(0.15) : Brand.raised)
                        .padding(labeled ? 0 : 3)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(exercise.title), \(preference.label.lowercased())")
        .accessibilityValue(active ? "Selected" : "")
        .accessibilityAddTraits(active ? .isSelected : [])
        .accessibilityHint(active ? "Tap again to clear" : "Set exercise preference")
        .accessibilityIdentifier(labeled ? "preference.\(preference.rawValue)" : "rate.\(exercise.rawValue).\(preference.rawValue)")
    }
}
