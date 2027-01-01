import SwiftUI
import UIKit

private struct WorkoutDevice: WorkoutScreenDevice {
    var isBatteryMonitoringEnabled: Bool {
        get { UIDevice.current.isBatteryMonitoringEnabled }
        nonmutating set { UIDevice.current.isBatteryMonitoringEnabled = newValue }
    }

    var batteryLevel: Float { UIDevice.current.batteryLevel }

    var isCharging: Bool {
        let state = UIDevice.current.batteryState
        return state == .charging || state == .full
    }

    var isIdleTimerDisabled: Bool {
        get { UIApplication.shared.isIdleTimerDisabled }
        nonmutating set { UIApplication.shared.isIdleTimerDisabled = newValue }
    }
}

struct WorkoutScreenAwakeModifier: ViewModifier {
    @Environment(\.scenePhase) private var scene
    @State private var screen = WorkoutScreenAwake(device: WorkoutDevice())

    func body(content: Content) -> some View {
        content
            .onAppear { screen.appear(sceneActive: scene == .active) }
            .onDisappear { screen.disappear() }
            .onChange(of: scene) { screen.sceneChanged(active: scene == .active) }
            .onReceive(NotificationCenter.default.publisher(for: UIDevice.batteryLevelDidChangeNotification)) { _ in
                screen.batteryChanged()
            }
            .onReceive(NotificationCenter.default.publisher(for: UIDevice.batteryStateDidChangeNotification)) { _ in
                screen.batteryChanged()
            }
    }
}
