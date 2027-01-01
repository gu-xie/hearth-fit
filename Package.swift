// swift-tools-version: 6.0
import PackageDescription

// The same sources are compiled by the iPhone target. This package keeps the
// training and persistence tests independent of the simulator and code signing.
let package = Package(
    name: "HearthFitCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    dependencies: [.package(path: "vault/bridges/ios/PulseBridgeKit")],
    targets: [
        .target(name: "HearthFitCore", dependencies: ["PulseBridgeKit"], path: "HearthFit",
                exclude: ["AppleHealthImport.swift", "Assets.xcassets", "CardioReport.bundle", "HearthFitApp.swift",
                          "Info.plist", "Live", "LiveActivity", "Motion", "PrivacyInfo.xcprivacy", "Recovery", "UI"],
                sources: ["Core", "AppleHealthClient.swift"]),
        .testTarget(name: "HearthFitCoreTests", dependencies: ["HearthFitCore"])
    ]
)
