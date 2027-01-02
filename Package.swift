// swift-tools-version: 6.0
import PackageDescription

// The same sources are compiled by the iPhone target. This package keeps the
// training and persistence tests independent of the simulator and code signing.
let package = Package(
    name: "HearthFitCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    dependencies: [
        .package(path: "vault/bridges/ios/PulseBridgeKit"),
        .package(url: "https://github.com/sqlcipher/SQLCipher.swift.git", exact: "4.22.0")
    ],
    targets: [
        .target(name: "HearthFitCore", dependencies: [
            "PulseBridgeKit", .product(name: "SQLCipher", package: "SQLCipher.swift")
        ], path: "HearthFit",
                exclude: ["SQLCipher-License.txt", "AppleHealthImport.swift", "Assets.xcassets", "CardioReport.bundle", "HearthFitApp.swift",
                          "Info.plist", "Live", "LiveActivity", "Motion", "PrivacyInfo.xcprivacy", "Recovery", "UI"],
                sources: ["Core", "AppleHealthClient.swift"],
                swiftSettings: [.unsafeFlags(["-Xcc", "-DSQLITE_HAS_CODEC=1"])]),
        .testTarget(name: "HearthFitCoreTests", dependencies: ["HearthFitCore"])
    ]
)
