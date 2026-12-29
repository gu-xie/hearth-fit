import SwiftUI

struct LiveSettingsView: View {
    @Environment(LiveAccess.self) private var access
    @Environment(WorkoutStore.self) private var store
    @Environment(\.scenePhase) private var phase
    @State private var key = ""
    @State private var agreed = false
    @State private var message: String?
    @State private var removing = false

    var body: some View {
        Form {
            Section {
                Label("Gemini Live 1", systemImage: "waveform")
                    .font(.headline).foregroundStyle(Brand.accent)
                Text("Talk through a set or change today’s workout. Hearth Fit checks requests on this iPhone. You review changes before saving.")
                if store.log.strengthProfile?.age == .under18 {
                    Text("Live Coach is available to adults only.")
                } else {
                    Link("Create a key in Google AI Studio", destination: URL(string: "https://aistudio.google.com/api-keys")!)
                    Text("Use your own paid project with Gemini API access. Set a spending cap in AI Studio. Never share your key.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
            } header: { Text("Optional voice controls") }
            if store.log.strengthProfile?.age != .under18 {
                Section {
                    SecureField("Gemini API key", text: $key)
                        .privacySensitive().textInputAutocapitalization(.never)
                        .autocorrectionDisabled().submitLabel(.done)
                        .accessibilityIdentifier("liveAPIKey")
                    Toggle("I’m 18 or older, use my own paid project and agree to send audio to Google when I start Live.", isOn: $agreed)
                        .font(.subheadline)
                        .accessibilityIdentifier("liveConsent")
                    Button(access.configured ? "Replace key" : "Save key on this iPhone") {
                        if access.save(key) {
                            key = ""
                            agreed = false
                            message = "Key saved. Tap the waveform in Today, then Start Live to connect."
                        } else {
                            message = "Couldn’t store this key. Check the value and unlock your iPhone."
                        }
                    }
                    .disabled(!agreed || key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("saveLiveKey")
                } header: {
                    Text("Personal key")
                } footer: {
                    Text("Stored in this iPhone’s Keychain and accessible only when unlocked. Excluded from sync and log exports. Saving never opens the mic or contacts Google.")
                }
            }
            if access.configured {
                Section {
                    Label("Key saved on this iPhone", systemImage: "lock.fill")
                    Button("Forget key", role: .destructive) { removing = true }
                        .accessibilityIdentifier("forgetLiveKey")
                } footer: {
                    Text("Forget removes the local copy. Revoke a lost key in AI Studio. Keychain items can survive deleting the app.")
                }
            }
            if let message { Section { Text(message).font(.callout) } }
            Section {
                Text("Google receives live mic audio, including nearby voices, and brief tool acknowledgments. Google can retain data for abuse monitoring. Your project pays for API use. Speak in private and leave out sensitive details.")
                Text("Hearth Fit clears speech and transcripts when you stop. It never sends your workout log, Health data or rack photos. Saved setup notes and priorities are included in your local JSON log.")
                Link("Google Gemini API terms", destination: URL(string: "https://ai.google.dev/gemini-api/terms")!)
                Link("Check usage and billing", destination: URL(string: "https://aistudio.google.com/usage")!)
            } header: { Text("Privacy and billing") }
            if let priority = store.log.coachPriority {
                Section("Next workout") {
                    Text("\(priority.split.shortTitle) · \(priority.exercise.title)")
                    Button("Clear priority", role: .destructive) { _ = store.savePriority(nil) }
                }
            }
            if let notes = store.log.stationNotes, !notes.isEmpty {
                Section("Saved machines") {
                    ForEach(notes) { note in
                        VStack(alignment: .leading, spacing: 5) {
                            Text(note.exercise.title).font(.headline)
                            Text("\(gymName(note)) · \(note.station)").font(.subheadline)
                            Text("Seat \(note.seat) · \(note.grip.rawValue) grip").font(.footnote)
                            Button("Remove setup", role: .destructive) { store.save { $0.deleteStation(note.id) } }
                                .buttonStyle(.borderless)
                        }
                    }
                }
            }
        }
        .navigationTitle("Live Coach")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: phase) {
            if phase == .background { key = ""; agreed = false }
        }
        .onDisappear { key = ""; agreed = false }
        .confirmationDialog("Remove your key on this iPhone?", isPresented: $removing, titleVisibility: .visible) {
            Button("Forget on this iPhone", role: .destructive) {
                key = ""
                agreed = false
                message = access.forget() ? "Key removed. Live Coach is off." : "Couldn’t remove the key. Unlock this iPhone and retry."
            }
        }
    }

    private func gymName(_ note: StationNote) -> String {
        store.log.gyms.first(where: { $0.id == note.gymID })?.name ?? "Gym"
    }
}
