// swift-tools-version: 6.0
import PackageDescription

// The same sources are compiled by the iPhone target. This package keeps the
// training and persistence tests independent of the simulator and code signing.
let package = Package(
    name: "HearthFitCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    targets: [
        .target(name: "HearthFitCore", path: "HearthFit/Core"),
        .testTarget(name: "HearthFitCoreTests", dependencies: ["HearthFitCore"])
    ]
)
