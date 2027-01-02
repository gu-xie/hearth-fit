// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "PulseBridgeKit",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        .library(name: "PulseBridgeKit", targets: ["PulseBridgeKit", "CanonicalWire"]),
    ],
    targets: [
        .target(name: "CanonicalWire"),
        .target(
            name: "PulseBridgeKit",
            linkerSettings: [
                .linkedLibrary("sqlite3"),
            ]
        ),
        .testTarget(
            name: "PulseBridgeKitTests",
            dependencies: ["PulseBridgeKit"]
        ),
    ]
)
