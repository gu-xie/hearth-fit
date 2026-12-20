import SwiftUI

@main
struct HearthFitApp: App {
    @State private var store = WorkoutStore(file: Self.logFile)

    private static var logFile: LocalLog {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return LocalLog(url: URL.applicationSupportDirectory.appending(path: "UITests/\(key).json"))
        }
        #endif
        return .application
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .tint(Brand.accent)
                .environment(store)
        }
    }
}

struct RootView: View {
    private enum Tab { case today, week, muscles, journal }
    @State private var tab: Tab = .today
    @Environment(WorkoutStore.self) private var store

    var body: some View {
        Group {
            if store.loadFailed {
                ContentUnavailableView {
                    Label("Couldn’t open your log", systemImage: "externaldrive.badge.exclamationmark")
                } description: {
                    Text("Your file is unchanged. Try again before recording a workout.")
                } actions: {
                    Button("Try again") { store.reload() }
                }
            } else if let gym = store.log.gym {
                TabView(selection: $tab) {
                    Group {
                        if let session = store.log.active {
                            ActiveWorkoutView(session: session)
                        } else {
                            WorkoutView(gym: gym)
                        }
                    }
                    .tabItem { Label("Today", systemImage: "dumbbell.fill") }.tag(Tab.today)
                    WeekView()
                        .tabItem { Label("Week", systemImage: "calendar") }.tag(Tab.week)
                    MusclesView()
                        .tabItem { Label("Muscles", systemImage: "figure.arms.open") }.tag(Tab.muscles)
                    JournalView { tab = .today }
                        .tabItem { Label("Journal", systemImage: "book.closed") }.tag(Tab.journal)
                }
            } else {
                WelcomeView()
            }
        }
        .alert("Hearth Fit", isPresented: Binding(
            get: { store.message != nil },
            set: { if !$0 { store.message = nil } }
        )) { Button("OK") { store.message = nil } } message: {
            Text(store.message ?? "")
        }
    }
}
