import SwiftUI

struct LiveSettingsView: View {
    @Environment(LiveAccess.self) private var access
    @Environment(WorkoutStore.self) private var store
    @Environment(\.scenePhase) private var phase
    @State private var key = ""
    @State private var agreed = false
    @State private var message: String?
    @State private var removing = false
    @State private var busy = false

    private var meta: AIProviderKeyMetadata { access.metadata }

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

            if let linkNotice = access.linkNotice {
                Section {
                    Text(linkNotice)
                        .font(.callout)
                        .accessibilityIdentifier("liveVaultWinsNotice")
                }
            }

            if access.isCacheExpired {
                Section {
                    Label(VaultAIKeyConstants.expiredMessage, systemImage: "exclamationmark.triangle")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(Brand.caution)
                        .accessibilityIdentifier("liveSettingsExpiredBanner")
                }
            }

            Section {
                LabeledContent("Provider", value: meta.displayName)
                LabeledContent("Status", value: statusLabel)
                if meta.configured, let last4 = meta.last4, !last4.isEmpty {
                    LabeledContent("Key ending", value: "••••\(last4)")
                }
                if let updatedAt = meta.updatedAt {
                    LabeledContent("Updated", value: updatedAt.formatted(date: .abbreviated, time: .shortened))
                }
            } header: {
                Text("AI provider key")
            } footer: {
                if access.isPaired {
                    Text("Your Mac vault is the source of truth. This iPhone keeps an encrypted, device-only cache refreshed on each sync and valid for 7 days offline.")
                } else {
                    Text("Offline mode keeps the key locally in this iPhone’s Keychain. Linking to your Mac vault later syncs it over end-to-end encryption.")
                }
            }

            if store.log.strengthProfile?.age != .under18 {
                Section {
                    SecureField("Gemini API key", text: $key)
                        .privacySensitive().textInputAutocapitalization(.never)
                        .autocorrectionDisabled().submitLabel(.done)
                        .accessibilityIdentifier("liveAPIKey")
                    Toggle("I’m 18 or older, use my own paid project and agree to send audio to Google when I start Live.", isOn: $agreed)
                        .font(.subheadline)
                        .accessibilityIdentifier("liveConsent")
                    Button(saveButtonTitle) {
                        let submitted = key
                        key = ""
                        agreed = false
                        busy = true
                        Task {
                            let ok = await access.saveKey(submitted)
                            busy = false
                            if ok {
                                message = access.isPaired
                                    ? "Key saved to your Mac vault. Tap the waveform in Today, then Start Live to connect."
                                    : "Key saved. Tap the waveform in Today, then Start Live to connect."
                            } else {
                                message = access.lastError ?? "Couldn’t store this key. Check the value and unlock your iPhone."
                            }
                        }
                    }
                    .disabled(busy || !agreed || key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("saveLiveKey")
                } header: {
                    Text(access.isPaired ? "Vault key" : "Personal key")
                } footer: {
                    Text(access.isPaired
                         ? "Encrypted end-to-end to your Mac vault and cached on this iPhone when unlocked. Excluded from backups, iCloud replica and exports. Saving never opens the mic or contacts Google."
                         : "Stored in this iPhone’s Keychain and accessible only when unlocked. Excluded from sync and log exports. Saving never opens the mic or contacts Google.")
                }
            }

            if meta.configured {
                Section {
                    Label(
                        access.isPaired ? "Cached from your Mac vault" : "Key saved on this iPhone",
                        systemImage: "lock.fill"
                    )
                    Button("Forget key", role: .destructive) { removing = true }
                        .disabled(busy)
                        .accessibilityIdentifier("forgetLiveKey")
                } footer: {
                    Text(access.isPaired
                         ? "Removing deletes the key from your Mac vault and clears every paired phone’s cache on its next sync. Revoke a lost key in AI Studio."
                         : "Forget removes the local copy. Revoke a lost key in AI Studio. Keychain items can survive deleting the app.")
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
        .task {
            access.refresh()
            await access.syncIfPaired()
        }
        .onChange(of: phase) {
            if phase == .background { key = ""; agreed = false }
        }
        .onDisappear { key = ""; agreed = false }
        .confirmationDialog(
            access.isPaired ? "Remove your key from your Mac vault?" : "Remove your key on this iPhone?",
            isPresented: $removing,
            titleVisibility: .visible
        ) {
            Button(access.isPaired ? "Remove from Mac vault" : "Forget on this iPhone", role: .destructive) {
                key = ""
                agreed = false
                busy = true
                Task {
                    let ok = await access.forgetKey()
                    busy = false
                    message = ok
                        ? "Key removed. Live Coach is off."
                        : (access.lastError ?? "Couldn’t remove the key. Unlock this iPhone and retry.")
                }
            }
        }
    }

    private var statusLabel: String {
        if access.isCacheExpired {
            return "Expired"
        }
        return meta.configured ? "Set" : "Not set"
    }

    private var saveButtonTitle: String {
        if meta.configured {
            return "Replace key"
        }
        return access.isPaired ? "Save key to Mac vault" : "Save key on this iPhone"
    }

    private func gymName(_ note: StationNote) -> String {
        store.log.gyms.first(where: { $0.id == note.gymID })?.name ?? "Gym"
    }
}
