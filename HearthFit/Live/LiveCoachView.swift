import AVFoundation
import Combine
import SwiftUI

struct LiveCoachButton: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var access
    @State private var presented = false
    var recap: Split?
    var edited: (SetPosition, SetTarget)?

    var body: some View {
        if access.hasKeyOrExpiredCache, store.log.strengthProfile?.age != .under18 {
            Button { presented = true } label: {
                Image(systemName: "waveform")
                    .font(.body.weight(.semibold)).foregroundStyle(Brand.accent)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Live Coach")
            .accessibilityHint("Opens voice controls with the microphone off")
            .accessibilityIdentifier("openLiveCoach")
            .sheet(isPresented: $presented) {
                LiveCoachView(store: store, recap: recap, edited: edited)
            }
        }
    }
}

struct LiveCoachView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(LiveAccess.self) private var access
    @State private var live: LiveConversation
    @State private var draftLocked = false
    private var review: CoachReview { live.review }
    private var store: WorkoutStore { review.store }

    init(store: WorkoutStore, recap: Split?, edited: (SetPosition, SetTarget)?) {
        let review = CoachReview(store: store, recap: recap, edited: edited, guide: { MovementGuide.library[$0] })
        _live = State(initialValue: LiveConversation(review: review))
    }

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        context.id("context")
                        if access.isCacheExpired {
                            Label(VaultAIKeyConstants.expiredMessage, systemImage: "exclamationmark.triangle")
                                .font(.callout.weight(.medium))
                                .foregroundStyle(Brand.caution)
                                .accessibilityIdentifier("liveCacheExpiredBanner")
                        }
                        if !live.heard.isEmpty || !live.reply.isEmpty { conversation }
                        if let failure = live.failure {
                            Label(failure.localizedDescription, systemImage: "exclamationmark.circle")
                                .font(.callout).foregroundStyle(Brand.caution)
                            if failure == .permission, let url = URL(string: UIApplication.openSettingsURLString) {
                                Link("Open iPhone Settings", destination: url)
                            }
                        }
                        if let notice = review.notice {
                            Text(notice).font(.callout.weight(.medium)).accessibilityIdentifier("coachNotice")
                        }
                        if let proposal = review.proposal {
                            proposalView(proposal)
                                .id(proposal.id)
                                .panel(padding: 16)
                            Button("Dismiss card") { review.discard() }
                                .frame(minHeight: 44)
                        } else {
                            if review.canUndo {
                                Button { review.undo() } label: {
                                    Label("Undo last change", systemImage: "arrow.uturn.backward")
                                }.frame(minHeight: 44).accessibilityIdentifier("coachUndo")
                            }
                            shortcuts
                        }
                    }
                    .padding(18)
                    .frame(maxWidth: 620, alignment: .leading)
                    .frame(maxWidth: .infinity)
                }
                .onChange(of: review.proposal?.id) { proxy.scrollTo("context", anchor: .top) }
            }
            .pageSurface()
            .safeAreaInset(edge: .bottom, spacing: 0) { controls }
            .navigationTitle("Live Coach")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { live.stop(); dismiss() }
                }
            }
        }
        .onAppear {
            if store.log.active == nil, !draftLocked { store.beginDraftSheet(); draftLocked = true }
        }
        .onDisappear {
            live.stop()
            if draftLocked { store.endDraftSheet(); draftLocked = false }
        }
        .onChange(of: phase) {
            if phase == .background || (phase == .inactive && live.state != .permission) { live.stop() }
        }
        .onChange(of: access.hasKeyOrExpiredCache) {
            if !access.hasKeyOrExpiredCache { live.stop(); dismiss() }
        }
        .onChange(of: access.isCacheExpired) {
            if access.isCacheExpired { live.stop(.vaultCacheExpired) }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: RunLoop.main)) { _ in
            if live.running { live.stop(.interrupted) }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
            .receive(on: RunLoop.main)) { note in
            guard live.state == .listening,
                  let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: raw) else { return }
            if reason == .oldDeviceUnavailable || reason == .newDeviceAvailable || reason == .noSuitableRouteForCategory {
                live.stop(.interrupted)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.mediaServicesWereResetNotification)
            .receive(on: RunLoop.main)) { _ in
            if live.running { live.stop(.interrupted) }
        }
    }

    @ViewBuilder private var context: some View {
        if let active = store.log.active, let next = active.next {
            let target = review.displayedTarget(for: next)
            HStack(spacing: 12) {
                MovementThumbnail(exercise: next.exercise).scaledToFit().frame(width: 66)
                    .clipShape(Plate(cut: 6))
                VStack(alignment: .leading, spacing: 4) {
                    IndexLabel(next.target.isWarmup ? "Warm-up" : "Next set", tint: Brand.accent)
                    Text(next.exercise.title).font(.headline)
                    let load = target.load > 0 ? "\(target.load.loadLabel) \(active.plan.gym.unit.rawValue) × " : ""
                    Text("\(load)\(target.reps) reps").font(.callout.monospacedDigit())
                }
                Spacer(minLength: 0)
            }
        } else {
            IndexLabel(review.recap.map { "\($0.shortTitle) recap" } ?? "Today · \(store.split.shortTitle)", tint: Brand.accent)
        }
    }

    private var conversation: some View {
        VStack(alignment: .leading, spacing: 5) {
            if !live.heard.isEmpty { Text(verbatim: live.heard).font(.headline) }
            if !live.reply.isEmpty {
                Text(verbatim: "Gemini · " + live.reply).font(.subheadline).foregroundStyle(Brand.secondary)
            }
        }.privacySensitive()
    }

    private var micTitle: String {
        switch live.state {
        case .off: "Mic off"
        case .permission: "Waiting for permission"
        case .connecting: "Connecting · Mic off"
        case .listening: "Mic on · Google Gemini"
        }
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 8) {
            Rule()
            if let rest = store.log.active?.restUntil, rest > .now {
                HStack {
                    IndexLabel("Rest", tint: Brand.success)
                    Text(timerInterval: Date.now...max(.now, rest), countsDown: true)
                        .monospacedDigit().font(.headline).foregroundStyle(Brand.success)
                        .accessibilityIdentifier("liveRestTimer")
                    Spacer()
                    Button("+15 s") { _ = store.adjustRest(by: 15) }
                    Button("Skip") { _ = store.skipRest() }.padding(.leading, 10)
                }.padding(.horizontal, 18)
            }
            if !live.running {
                Text("Start sends mic audio, including nearby voices, to Google using your paid key. Speak privately. Check each draft before saving.")
                    .font(.footnote).foregroundStyle(Brand.secondary).padding(.horizontal, 18)
            }
            HStack(spacing: 10) {
                Label(micTitle, systemImage: live.state == .listening ? "mic.fill" : "mic.slash")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(live.state == .listening ? Brand.danger : Brand.secondary)
                    .accessibilityIdentifier("liveMicState")
                Spacer(minLength: 0)
                if live.running {
                    Button { live.stop() } label: {
                        Label(live.state == .listening ? "Stop Live" : "Cancel", systemImage: "stop.fill")
                            .font(.subheadline.bold()).frame(minHeight: 46).padding(.horizontal, 14)
                            .background(Brand.danger.opacity(0.14), in: Plate(cut: 8))
                    }.foregroundStyle(Brand.danger).accessibilityIdentifier("stopLive")
                } else {
                    Button {
                        if access.isCacheExpired {
                            live.stop(.vaultCacheExpired)
                        } else {
                            live.start(access: access)
                        }
                    } label: {
                        Label("Start Live", systemImage: "waveform")
                    }
                    .buttonStyle(MainActionStyle())
                    .disabled(access.isCacheExpired)
                    .accessibilityIdentifier("startLive")
                }
            }.padding(.horizontal, 18).padding(.bottom, 7)
        }.background(Brand.canvas)
    }

    private var shortcuts: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionHeading(live.running ? "Try saying" : "Try by voice or tap")
            if let next = store.log.active?.next {
                let reps = review.displayedTarget(for: next).reps
                shortcut("Draft \(reps) reps", "plus.circle", .draftSet(nil, nil, nil, reps, nil))
                shortcut("Show this rep at half speed", "play.rectangle", .guide(nil, phase: nil, angle: nil, halfSpeed: true))
                shortcut("Pair two lifts at the cable", "arrow.triangle.swap", .pair(.cable))
                shortcut("Why this weight?", "scalemass", .explain(nil))
                if store.log.active?.restUntil != nil {
                    shortcut("Add 15 seconds to rest", "timer", .rest(15))
                }
            } else if let recap = review.recap {
                if let last = store.completedSummarySession?.plan.lifts.last?.exercise {
                    shortcut("Move \(last.title) up next time", "arrow.up", .prioritize(last, recap))
                }
                Text("You can name any eligible exercise to bring it forward once.").font(.subheadline)
            } else {
                shortcut("I have 20 minutes today", "clock", .reshape(.init(minutes: 20)))
                shortcut("Review a hotel dumbbell rack", "photo", .rack([], nil))
                shortcut("Explain the first weight", "scalemass", .explain(nil))
                shortcut("Show the first exercise", "play.rectangle", .guide(nil, phase: nil, angle: nil, halfSpeed: false))
            }
            Text("For a machine, say its name, location, seat number and grip. To correct a set, repeat the numbers before tapping Log.")
                .font(.footnote).foregroundStyle(Brand.secondary)
        }
    }

    private func shortcut(_ text: String, _ symbol: String, _ command: CoachCommand) -> some View {
        Button { review.propose(command) } label: {
            HStack {
                Label(text, systemImage: symbol).multilineTextAlignment(.leading)
                Spacer()
                Image(systemName: "chevron.right").font(.caption)
            }.frame(minHeight: 44).panel(padding: 9)
        }.buttonStyle(.plain)
    }

    @ViewBuilder private func proposalView(_ proposal: CoachReview.Proposal) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            switch proposal.item {
            case let .plan(plan):
                CoachPlanCard(plan: plan) { review.confirm(proposal.id) }
            case let .pair(pair):
                CoachPairCard(pair: pair) { review.confirm(proposal.id) }
            case let .set(draft):
                CoachSetCard(value: draft) { review.confirm(proposal.id, set: $0) }
            case let .guide(clip):
                CoachGuideCard(clip: clip)
            case let .weight(exercise):
                CoachWeightCard(exercise: exercise)
            case let .priority(priority):
                CoachPriorityCard(priority: priority) { review.confirm(proposal.id) }
            case let .machine(note):
                CoachMachineCard(note: note) { review.confirm(proposal.id, machine: $0) }
            case let .rack(labels, unit):
                CoachRackCard(labels: labels, unit: unit, stop: { live.stop() }) { draft in
                    live.stop()
                    if review.confirm(proposal.id, travel: draft) { dismiss() }
                }
            case let .rest(_, _, _, seconds):
                Text(seconds == 0 ? "Skip this rest?" : "Adjust rest by \(seconds > 0 ? "+" : "")\(seconds) seconds?")
                    .font(.headline)
                Button("Confirm rest change") { review.confirm(proposal.id) }.buttonStyle(MainActionStyle())
            }
        }
    }
}
