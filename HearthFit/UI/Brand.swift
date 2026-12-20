import SwiftUI

/// Light and dark values live in the asset catalog, synced from the brand palette.
enum Brand {
    static let canvas = Color("HearthCanvas")
    static let surface = Color("HearthSurface")
    static let raised = Color("HearthRaised")
    static let text = Color("HearthText")
    static let secondary = Color("HearthSecondary")
    static let separator = Color("HearthSeparator")
    static let control = Color("HearthControl")
    static let accent = Color("HearthAccent")
    static let onAccent = Color("HearthOnAccent")
    static let success = Color("HearthSuccess")
    static let danger = Color("HearthDanger")
    static let caution = Color("HearthCaution")

    static func color(for group: TrainingGroup) -> Color {
        switch group {
        case .push: Color("HearthPush")
        case .pull: Color("HearthPull")
        case .legs: Color("HearthLegs")
        }
    }
}

struct HearthSignature: View {
    var scale: CGFloat = 1

    var body: some View {
        HStack(spacing: 4 * scale) {
            Image("HearthMark").resizable().scaledToFit()
                .foregroundStyle(Brand.accent)
                .frame(width: 31 * scale, height: 31 * scale)
            Image("HearthWordmark").resizable().scaledToFit()
                .foregroundStyle(Brand.text)
                .frame(width: 127 * scale, height: 23 * scale)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Hearth Fit")
    }
}

/// Two opposing cuts repeat the shoulders of the H and F in the wordmark.
struct Plate: Shape {
    var cut: CGFloat = 7

    func path(in rect: CGRect) -> Path {
        let d = min(cut, rect.width / 3, rect.height / 3)
        return Path { path in
            path.move(to: CGPoint(x: rect.minX + d, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY - d))
            path.addLine(to: CGPoint(x: rect.maxX - d, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + d))
            path.closeSubpath()
        }
    }
}

struct MainActionStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.dynamicTypeSize) private var type

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 17)
            .frame(maxWidth: type.isAccessibilitySize ? .infinity : nil, minHeight: 46)
            .foregroundStyle(enabled ? Brand.onAccent : Brand.secondary)
            .background(enabled ? Brand.accent : Brand.raised, in: Plate(cut: 9))
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.76 : 1)
    }
}

struct SectionHeading: View {
    let title: String
    init(_ title: String) { self.title = title }
    var body: some View {
        Text(title).font(.headline).tracking(-0.35)
            .foregroundStyle(Brand.text).accessibilityAddTraits(.isHeader)
    }
}

struct PageTitle: View {
    let title: String
    init(_ title: String) { self.title = title }
    var body: some View {
        HStack(spacing: 9) {
            Image("HearthMark").resizable().scaledToFit().frame(width: 24, height: 24)
                .foregroundStyle(Brand.accent).accessibilityHidden(true)
            Text(title).font(.title2.bold()).tracking(-0.6)
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .accessibilityAddTraits(.isHeader)
    }
}

struct PageHeader<Controls: View>: View {
    let title: String
    @ViewBuilder let controls: Controls

    init(_ title: String, @ViewBuilder controls: () -> Controls) {
        self.title = title
        self.controls = controls()
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                PageTitle(title).fixedSize()
                Spacer(minLength: 0)
                controls.fixedSize()
            }
            VStack(alignment: .leading, spacing: 2) {
                PageTitle(title)
                controls
            }
        }
    }
}

struct IndexLabel: View {
    let text: String
    var tint = Brand.secondary
    init(_ text: String, tint: Color = Brand.secondary) {
        self.text = text
        self.tint = tint
    }

    var body: some View {
        Text(text.uppercased())
            .font(.caption2.monospaced().weight(.semibold))
            .tracking(0.65)
            .foregroundStyle(tint)
    }
}

struct Rule: View {
    var body: some View {
        Rectangle().fill(Brand.separator).frame(height: 0.7).accessibilityHidden(true)
    }
}

/// Keep the next tap within thumb reach while the summary remains readable.
struct ActionBar<Summary: View, Action: View>: View {
    @Environment(\.dynamicTypeSize) private var type
    @ViewBuilder let summary: Summary
    @ViewBuilder let action: Action

    var body: some View {
        let layout = type.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(spacing: 12))
        VStack(spacing: 8) {
            Rule()
            layout {
                summary
                    .font(.subheadline.weight(.medium))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .foregroundStyle(Brand.text)
                action.buttonStyle(MainActionStyle()).layoutPriority(1)
            }
        }
        .padding(.horizontal, 18)
        .padding(.bottom, 6)
        .frame(maxWidth: 900)
        .frame(maxWidth: .infinity)
        .background(Brand.canvas)
    }
}

extension View {
    func formSurface() -> some View {
        scrollContentBackground(.hidden)
            .background(Brand.canvas.ignoresSafeArea())
    }

    func panel(padding inset: CGFloat = 12) -> some View {
        padding(inset)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.surface, in: Plate(cut: 8))
    }

    func pageSurface() -> some View {
        frame(maxWidth: .infinity, maxHeight: .infinity)
            .foregroundStyle(Brand.text)
            .background(Brand.canvas.ignoresSafeArea())
    }

    @ViewBuilder
    func numberInput(fractional: Bool = true) -> some View {
        #if os(iOS)
        keyboardType(fractional ? .decimalPad : .numberPad)
        #else
        self
        #endif
    }
}

/// Keep a single view hierarchy while a Duo opens or the phone rotates.
/// Only use a second column when both sides have room for the set controls.
struct TrainingPage<Content: View>: View {
    @Environment(\.dynamicTypeSize) private var type
    private let spacing: CGFloat
    private let usesColumns: Bool
    private let content: (AnyLayout) -> Content

    init(spacing: CGFloat = 14, @ViewBuilder content: @escaping (AnyLayout) -> Content) {
        self.spacing = spacing
        self.usesColumns = true
        self.content = content
    }

    init(@ViewBuilder content: @escaping () -> Content) {
        self.spacing = 14
        self.usesColumns = false
        self.content = { _ in content() }
    }

    var body: some View {
        GeometryReader { bounds in
            let wide = usesColumns && bounds.size.width >= 720 && type <= .xxLarge
            let columns = wide
                ? AnyLayout(HStackLayout(alignment: .top, spacing: 24))
                : AnyLayout(VStackLayout(alignment: .leading, spacing: spacing))
            ScrollView {
                VStack(alignment: .leading, spacing: spacing) {
                    content(columns)
                }
                .padding(.horizontal, 18)
                .padding(.top, 4)
                .padding(.bottom, 14)
                .frame(maxWidth: wide ? 900 : 640)
                .frame(maxWidth: .infinity)
            }
        }
        .pageSurface()
    }
}
