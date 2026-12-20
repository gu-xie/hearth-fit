import SwiftUI

struct WelcomeView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var assembled = false
    @State private var methodPicker = false

    var body: some View {
        TrainingPage(spacing: 16) { columns in
            HStack {
                HearthSignature(scale: 0.85)
                Spacer()
                IndexLabel("Setup")
            }.frame(minHeight: 44)
            columns {
                VStack(alignment: .leading, spacing: 16) {
                    SteelBar(draftingLines: true, assembly: assembled || reduceMotion ? 1 : 0)
                        .frame(maxWidth: .infinity)
                        .frame(height: 130)
                        .clipped()
                        .animation(reduceMotion ? nil : .spring(duration: 0.78, bounce: 0.11).delay(0.10), value: assembled)
                        .onAppear { assembled = true }
                    VStack(alignment: .leading, spacing: 1) {
                        IndexLabel("Training split")
                        MethodButton { methodPicker = true }
                    }
                    .panel(padding: 13)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Where are you lifting?")
                            .font(.title2.bold()).tracking(-0.55)
                            .accessibilityAddTraits(.isHeader)
                        Text("Pick your equipment to see today’s plan. You can change either choice anytime.")
                            .font(.subheadline).foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .leading, spacing: 0) {
                    Rule()
                    ForEach(Array(store.log.gyms.enumerated()), id: \.element.id) { index, gym in
                        Button { store.choose(gym) } label: {
                            HStack(alignment: .center, spacing: 16) {
                                IndexLabel(String(format: "%02d", index + 1), tint: Brand.accent)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(gym.name).font(.body.weight(.semibold))
                                    Text(gym.equipment.isEmpty ? "No equipment" :
                                            gym.equipment.contains(.rack) ? "Barbell, rack, bench and more" : "Dumbbells only")
                                        .font(.footnote).foregroundStyle(Brand.secondary)
                                }
                                Spacer(minLength: 3)
                                Image(systemName: "arrow.right").foregroundStyle(Brand.accent)
                            }
                            .multilineTextAlignment(.leading)
                            .padding(.vertical, 15).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("setup.\(gym.name)")
                        Rule()
                    }
                    Label("Saved on this iPhone. No account required.", systemImage: "lock")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .padding(.top, 19)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .sheet(isPresented: $methodPicker) { MethodPickerView() }
    }
}
