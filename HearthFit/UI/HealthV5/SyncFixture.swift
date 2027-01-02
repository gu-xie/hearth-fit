#if DEBUG
import SwiftUI

/// Simulator-only, isolated from real stores and the app's sync lifecycle.
/// Launch with sync-qa=source,syncing,dark to render the production views.
struct SyncFixture {
    let screen: String
    let state: String
    let theme: String
    static var current: Self? {
        #if targetEnvironment(simulator)
        guard let arg = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix("sync-qa=") }) else { return nil }
        let parts = arg.dropFirst(8).split(separator: ",").map(String.init)
        guard parts.count == 3 else { return nil }
        return Self(screen: parts[0], state: parts[1], theme: parts[2])
        #else
        return nil
        #endif
    }
}

struct SyncFixtureView: View {
    let fixture: SyncFixture
    @Environment(WorkoutStore.self) private var store
    var body: some View {
        switch fixture.screen {
        case "health", "today", "review":
            DuoAdaptiveTabShell(selection: .constant(fixture.screen == "today" ? .today : .health),
                                destinations: HealthV5Tab.allCases, badge: { _ in .none },
                                title: \.title, symbol: { tab in
                switch tab {
                case .today: "dumbbell.fill"
                case .week: "calendar"
                case .muscles: "figure.arms.open"
                case .journal: "book.closed"
                case .health: "waveform.path.ecg"
                }
            }) { tab in
                if tab == .today, let gym = store.log.gym { DuoTodaySplitView(gym: gym) }
                else if tab == .health {
                    if fixture.screen == "review" { HealthReviewQueueView() }
                    else { DuoHealthSplitView() }
                } else { Color.clear }
            }
        case "firstrun":
            OnboardingV2HealthScreen(isWideLayout: false, path: .offline, stepPill: "2 of 2",
                                     isRequesting: false, onBack: {}, onContinue: {}, onNotNow: {})
                .pageSurface()
        default: HealthSettingsView()
        }
    }
}
#endif
