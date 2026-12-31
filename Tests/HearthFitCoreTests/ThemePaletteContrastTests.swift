import Foundation
import HearthFitCore
import Testing

struct ThemePaletteContrastTests {
    private struct ContrastCheck {
        let label: String
        let foreground: ThemeRGBA
        let background: ThemeRGBA
        let minimum: Double
    }

    private func checks(for p: ThemePaletteTokens) -> [ContrastCheck] {
        [
            // Body text >= 4.5:1 on all primary surfaces
            ContrastCheck(label: "text on canvas", foreground: p.text, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "text on surface", foreground: p.text, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "text on raised", foreground: p.text, background: p.raised, minimum: 4.5),
            ContrastCheck(label: "text on surfaceHover", foreground: p.text, background: p.surfaceHover, minimum: 4.5),
            ContrastCheck(label: "text on raisedHover", foreground: p.text, background: p.raisedHover, minimum: 4.5),
            ContrastCheck(label: "secondary on canvas", foreground: p.secondary, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "secondary on surface", foreground: p.secondary, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "secondary on raised", foreground: p.secondary, background: p.raised, minimum: 4.5),

            // Interactive icons / controls >= 3.0:1
            ContrastCheck(label: "control on canvas", foreground: p.control, background: p.canvas, minimum: 3.0),
            ContrastCheck(label: "control on surface", foreground: p.control, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "control on raised", foreground: p.control, background: p.raised, minimum: 3.0),
            ContrastCheck(label: "control on tabBarBg", foreground: p.control, background: p.tabBarBg, minimum: 3.0),
            ContrastCheck(label: "accent on tabBarBg", foreground: p.accent, background: p.tabBarBg, minimum: 4.5),

            // Semantic links, actions & status text >= 4.5:1
            ContrastCheck(label: "accent on canvas", foreground: p.accent, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "accent on surface", foreground: p.accent, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "accent on raised", foreground: p.accent, background: p.raised, minimum: 4.5),
            ContrastCheck(label: "onAccent on accent", foreground: p.onAccent, background: p.accent, minimum: 4.5),
            ContrastCheck(label: "onAccent on danger", foreground: p.onAccent, background: p.danger, minimum: 4.5),
            ContrastCheck(label: "onCaution on caution", foreground: p.onCaution, background: p.caution, minimum: 4.5),
            ContrastCheck(label: "success on canvas", foreground: p.success, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "success on surface", foreground: p.success, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "caution on canvas", foreground: p.caution, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "caution on surface", foreground: p.caution, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "danger on canvas", foreground: p.danger, background: p.canvas, minimum: 4.5),
            ContrastCheck(label: "danger on surface", foreground: p.danger, background: p.surface, minimum: 4.5),

            // Training group labels on surface >= 4.5:1
            ContrastCheck(label: "push on surface", foreground: p.push, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "pull on surface", foreground: p.pull, background: p.surface, minimum: 4.5),
            ContrastCheck(label: "legs on surface", foreground: p.legs, background: p.surface, minimum: 4.5),

            // Tinted badges & pills (composited over surface) >= 4.5:1
            ContrastCheck(
                label: "readinessHigh on readinessHighSurface",
                foreground: p.readinessHigh,
                background: p.readinessHighSurface.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "readinessModerate on readinessModerateSurface",
                foreground: p.readinessModerate,
                background: p.readinessModerateSurface.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "readinessLow on readinessLowSurface",
                foreground: p.readinessLow,
                background: p.readinessLowSurface.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "secondary on readinessUnavailableSurface",
                foreground: p.secondary,
                background: p.readinessUnavailableSurface.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "accent on accentSubtle",
                foreground: p.accent,
                background: p.accentSubtle.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "danger on dangerSubtle",
                foreground: p.danger,
                background: p.dangerSubtle.composited(over: p.surface),
                minimum: 4.5
            ),
            ContrastCheck(
                label: "bedtimeTokenFg on bedtimeTokenBg",
                foreground: p.bedtimeTokenFg,
                background: p.bedtimeTokenBg.composited(over: p.surface),
                minimum: 4.5
            ),

            // Charts & graphic indicators >= 3.0:1 against surface
            ContrastCheck(label: "sleepDeep on surface", foreground: p.sleepDeep, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "sleepRem on surface", foreground: p.sleepRem, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "sleepCore on surface", foreground: p.sleepCore, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "sleepAwake on surface", foreground: p.sleepAwake, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "hrvSDNN on surface", foreground: p.hrvSDNN, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "hrvRMSSD on surface", foreground: p.hrvRMSSD, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "rhrPulse on surface", foreground: p.rhrPulse, background: p.surface, minimum: 3.0),
            ContrastCheck(label: "loadLifting on loadTrack", foreground: p.loadLifting, background: p.loadTrack, minimum: 3.0),
            ContrastCheck(label: "loadCardio on loadTrack", foreground: p.loadCardio, background: p.loadTrack, minimum: 3.0),
            ContrastCheck(label: "loadSteps on loadTrack", foreground: p.loadSteps, background: p.loadTrack, minimum: 3.0),
            ContrastCheck(label: "usualMidpoint on scaleTrack", foreground: p.usualMidpoint, background: p.scaleTrack, minimum: 3.0),
            ContrastCheck(label: "now on canvas", foreground: p.now, background: p.canvas, minimum: 3.0),
        ]
    }

    @Test("Dark palette tokens meet WCAG AA contrast across all text and icon pairs")
    func darkPaletteMeetsWCAGAA() {
        for check in checks(for: ThemePalette.dark) {
            let ratio = check.foreground.contrastRatio(against: check.background)
            #expect(
                ratio >= check.minimum,
                "Dark token pair '\(check.label)' contrast \(String(format: "%.2f", ratio)):1 is below \(check.minimum):1"
            )
        }
    }

    @Test("Provisional light palette tokens meet WCAG AA contrast across all text and icon pairs")
    func provisionalLightPaletteMeetsWCAGAA() {
        for check in checks(for: ThemePalette.light) {
            let ratio = check.foreground.contrastRatio(against: check.background)
            #expect(
                ratio >= check.minimum,
                "Provisional light token pair '\(check.label)' contrast \(String(format: "%.2f", ratio)):1 is below \(check.minimum):1"
            )
        }
    }

    @Test("Asset catalog Brand colorsets stay in sync with ThemePalette dark and provisional light tokens")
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

        // Simulate relaunch with a fresh store reading the same UserDefaults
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
