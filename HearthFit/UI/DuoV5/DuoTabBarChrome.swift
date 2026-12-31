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

    var body: some View {
        GeometryReader { bounds in
            let wide = bounds.size.width >= HealthV5Layout.duoBreakpoint
            VStack(spacing: 0) {
                TabView(selection: $selection) {
                    ForEach(destinations, id: \.self) { destination in
                        let tabBadge = badge(destination)
                        content(destination)
                            .toolbar(wide ? .hidden : .visible, for: .tabBar)
                            .toolbarBackground(HealthV5Colors.tabBarBg, for: .tabBar)
                            .toolbarBackground(.visible, for: .tabBar)
                            .tabItem { Label(title(destination), systemImage: symbol(destination)) }
                            .badge(tabBadge.text)
                            .tag(destination)
                    }
                }
                .tint(HealthV5Colors.accent)
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                if wide {
                    opaqueBottomBar
                }
            }
            .background(HealthV5Colors.tabBarBg.ignoresSafeArea())
        }
    }

    private var opaqueBottomBar: some View {
        HStack(spacing: 0) {
            ForEach(destinations, id: \.self) { destination in
                let selected = destination == selection
                let tabBadge = badge(destination)
                Button {
                    selection = destination
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: symbol(destination))
                            .font(.system(size: 18, weight: selected ? .semibold : .medium))
                            .frame(height: 20)
                            .overlay(alignment: .topTrailing) {
                                if let badgeText = tabBadge.text {
                                    Text(badgeText)
                                        .font(.system(size: 10, weight: .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(HealthV5Colors.onAccent)
                                        .padding(.horizontal, 5)
                                        .frame(minWidth: 16, minHeight: 16)
                                        .background(
                                            tabBadge.isConflict ? HealthV5Colors.danger : HealthV5Colors.accent,
                                            in: Capsule()
                                        )
                                        .offset(x: 11, y: -6)
                                        .accessibilityHidden(true)
                                }
                            }
                        Text(title(destination))
                            .font(.system(size: 12, weight: selected ? .semibold : .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(selected ? HealthV5Colors.accent : HealthV5Colors.control)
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
