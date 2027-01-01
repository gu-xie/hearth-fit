@MainActor
protocol WorkoutScreenDevice {
    var isBatteryMonitoringEnabled: Bool { get nonmutating set }
    var batteryLevel: Float { get }
    var isCharging: Bool { get }
    var isIdleTimerDisabled: Bool { get nonmutating set }
}

/// The workout view owns the idle timer only between appearance and disappearance
/// in an active scene. Battery notifications can arrive after either boundary.
@MainActor
final class WorkoutScreenAwake {
    private let device: any WorkoutScreenDevice
    private var visible = false
    private var previousMonitoring: Bool?

    init(device: any WorkoutScreenDevice) {
        self.device = device
    }

    func appear(sceneActive: Bool) {
        visible = true
        sceneChanged(active: sceneActive)
    }

    func disappear() {
        visible = false
        sceneChanged(active: false)
    }

    func sceneChanged(active: Bool) {
        if visible && active {
            if previousMonitoring == nil {
                previousMonitoring = device.isBatteryMonitoringEnabled
                device.isBatteryMonitoringEnabled = true
            }
            batteryChanged()
        } else if let previousMonitoring {
            self.previousMonitoring = nil
            device.isIdleTimerDisabled = false
            device.isBatteryMonitoringEnabled = previousMonitoring
        }
    }

    func batteryChanged() {
        guard previousMonitoring != nil else { return }
        let level = device.batteryLevel
        // UIDevice reports -1 when the charge level is unavailable (e.g. Simulator).
        device.isIdleTimerDisabled = level < 0 || level >= 0.10 || device.isCharging
    }
}
