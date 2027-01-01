import XCTest

@MainActor
extension XCUIApplication {
    /// A simulator can expose a hinge while rejecting even a read of its angle.
    /// Verify the actual window so a folded run cannot stand in for a wide run.
    var isWideWindow: Bool {
        let window = windows.firstMatch
        XCTAssertTrue(window.exists || window.waitForExistence(timeout: 8))
        let width = window.frame.width
        let wide = width >= 720
        let expected = ProcessInfo.processInfo.environment["HEARTH_EXPECT_LAYOUT"]
        XCTContext.runActivity(named: "Window \(width) pt, expected \(expected ?? "either layout")") { _ in
            XCTAssertGreaterThan(width, 0)
            if let expected {
                XCTAssertEqual(wide ? "wide" : "compact", expected, "Unexpected window width: \(width) pt")
            }
        }
        return wide
    }
}
