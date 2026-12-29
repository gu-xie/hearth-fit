import AVFoundation
import SwiftUI

struct CoachPlanCard: View {
    let plan: CoachPlan
    let confirm: () -> Void
    @State private var original = false

    var body: some View {
        let lineup = original ? plan.original : plan.exercises
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("Today only", tint: Brand.accent)
            Text("\(plan.originalMinutes) → \(plan.request.minutes) minutes").font(.title2.bold())
            Picker("Compare workouts", selection: $original) {
                Text("Original").tag(true)
                Text("Proposed").tag(false)
            }.pickerStyle(.segmented)
            ForEach(Array(lineup.enumerated()), id: \.element) { index, lift in
                HStack {
                    Text(String(format: "%02d", index + 1)).font(.caption.monospaced()).foregroundStyle(Brand.accent)
                    Text(lift.title).font(.subheadline.weight(.medium))
                    Spacer()
                    if plan.pins.contains(lift) { Image(systemName: "pin.fill").accessibilityLabel("Pinned") }
                    if !original, plan.lifts[index].warmups > 0 {
                        Text("\(plan.lifts[index].warmups) warm-ups").font(.caption).foregroundStyle(Brand.secondary)
                    }
                }
            }
            if !original {
                let timing = plan.timing
                Text("About \(timing.estimatedMinutes) min · \(timing.workSets) work sets · \(timing.warmups) warm-ups")
                    .font(.subheadline.weight(.medium))
                if plan.exercises.contains(where: \.heavy) {
                    Text("Heavy sets keep \(WorkoutTiming.heavyRest) seconds of rest.").font(.footnote)
                }
                Text("Review weights in Today. Your usual time and gym stay the same.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                Button("Use for today", action: confirm).buttonStyle(MainActionStyle())
                    .accessibilityIdentifier("coachApplyPlan")
            }
        }
    }
}

struct CoachPairCard: View {
    let pair: CoachPair
    let confirm: () -> Void

    var body: some View {
        let lifts = pair.before.lifts
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("While you wait", tint: Brand.accent)
            Text("Pair these lifts?").font(.title2.bold())
            ForEach([pair.first, pair.second], id: \.self) { i in
                HStack {
                    MovementThumbnail(exercise: lifts[i].exercise).scaledToFit()
                        .frame(width: 66).clipShape(Plate(cut: 6))
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(i == pair.first ? "A1" : "A2") · \(lifts[i].exercise.title)").font(.headline)
                        Text("\(lifts[i].workingSets) work sets").font(.footnote)
                    }
                }
            }
            if let next = lifts.indices.first(where: { $0 >= pair.index && $0 != pair.first && $0 != pair.second }) {
                Text("Then \(lifts[next].exercise.title)").font(.subheadline.weight(.medium))
            }
            Text("Only unstarted lifts move. Completed sets, warm-ups and the running rest timer stay in place.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            Button("Pair for now", action: confirm).buttonStyle(MainActionStyle())
        }
    }
}

struct CoachSetCard: View {
    @State var value: CoachSet
    let confirm: (CoachSet) -> Void

    var body: some View {
        let gym = value.gym
        let lift = value.position.exercise
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("Check your set", tint: Brand.accent)
            Text(lift.title).font(.title2.bold())
            if let range = gym.range(for: lift) {
                let index = range.index(atOrBelow: value.load)
                Stepper(value: Binding(get: { index }, set: { value.load = range.load(at: $0) }), in: 0...range.lastIndex) {
                    Text("\(value.load.loadLabel) \(gym.unit.rawValue)\(lift.perHand ? " each" : "")")
                }
            } else if lift.offersAddedWeight || value.load > 0 {
                Stepper(value: $value.load, in: 0...gym.addedWeightMaximum, step: gym.addedWeightStep) {
                    Text("Added \(value.load.loadLabel) \(gym.unit.rawValue)")
                }
            } else { Text("Bodyweight") }
            Stepper("\(value.reps) reps", value: $value.reps, in: 1...999)
            Text("Reps in reserve").font(.subheadline.weight(.medium))
            Picker("Reps in reserve", selection: $value.effort) {
                Text("–").tag(nil as Int?)
                ForEach(0...4, id: \.self) { number in
                    Text(number == 4 ? "4+" : "\(number)").tag(Optional(number))
                }
            }.pickerStyle(.segmented)
            Rule()
            Button("Log \(value.position.target.isWarmup ? "warm-up" : "set")") { confirm(value) }
                .buttonStyle(MainActionStyle()).accessibilityIdentifier("coachLogSet")
        }.font(.headline.monospacedDigit())
    }
}

struct CoachGuideCard: View {
    let clip: GuideClip
    @State private var player = MovementPlayer()
    @State private var whole = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase

    var body: some View {
        if let guide = MovementGuide.library[clip.exercise] {
            VStack(alignment: .leading, spacing: 10) {
                IndexLabel("Offline guide · \(guide.angles[clip.angle])", tint: Brand.accent)
                Text(clip.exercise.title).font(.headline)
                if let segment = clip.phase {
                    Picker("Playback", selection: $whole) {
                        Text(guide.phase[segment] + (clip.halfSpeed ? " · ½×" : "")).tag(false)
                        Text("Full rep · 1×").tag(true)
                    }.pickerStyle(.segmented)
                    if !whole { Text(guide.cues[segment]).font(.subheadline) }
                }
                MovementFilm(exercise: clip.exercise, player: player, angle: clip.angle, path: false, time: 0)
                    .clipShape(Plate(cut: 8))
                    .onMovementEnd(player) { player.setPlaying(false) }
                Button {
                    if player.playing { player.setPlaying(false) } else { play(guide, autoplay: true) }
                } label: {
                    Label(player.playing ? "Pause" : "Replay", systemImage: player.playing ? "pause.fill" : "play.fill")
                }.buttonStyle(MainActionStyle())
            }
            .onAppear { play(guide, autoplay: !reduceMotion) }
            .onChange(of: whole) { play(guide, autoplay: true) }
            .onChange(of: phase) { if phase != .active { player.setPlaying(false) } }
            .onDisappear { player.clear() }
        }
    }

    private func play(_ guide: MovementGuide, autoplay: Bool) {
        player.setPlaying(false)
        player.load(guide, angle: clip.angle, at: whole ? 0 : clip.start)
        player.video.currentItem?.forwardPlaybackEndTime = CMTime(seconds: whole ? guide.clock.duration : clip.end,
                                                                   preferredTimescale: 600)
        player.setHalfSpeed(!whole && clip.halfSpeed)
        player.setPlaying(autoplay)
    }
}

struct CoachWeightCard: View {
    @Environment(WorkoutStore.self) private var store
    let exercise: Exercise
    @State private var comparing: UUID?

    var body: some View {
        let gyms = store.log.gyms.filter { $0.supports(exercise) }
        let selected = comparing ?? store.log.selectedGymID
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("Planner suggestion", tint: Brand.accent)
            Text(exercise.title).font(.headline)
            if gyms.count > 1 {
                Picker("Compare gym", selection: Binding(
                    get: { selected ?? gyms[0].id }, set: { comparing = $0 }
                )) {
                    ForEach(gyms) { gym in Text(gym.name).tag(gym.id) }
                }.pickerStyle(.menu)
            }
            if let gym = gyms.first(where: { $0.id == selected }) ?? gyms.first {
                let light = (store.log.active?.plan.split ?? store.split) == .light
                Text(gym.name).font(.subheadline.weight(.medium))
                if let reason = store.log.suggestion(for: exercise, in: gym, light: light, at: store.coachDate) {
                    if let weight = reason.load {
                        Text("\(weight.loadLabel) \(gym.unit.rawValue)\(exercise.perHand ? " each" : "")")
                            .font(.title2.bold().monospacedDigit())
                    }
                    SuggestionDetail(suggestion: reason, lift: exercise)
                } else {
                    Text("No weighted suggestion for this exercise.").font(.callout)
                }
            } else { Text("This lift isn’t available at your saved gyms.") }
            Text("Based on your local log. Comparing gyms leaves your current gym and targets unchanged.")
                .font(.footnote).foregroundStyle(Brand.secondary)
        }
    }
}

struct CoachPriorityCard: View {
    @Environment(WorkoutStore.self) private var store
    let priority: CoachPriority
    let confirm: () -> Void

    var body: some View {
        let recent = priority.completion(in: store.log)
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel("Next \(priority.split.shortTitle) only", tint: Brand.accent)
            Text("Move \(priority.exercise.title) up?").font(.title2.bold())
            if recent.planned > 0 {
                Text("When it came last, you reached this lift in \(recent.finished) of \(recent.planned) recent workouts.")
            }
            Text("The planner will try it after the opener, respecting pins and equipment. The priority clears after you log work for this lift on a matching day.")
                .font(.subheadline).foregroundStyle(Brand.secondary)
            if let old = store.log.coachPriority, old != priority {
                Text("Replaces your priority for \(old.exercise.title).").font(.footnote).foregroundStyle(Brand.caution)
            }
            Button("Try next \(priority.split.shortTitle)", action: confirm).buttonStyle(MainActionStyle())
        }
    }
}

struct CoachMachineCard: View {
    @Environment(WorkoutStore.self) private var store
    @State var note: StationNote
    let confirm: (StationNote) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            IndexLabel(store.log.gym?.name ?? "This gym", tint: Brand.accent)
            Text(note.exercise.title).font(.title2.bold())
            TextField("Machine location", text: $note.station).textFieldStyle(.roundedBorder)
            Stepper("Seat \(note.seat)", value: $note.seat, in: 1...99)
            Picker("Grip", selection: $note.grip) {
                ForEach(StationNote.Grip.allCases, id: \.self) { grip in
                    Text(grip.rawValue.capitalized).tag(grip)
                }
            }.pickerStyle(.menu)
            Text("Shown before set one at this gym. This note doesn’t change your load.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            let exists = store.log.stationNotes?.contains(where: { $0.id == note.id }) == true
            Button(exists ? "Replace setup" : "Save setup") { confirm(note) }
                .buttonStyle(MainActionStyle()).disabled(!note.isValid)
        }
    }
}
