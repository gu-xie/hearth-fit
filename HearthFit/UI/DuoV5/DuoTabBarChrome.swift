import SwiftUI

enum DuoTabBadge: Equatable {
    case none
    case count(Int)
    case conflict

    var text: String? {
        switch self {
        case .none: nil
        case .count(let value): value > 0 ? "\(value)" : nil
        case .conflict: "!"
        }
    }

    var isConflict: Bool {
        self == .conflict
    }
}

/// TabView can evaluate offscreen pages while collecting preferences for the
/// first layout. Build a page on selection, then keep its SwiftUI identity
/// across tab switches so navigation, filters and scroll positions survive.
private struct TabPage<Content: View>: View {
    let isSelected: Bool
    @ViewBuilder let content: () -> Content
    @State private var hasAppeared = false

    var body: some View {
        // An empty ViewBuilder removes the tab itself from the native bar.
        ZStack {
            if isSelected || hasAppeared {
                content().onAppear { hasAppeared = true }
            }
        }
    }
}

/// Keeps a single tab hierarchy so folding, unfolding, or rotating preserves
/// selection and active workout state. On iPhone Duo wide (>= 720pt), replaces
/// the native tab bar with a 100% opaque full-width 5-tab bar with a 0.7pt top
/// separator and conflict/review badges.
struct DuoAdaptiveTabShell<Destination: Hashable, Content: View>: View {
    @Binding var selection: Destination
    let destinations: [Destination]
    let badge: (Destination) -> DuoTabBadge
    let title: (Destination) -> String
    let symbol: (Destination) -> String
    @ViewBuilder let content: (Destination) -> Content

    @ScaledMetric(relativeTo: .caption2) private var scaledLabelSize: CGFloat = 12
    @ScaledMetric(relativeTo: .body) private var scaledIconSize: CGFloat = 18
    @ScaledMetric(relativeTo: .caption2) private var scaledBadgeSize: CGFloat = 10

    var body: some View {
        GeometryReader { bounds in
            // The folded display can present the native tabs as a floating vertical
            // toolbar that covers the timeline. Keep the same five destinations docked.
            let docked = bounds.size.width >= HealthV5Layout.duoBreakpoint
                || bounds.size.height < 740
            VStack(spacing: 0) {
                TabView(selection: $selection) {
                    ForEach(destinations, id: \.self) { destination in
                        let tabBadge = badge(destination)
                        TabPage(isSelected: selection == destination) {
                            content(destination)
                        }
                        .toolbar(docked ? .hidden : .visible, for: .tabBar)
                        .toolbarBackground(HealthV5Colors.tabBarBg, for: .tabBar)
                        .toolbarBackground(.visible, for: .tabBar)
                        .tabItem { Label(title(destination), systemImage: symbol(destination)) }
                        .badge(tabBadge.text)
                        .tag(destination)
                    }
                }
                .tint(HealthV5Colors.accent)
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                if docked {
                    opaqueBottomBar
                }
            }
            .background(HealthV5Colors.tabBarBg.ignoresSafeArea())
        }
    }

    private var opaqueBottomBar: some View {
        let labelSize = min(scaledLabelSize, 24)
        let iconSize = min(scaledIconSize, 26)
        let badgeSize = min(scaledBadgeSize, 14)
        let badgeMinDiameter = max(16, badgeSize + 6)

        return HStack(spacing: 0) {
            ForEach(destinations, id: \.self) { destination in
                let selected = destination == selection
                let tabBadge = badge(destination)
                Button {
                    selection = destination
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: symbol(destination))
                            .font(.system(size: iconSize, weight: selected ? .semibold : .medium))
                            .frame(minHeight: max(20, iconSize + 2))
                            .overlay(alignment: .topTrailing) {
                                if let badgeText = tabBadge.text {
                                    Text(badgeText)
                                        .font(.system(size: badgeSize, weight: .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(HealthV5Colors.onAccent)
                                        .padding(.horizontal, 5)
                                        .frame(minWidth: badgeMinDiameter, minHeight: badgeMinDiameter)
                                        .background(
                                            tabBadge.isConflict ? HealthV5Colors.danger : HealthV5Colors.accent,
                                            in: Capsule()
                                        )
                                        .offset(x: iconSize * 0.6, y: -(iconSize * 0.25))
                                        .accessibilityHidden(true)
                                }
                            }
                        Text(title(destination))
                            .font(.system(size: labelSize, weight: selected ? .semibold : .medium))
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                            .allowsTightening(true)
                    }
                    .foregroundStyle(selected ? HealthV5Colors.accent : HealthV5Colors.control)
                    .padding(.horizontal, 4)
                    .padding(.vertical, 7)
                    .frame(maxWidth: .infinity, minHeight: 54)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(title(destination))
                .accessibilityValue(tabBadge.text ?? "")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .frame(maxWidth: HealthV5Layout.duoMaxWidth)
        .padding(.horizontal, 8)
        .frame(maxWidth: .infinity)
        .background(HealthV5Colors.tabBarBg.ignoresSafeArea(edges: .bottom))
        .overlay(alignment: .top) {
            Rectangle()
                .fill(HealthV5Colors.separator)
                .frame(height: HealthV5Layout.duoDividerWidth)
                .accessibilityHidden(true)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("wideTabs")
    }
}
