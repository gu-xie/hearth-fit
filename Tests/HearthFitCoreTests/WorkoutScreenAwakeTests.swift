import Testing
@testable import HearthFitCore

@MainActor
private final class TestWorkoutDevice: WorkoutScreenDevice {
    var isBatteryMonitoringEnabled = false
    var batteryLevel: Float = 0.50
    var isCharging = false
    var isIdleTimerDisabled = false
}

@MainActor @Test func workoutScreenFollowsVisibilityAndScene() {
    let device = TestWorkoutDevice()
    let screen = WorkoutScreenAwake(device: device)
    screen.appear(sceneActive: false)
    #expect(!device.isIdleTimerDisabled && !device.isBatteryMonitoringEnabled)
    screen.sceneChanged(active: true)
    #expect(device.isIdleTimerDisabled && device.isBatteryMonitoringEnabled)

    // Repeated appearance during layout changes must not overwrite the baseline.
    screen.appear(sceneActive: true)
    screen.sceneChanged(active: false)
    screen.batteryChanged()
    #expect(!device.isIdleTimerDisabled && !device.isBatteryMonitoringEnabled)
    screen.sceneChanged(active: true)
    #expect(device.isIdleTimerDisabled)

    // Leaving Today, finishing and discarding all remove the active screen.
    screen.disappear()
    screen.sceneChanged(active: true)
    screen.batteryChanged()
    #expect(!device.isIdleTimerDisabled && !device.isBatteryMonitoringEnabled)
    screen.appear(sceneActive: true)
    #expect(device.isIdleTimerDisabled)
    screen.disappear()
    #expect(!device.isIdleTimerDisabled)
}

@MainActor @Test func workoutScreenRespondsToBatteryAndRechecksOnResume() {
    let device = TestWorkoutDevice()
    device.isBatteryMonitoringEnabled = true
    device.batteryLevel = 0.10
    let screen = WorkoutScreenAwake(device: device)
    screen.appear(sceneActive: true)
    #expect(device.isIdleTimerDisabled)
    device.batteryLevel = 0.09
    screen.batteryChanged()
    #expect(!device.isIdleTimerDisabled && device.isBatteryMonitoringEnabled)
    device.isCharging = true
    screen.batteryChanged()
    #expect(device.isIdleTimerDisabled)
    screen.sceneChanged(active: false)
    device.isCharging = false
    screen.sceneChanged(active: true)
    #expect(!device.isIdleTimerDisabled)
    device.batteryLevel = -1
    screen.batteryChanged()
    #expect(device.isIdleTimerDisabled)
    screen.disappear()
    #expect(!device.isIdleTimerDisabled && device.isBatteryMonitoringEnabled)
}

@MainActor @Test func workoutScreenSurvivesReorderedLifecycleAndPowerEvents() {
    for seed in 0..<100 {
        var random = UInt64(seed)
        let device = TestWorkoutDevice()
        let screen = WorkoutScreenAwake(device: device)
        var visible = false
        var active = false
        for _ in 0..<100 {
            random = random &* 6364136223846793005 &+ 1
            switch (random >> 32) % 6 {
            case 0:
                visible = true
                screen.appear(sceneActive: active)
            case 1:
                visible = false
                screen.disappear()
            case 2:
                active.toggle()
                screen.sceneChanged(active: active)
            case 3:
                device.batteryLevel = device.batteryLevel < 0.10 ? 0.10 : 0.09
                screen.batteryChanged()
            case 4:
                device.isCharging.toggle()
                screen.batteryChanged()
            default:
                screen.batteryChanged()
            }
            let foreground = active && visible
            let low = device.batteryLevel < 0.10 && !device.isCharging
            #expect(device.isIdleTimerDisabled == (foreground && !low), "seed \(seed)")
            #expect(device.isBatteryMonitoringEnabled == foreground, "seed \(seed)")
        }
    }
}
