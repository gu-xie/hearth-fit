import Foundation
import HearthFitCore
import Testing

/// Token-level WCAG 2.1 AA contrast suite matching `CONTRAST.md` (Issue #86):
/// Both Refined Light and Blue Steel Dark must pass every body text (4.5:1),
/// UI/chart mark (3.0:1), and adjacent chart stage (1.5:1) pair with ZERO allowlist.
struct ThemePaletteContrastTests {
    private struct ContrastCheck {
        let id: String
        let foreground: ThemeRGBA
        let background: ThemeRGBA
        let minimum: Double
    }

    private func checks(for p: ThemePaletteTokens) -> [ContrastCheck] {
        [
            // --- Core Brand: Body Text (4.5:1) ---
            ContrastCheck(id: "Brand: Primary text on canvas", foreground: p.text, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Primary text on surface", foreground: p.text, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Primary text on raised", foreground: p.text, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Secondary / IndexLabel on canvas", foreground: p.secondary, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Secondary / IndexLabel on surface", foreground: p.secondary, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Secondary / IndexLabel on raised", foreground: p.secondary, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Control label/icon on surface", foreground: p.control, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Control label/icon on canvas", foreground: p.control, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Control label/icon on raised", foreground: p.control, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Accent link/action on canvas", foreground: p.accent, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Accent link/action on surface", foreground: p.accent, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Accent link/action on raised", foreground: p.accent, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Primary button text (onAccent on accent)", foreground: p.onAccent, background: p.accent, minimum: 4.5),
            ContrastCheck(id: "Brand: Success text on canvas", foreground: p.success, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Success text on surface", foreground: p.success, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Success text on raised", foreground: p.success, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Caution text on canvas", foreground: p.caution, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Caution text on surface", foreground: p.caution, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Caution text on raised", foreground: p.caution, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Caution button text (onCaution on caution)", foreground: p.onCaution, background: p.caution, minimum: 4.5),
            ContrastCheck(id: "Brand: Danger text on canvas", foreground: p.danger, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Brand: Danger text on surface", foreground: p.danger, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Danger text on raised", foreground: p.danger, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Split Push tint on surface", foreground: p.push, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Split Pull tint on surface", foreground: p.pull, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Split Legs tint on surface", foreground: p.legs, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Brand: Split Pull tint on raised", foreground: p.pull, background: p.raised, minimum: 4.5),
            ContrastCheck(id: "Brand: Split Legs tint on raised", foreground: p.legs, background: p.raised, minimum: 4.5),

            // --- Subtle Surfaces & Semantic Badges (alpha composited over surface) ---
            ContrastCheck(id: "Badges: Accent text on accentSubtle / surface", foreground: p.accent, background: p.accentSubtle.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Success text on successSubtle / surface", foreground: p.success, background: p.successSubtle.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Caution text on cautionSubtle / surface", foreground: p.caution, background: p.cautionSubtle.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Danger text on dangerSubtle / surface", foreground: p.danger, background: p.dangerSubtle.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Secondary text on neutralSubtle / surface", foreground: p.secondary, background: p.neutralSubtle.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Unavailable readiness text on unavailableSurface / surface", foreground: p.readinessUnavailable, background: p.readinessUnavailableSurface.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: High readiness badge text on highSurface / surface", foreground: p.readinessHigh, background: p.readinessHighSurface.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Steady readiness badge text on moderateSurface / surface", foreground: p.readinessModerate, background: p.readinessModerateSurface.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Lower readiness badge text on lowSurface / surface", foreground: p.readinessLow, background: p.readinessLowSurface.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Badges: Accent border on surface", foreground: p.accentBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Badges: Success border on surface", foreground: p.successBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Badges: Caution border on surface", foreground: p.cautionBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Badges: Danger border on surface", foreground: p.dangerBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Badges: Neutral border on surface", foreground: p.neutralBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),

            // --- Day Rail & Bedtime ---
            ContrastCheck(id: "Day Rail: Rail spine on canvas", foreground: p.rail, background: p.canvas, minimum: 3.0),
            ContrastCheck(id: "Day Rail: Active node on canvas", foreground: p.node, background: p.canvas, minimum: 3.0),
            ContrastCheck(id: "Day Rail: Muted node on canvas", foreground: p.nodeMuted, background: p.canvas, minimum: 3.0),
            ContrastCheck(id: "Day Rail: NOW indicator & label on canvas", foreground: p.now, background: p.canvas, minimum: 4.5),
            ContrastCheck(id: "Day Rail: NOW horizontal rule on canvas", foreground: p.nowLine.composited(over: p.canvas), background: p.canvas, minimum: 3.0),
            ContrastCheck(id: "Day Rail: Bedtime token text on bedtimeTokenBg / surface", foreground: p.bedtimeTokenFg, background: p.bedtimeTokenBg.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Day Rail: Bedtime token border on surface", foreground: p.bedtimeTokenBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Day Rail: Travel banner text on travelBg / surface", foreground: p.accent, background: p.travelBg.composited(over: p.surface), minimum: 4.5),
            ContrastCheck(id: "Day Rail: Travel banner border on surface", foreground: p.travelBorder.composited(over: p.surface), background: p.surface, minimum: 3.0),

            // --- Readiness Scale & First Week ---
            ContrastCheck(id: "Scale: Scale track border on surface", foreground: p.scaleTrackBorder, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Scale: Usual range border on scaleTrack", foreground: p.usualRangeBorder.composited(over: p.scaleTrack), background: p.scaleTrack, minimum: 3.0),
            ContrastCheck(id: "Scale: Major tick on scaleTrack", foreground: p.scaleTickMajor, background: p.scaleTrack, minimum: 3.0),
            ContrastCheck(id: "Scale: Usual midpoint line on usualRangeFill / scaleTrack", foreground: p.usualMidpoint, background: p.usualRangeFill.composited(over: p.scaleTrack), minimum: 3.0),
            ContrastCheck(id: "Scale: Empty night block border on surface", foreground: p.nightEmptyBorder, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Scale: Filled night block on surface", foreground: p.nightFilled, background: p.surface, minimum: 3.0),

            // --- Charts: Sleep, Activity Load, Heart/HRV/RHR ---
            ContrastCheck(id: "Charts: Sleep Deep bar on surface", foreground: p.sleepDeep, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Sleep Core bar on surface", foreground: p.sleepCore, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Sleep REM bar on surface", foreground: p.sleepRem, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Sleep Awake bar on surface", foreground: p.sleepAwake, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Adjacent sleep: Deep vs Core", foreground: p.sleepDeep, background: p.sleepCore, minimum: 1.5),
            ContrastCheck(id: "Charts: Adjacent sleep: Core vs REM", foreground: p.sleepCore, background: p.sleepRem, minimum: 1.5),
            ContrastCheck(id: "Charts: Adjacent sleep: REM vs Awake", foreground: p.sleepRem, background: p.sleepAwake, minimum: 1.5),
            ContrastCheck(id: "Charts: Activity Load: Lifting on surface", foreground: p.loadLifting, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Activity Load: Cardio on surface", foreground: p.loadCardio, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Activity Load: Steps on surface", foreground: p.loadSteps, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: Adjacent load: Lifting vs Cardio", foreground: p.loadLifting, background: p.loadCardio, minimum: 1.5),
            ContrastCheck(id: "Charts: Adjacent load: Cardio vs Steps", foreground: p.loadCardio, background: p.loadSteps, minimum: 1.5),
            ContrastCheck(id: "Charts: Activity Load average marker on loadTrack", foreground: p.loadAverageMarker, background: p.loadTrack, minimum: 3.0),
            ContrastCheck(id: "Charts: HRV (Apple Watch SDNN) line on surface", foreground: p.hrvSDNN, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: HRV (Fitbit RMSSD) line on surface", foreground: p.hrvRMSSD, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: RHR line on surface", foreground: p.rhrPulse, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Charts: HRV/RHR usual-range stroke on surface", foreground: p.heartBandStroke.composited(over: p.surface), background: p.surface, minimum: 3.0),

            // --- iOS Chrome ---
            ContrastCheck(id: "iOS Chrome: iOS active tab (accent) on tabBarBg", foreground: p.accent, background: p.tabBarBg, minimum: 4.5),
            ContrastCheck(id: "iOS Chrome: iOS inactive tab (secondary) on tabBarBg", foreground: p.secondary, background: p.tabBarBg, minimum: 4.5),

            // --- Additional Brand / Badge & 3D Movement Demo Checks (v2 CONTRAST.md) ---
            ContrastCheck(id: "Brand: Control outline on raisedHover", foreground: p.control, background: p.raisedHover, minimum: 3.0),
            ContrastCheck(id: "Badges: Unavailable readiness text on unavailableSurface / canvas", foreground: p.readinessUnavailable, background: p.readinessUnavailableSurface.composited(over: p.canvas), minimum: 4.5),
            ContrastCheck(id: "Movement demo: Demo overlay text", foreground: p.text, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Demo overlay secondary text", foreground: p.secondary, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Demo fallback icon on studio", foreground: p.secondary, background: p.raised, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Push phase label on overlay", foreground: p.push, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Push trace on studio", foreground: p.push, background: p.raised, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Push progress on progress track", foreground: p.push, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Pull phase label on overlay", foreground: p.pull, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Pull trace on studio", foreground: p.pull, background: p.raised, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Pull progress on progress track", foreground: p.pull, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Legs phase label on overlay", foreground: p.legs, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Legs trace on studio", foreground: p.legs, background: p.raised, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Legs progress on progress track", foreground: p.legs, background: p.surface, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Core phase label on overlay", foreground: p.success, background: p.surface, minimum: 4.5),
            ContrastCheck(id: "Movement demo: Core trace on studio", foreground: p.success, background: p.raised, minimum: 3.0),
            ContrastCheck(id: "Movement demo: Core progress on progress track", foreground: p.success, background: p.surface, minimum: 3.0),
        ]
    }

    @Test("Refined light palette meets WCAG AA contrast across all 93 iOS & Movement Demo pairs with zero exceptions")
    func refinedLightPaletteMeetsWCAGAA() {
        let lightChecks = checks(for: ThemePalette.light)
        #expect(lightChecks.count == 93)
        for check in lightChecks {
            let ratio = check.foreground.contrastRatio(against: check.background)
            #expect(
                ratio >= check.minimum,
                "Light token pair '\(check.id)' contrast \(String(format: "%.2f", ratio)):1 is below \(check.minimum):1"
            )
        }
    }

    @Test("Blue Steel dark palette meets WCAG AA contrast across all 93 iOS & Movement Demo pairs with zero exceptions")
    func darkPaletteMeetsWCAGAA() {
        let darkChecks = checks(for: ThemePalette.dark)
        #expect(darkChecks.count == 93)
        for check in darkChecks {
            let ratio = check.foreground.contrastRatio(against: check.background)
            #expect(
                ratio >= check.minimum,
                "Dark token pair '\(check.id)' contrast \(String(format: "%.2f", ratio)):1 is below \(check.minimum):1"
            )
        }
    }

    @Test("Asset catalog Brand colorsets stay in sync with ThemePalette dark and refined light tokens")
    func assetCatalogMatchesThemePalette() throws {
        let repoRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let xcassets = repoRoot.appendingPathComponent("HearthFit/Assets.xcassets")

        let expected: [(String, KeyPath<ThemePaletteTokens, ThemeRGBA>)] = [
            ("HearthCanvas", \.canvas),
            ("HearthSurface", \.surface),
            ("HearthRaised", \.raised),
            ("HearthText", \.text),
            ("HearthSecondary", \.secondary),
            ("HearthSeparator", \.separator),
            ("HearthControl", \.control),
            ("HearthAccent", \.accent),
            ("HearthOnAccent", \.onAccent),
            ("HearthSuccess", \.success),
            ("HearthCaution", \.caution),
            ("HearthDanger", \.danger),
            ("HearthPush", \.push),
            ("HearthPull", \.pull),
            ("HearthLegs", \.legs),
        ]

        struct Colorset: Decodable {
            struct Entry: Decodable {
                struct ColorValue: Decodable {
                    struct Components: Decodable {
                        let red: String
                        let green: String
                        let blue: String
                    }
                    let components: Components
                }
                struct Appearance: Decodable {
                    let appearance: String
                    let value: String
                }
                let color: ColorValue
                let appearances: [Appearance]?
            }
            let colors: [Entry]
        }

        func parseHex(_ components: Colorset.Entry.ColorValue.Components) throws -> UInt32 {
            func byte(_ raw: String) throws -> UInt32 {
                let cleaned = raw.hasPrefix("0x") || raw.hasPrefix("0X") ? String(raw.dropFirst(2)) : raw
                guard let v = UInt32(cleaned, radix: 16) else {
                    throw NSError(domain: "ThemePaletteContrastTests", code: 1)
                }
                return v & 0xFF
            }
            return (try byte(components.red) << 16) | (try byte(components.green) << 8) | (try byte(components.blue))
        }

        for (name, keyPath) in expected {
            let contentsURL = xcassets.appendingPathComponent("\(name).colorset/Contents.json")
            let data = try Data(contentsOf: contentsURL)
            let decoded = try JSONDecoder().decode(Colorset.self, from: data)
            let lightEntry = try #require(decoded.colors.first(where: { $0.appearances == nil }))
            let darkEntry = try #require(decoded.colors.first(where: {
                $0.appearances?.contains(where: { $0.appearance == "luminosity" && $0.value == "dark" }) == true
            }))
            let lightHex = try parseHex(lightEntry.color.components)
            let darkHex = try parseHex(darkEntry.color.components)
            #expect(lightHex == ThemePalette.light[keyPath: keyPath].hex, "\(name) light hex drifted from LightPaletteProvisional")
            #expect(darkHex == ThemePalette.dark[keyPath: keyPath].hex, "\(name) dark hex drifted from ThemePalette.dark")
        }
    }

    @MainActor
    @Test("AppAppearanceStore defaults to System, persists Light/Dark across relaunches, and resolves OS state")
    func appearanceStorePersistenceAndResolution() {
        let suiteName = "app.hearthfit.tests.appearance.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let initial = AppAppearanceStore(defaults: defaults)
        #expect(initial.appearance == .system)
        #expect(initial.appearance.resolvesDark(systemIsDark: true) == true)
        #expect(initial.appearance.resolvesDark(systemIsDark: false) == false)

        initial.setAppearance(.light)
        #expect(initial.appearance == .light)
        #expect(initial.appearance.resolvesDark(systemIsDark: true) == false)
        #expect(initial.appearance.resolvesDark(systemIsDark: false) == false)

        let relaunchedLight = AppAppearanceStore(defaults: defaults)
        #expect(relaunchedLight.appearance == .light)
        #expect(AppAppearanceStore.persistedAppearance(defaults: defaults) == .light)

        relaunchedLight.setAppearance(.dark)
        #expect(relaunchedLight.appearance.resolvesDark(systemIsDark: false) == true)
        #expect(relaunchedLight.appearance.resolvesDark(systemIsDark: true) == true)

        let relaunchedDark = AppAppearanceStore(defaults: defaults)
        #expect(relaunchedDark.appearance == .dark)

        relaunchedDark.setAppearance(.system)
        let relaunchedSystem = AppAppearanceStore(defaults: defaults)
        #expect(relaunchedSystem.appearance == .system)
    }
}
