import AVFoundation
import Combine
import SwiftUI

extension MovementGuide {
    static let library: [Exercise: MovementGuide] = {
        guard let url = Bundle.main.url(forResource: "ExerciseGuides", withExtension: "json"),
            let data = try? Data(contentsOf: url)
        else { return [:] }
        return (try? catalog(from: data)) ?? [:]
    }()
}

extension MovementRoutine.Item {
    var tint: Color { Brand.color(for: id.muscle.group) }

    var prescription: String {
        guard let first = workReps.first else { return id.equipmentLabel }
        if workReps.allSatisfy({ $0 == first }) { return "\(workReps.count) × \(first) reps" }
        return "\(workReps.count) sets · \(workReps.map(String.init).joined(separator: ", ")) reps"
    }
}

extension WorkoutPlan {
    /// A superset partner's warm-ups may precede the first lift's work sets.
    var firstGuidedLift: Exercise? {
        guard let first = orderedSetSlots().first else { return nil }
        return lifts[first.lift].exercise
    }
}

struct RoutinePreview: View {
    private let routine: MovementRoutine
    private let initialPlayback: MovementPlaybackState?
    private let initialTime: Double
    private let initialHalfSpeed: Bool
    private let firstLift: Exercise
    private let onStart: (() -> Void)?
    private let onClose: ((MovementPlaybackState) -> Void)?
    @State private var player = MovementPlayer()
    @State private var tracker = MovementPlaybackTracker()
    @State private var index: Int
    @State private var alternate: Bool
    @State private var path = true
    @State private var replay: Bool
    @State private var status: String?
    @State private var reportedClose = false
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.scenePhase) private var phase
    @Environment(\.dynamicTypeSize) private var type

    init(
        routine: MovementRoutine,
        initialPlayback: MovementPlaybackState? = nil,
        firstLift: Exercise? = nil,
        onStart: (() -> Void)? = nil,
        onClose: ((MovementPlaybackState) -> Void)? = nil
    ) {
        self.routine = routine
        self.firstLift = firstLift ?? routine.items[0].id
        self.onClose = onClose
        self.onStart = onStart
        // A focused demo takes precedence. Otherwise begin a guided preview
        // on the exercise the lifter will actually perform first.
        let opening = firstLift.flatMap { first in routine.items.firstIndex { $0.id == first } }
        let initialIndex = routine.focusOne ? routine.startIndex : (opening ?? routine.startIndex)
        let matching = initialPlayback?.exercise == routine.items[initialIndex].id ? initialPlayback : nil
        self.initialPlayback = matching
        initialTime = matching?.seconds ?? 0
        initialHalfSpeed = matching?.halfSpeed ?? false
        _index = State(initialValue: initialIndex)
        _alternate = State(initialValue: matching?.angle == 1)
        _replay = State(initialValue: routine.focusOne)
    }

    private var items: [MovementRoutine.Item] { routine.items }
    private var item: MovementRoutine.Item { items[index] }
    private var guide: MovementGuide? { MovementGuide.library[item.id] }
    private var angle: Int { alternate ? 1 : 0 }
    private var multiple: Bool { items.count > 1 }

    var body: some View {
        VStack(spacing: 0) {
            header.padding(.horizontal, 18).frame(maxWidth: 960)
            GeometryReader { size in
                let wide = size.size.width >= 720 || (size.size.width > 600 && size.size.height < 440)
                let compact = size.size.height < 645 && !type.isAccessibilitySize
                if wide, !type.isAccessibilitySize {
                    let width = min(size.size.width, 960)
                    HStack(spacing: 20) {
                        film.frame(width: min(width * 0.48, max(190, (size.size.height - 48) * 1.2)))
                        ScrollView {
                            notes(compact: compact).padding(.vertical, 6)
                                .frame(minHeight: size.size.height)
                        }
                    }
                    .padding(.horizontal, 18)
                    .frame(maxWidth: 960)
                    .frame(maxWidth: .infinity)
                } else {
                    ScrollView {
                        VStack(spacing: 0) {
                            film
                            notes(compact: compact)
                        }
                        .padding(.horizontal, 18)
                        .padding(.vertical, compact ? 4 : 8)
                        .frame(maxWidth: 540)
                        .frame(maxWidth: .infinity)
                    }
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            if let onStart {
                startBar(onStart)
            }
        }
        .pageSurface()
        .onAppear {
            if let initialPlayback {
                tracker.restore(from: initialPlayback)
                if initialPlayback.autoPaused {
                    player.setPlaying(false)
                } else {
                    player.setPlaying(initialPlayback.playing ?? !reduced)
                }
            } else {
                tracker.restart()
                player.setPlaying(!reduced)
            }
            player.setActive(phase == .active)
            player.setHalfSpeed(initialHalfSpeed)
            player.load(guide, angle: angle, at: initialTime)
        }
        .onChange(of: phase) { player.setActive(phase == .active) }
        .onChange(of: reduced) {
            if reduced {
                tracker.userSetPlaying(false)
                player.setPlaying(false)
            }
        }
        .onMovementEnd(player) {
            if replay {
                if tracker.handleClipEnded() {
                    player.seek(0)
                } else {
                    player.setPlaying(false)
                    player.seek(0)
                }
            } else {
                tracker.resetForNewExercise()
                select(index + 1)
            }
        }
        .onDisappear {
            reportClose()
            player.clear()
        }
        .task(id: status) {
            guard status != nil else { return }
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { status = nil }
        }
    }

    private func startBar(_ start: @escaping () -> Void) -> some View {
        ActionBar {
            VStack(alignment: .leading, spacing: 2) {
                Text("Start with")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                Text(firstLift.title)
                    .font(.subheadline.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("previewFirstLift")
            }
        } action: {
            Button {
                guard !reportedClose else { return }
                player.setPlaying(false)
                start()
                reportClose()
                dismiss()
            } label: {
                Text("Start workout")
            }
            .accessibilityIdentifier("previewStart")
            .accessibilityHint("Start the workout with \(firstLift.title)")
        }
    }

    private var header: some View {
        HStack(spacing: 9) {
            if type.isAccessibilitySize {
                HearthSignature(scale: 0.8)
            } else {
                Image("HearthMark").resizable().scaledToFit().frame(width: 24, height: 24)
                    .foregroundStyle(Brand.accent).accessibilityHidden(true)
                routineSummary
            }
            Spacer()
            Button {
                reportClose()
                dismiss()
            } label: {
                Text("Done").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
            }
            .font(.body.weight(.semibold))
            .foregroundStyle(Brand.accent).accessibilityIdentifier("closePreview")
            .layoutPriority(1)
        }
        .padding(.vertical, 6)
    }

    private var routineSummary: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(routine.split?.rawValue ?? "Exercise preview").font(.headline)
            if let minutes = routine.minutes {
                Text("\(minutes) min · \(items.count) \(multiple ? "lifts" : "lift") · \(routine.workSets) work sets")
                    .font(.caption).foregroundStyle(Brand.secondary)
            }
        }
    }

    private var film: some View {
        let clock = guide?.clock ?? .symmetric
        return TimelineView(.animation(minimumInterval: 1.0 / Double(clock.fps), paused: !player.advancing)) { _ in
            let time = player.seconds
            VStack(spacing: 0) {
                stage(at: time)
                scrubber(at: time)
            }
        }
    }

    private func stage(at time: Double) -> some View {
        let stageTint = MovementStagePalette.tint(for: item.id.muscle.group)
        return MovementFilm(exercise: item.id, player: player, angle: angle, path: path, time: time, blend: .preview)
        .overlay(alignment: .topLeading) {
            if multiple {
                Text("Lift \(index + 1) of \(items.count)")
                    .font(.caption.weight(.bold).monospacedDigit())
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(MovementStagePalette.darkGlassFill, in: Capsule())
                    .overlay {
                        Capsule().stroke(MovementStagePalette.darkGlassStroke, lineWidth: 0.75)
                    }
                    .padding(10)
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Lift \(index + 1) of \(items.count)")
                    .accessibilityAddTraits(.isStaticText)
                    .accessibilityIdentifier("liftCount")
                    .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            }
        }
        .overlay {
            // The labeled Play control already exposes this action to VoiceOver.
            Button(action: togglePlayback) {
                Color.clear.contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHidden(true)
        }
        // The lower corners stay clear of both cameras' moving landmarks.
        .overlay(alignment: .bottom) {
            if let guide {
                HStack(spacing: 0) {
                    overlayButton(
                        "rotate.3d", "Change angle", "viewAngle",
                        on: alternate, tint: stageTint, value: guide.angles[angle]
                    ) {
                        let position = player.seconds
                        alternate.toggle()
                        player.load(guide, angle: angle, at: position)
                        status = guide.angles[angle] + " view"
                    }
                    Spacer()
                    overlayButton(
                        "point.bottomleft.forward.to.point.topright.scurvepath",
                        "Movement path", "pathToggle", on: path, tint: stageTint
                    ) {
                        path.toggle()
                        status = path ? "Path on" : "Path off"
                    }
                }.padding(4)
            }
        }
        .overlay(alignment: .topTrailing) {
            if let status {
                Text(status).font(.caption.bold())
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10).padding(.vertical, 5)
                    .background(MovementStagePalette.darkGlassFill, in: Capsule())
                    .overlay {
                        Capsule().stroke(MovementStagePalette.darkGlassStroke, lineWidth: 0.75)
                    }
                    .padding(10)
                    .dynamicTypeSize(...DynamicTypeSize.xLarge).allowsHitTesting(false)
            }
        }
        .stageViewportFrame(colorScheme: colorScheme)
    }

    private func overlayButton(
        _ symbol: String, _ name: String, _ id: String,
        on: Bool, tint: Color, value: String? = nil, action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 17, weight: .medium))
                .foregroundStyle(on ? tint : .white)
                .frame(width: 36, height: 36)
                .background(MovementStagePalette.darkGlassFill, in: Circle())
                .overlay {
                    Circle().stroke(
                        on ? tint.opacity(0.65) : MovementStagePalette.darkGlassStroke,
                        lineWidth: 0.75
                    )
                }
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityIdentifier(id)
        .accessibilityLabel(name)
        .accessibilityValue(value ?? (on ? "On" : "Off"))
    }

    private func scrubber(at time: Double) -> some View {
        let clock = guide?.clock ?? .symmetric
        let duration = clock.duration
        let label = guide.map { $0.phaseLabel(at: $0.position(at: time)) } ?? "Progress"
        return GeometryReader { geo in
            let width = geo.size.width / Double(clock.frameCount)
            HStack(spacing: 0) {
                ForEach(clock.frames.indices, id: \.self) { i in
                    let start = Double(clock.frames.prefix(i).reduce(0, +))
                    let length = Double(clock.frames[i])
                    let portion = max(0, min(1, (time * Double(clock.fps) - start) / length))
                    Plate(cut: 2).fill(Brand.raised)
                        .overlay(alignment: .leading) {
                            Plate(cut: 2).fill(item.tint)
                                .scaleEffect(x: portion, y: 1, anchor: .leading)
                        }
                        .padding(.horizontal, 2)
                        .frame(width: length * width, height: 5)
                }
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0).onChanged { value in
                    player.scrub(to: value.location.x / max(geo.size.width, 1) * duration, finished: false)
                }.onEnded { value in
                    player.scrub(to: value.location.x / max(geo.size.width, 1) * duration, finished: true)
                })
        }
        .frame(height: 44)
        .accessibilityElement()
        .accessibilityLabel("Rep progress")
        .accessibilityIdentifier("previewSeek")
        .accessibilityValue("\(label), \(Int(time / duration * 100)) percent")
        .accessibilityAdjustableAction { direction in
            player.setPlaying(false)
            player.seek(time + (direction == .increment ? 0.2 : -0.2))
        }
    }

    private func notes(compact: Bool) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if type.isAccessibilitySize {
                // Keep playback controls near the film. Both cues stay available at
                // large text sizes, so changing phases never moves a reading target.
                title
                transport.padding(.vertical, 12)
                prescription
                if let guide {
                    ForEach(guide.phase.indices, id: \.self) { i in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(guide.phase[i]).font(.subheadline.weight(.semibold)).foregroundStyle(item.tint)
                            Text(guide.cues[i]).font(.subheadline).foregroundStyle(Brand.secondary)
                        }
                        .accessibilityElement(children: .combine)
                        .padding(.vertical, 12)
                    }
                }
            } else {
                prescription
                title.padding(.vertical, compact ? 4 : 8)
                if let guide {
                    TimelineView(.animation(minimumInterval: 1.0 / 15, paused: !player.advancing)) { _ in
                        let position = guide.position(at: player.seconds)
                        HStack(alignment: .firstTextBaseline, spacing: 9) {
                            Text(guide.phaseLabel(at: position)).font(.subheadline.weight(.semibold)).foregroundStyle(item.tint)
                            Text(guide.cues[position.cue]).font(.subheadline).foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(minHeight: 44, alignment: .topLeading)
                        .contentShape(Rectangle())
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel("\(guide.phase[0]). \(guide.cues[0]) \(guide.phase[1]). \(guide.cues[1])")
                        .accessibilityAddTraits(.isStaticText)
                        .accessibilityIdentifier("previewCue")
                    }
                }
                transport.padding(.vertical, compact ? 4 : 10)
            }
            if multiple { thumbnails.padding(.top, 4) }
            footer.padding(.top, compact ? 8 : 12)
            if type.isAccessibilitySize {
                Rule().padding(.vertical, 16)
                routineSummary
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var title: some View {
        Text(item.id.title).font(.title2.bold()).tracking(-0.5)
            .accessibilityIdentifier("previewTitle")
            .accessibilityAddTraits(.isHeader)
    }

    private var prescription: some View {
        let layout =
            type.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 8))
        return VStack(alignment: .leading, spacing: 4) {
            layout {
                HStack(spacing: 8) {
                    Plate(cut: 2).fill(item.tint).frame(width: 5, height: 13)
                    IndexLabel(item.id.muscle.rawValue, tint: item.tint)
                }
                Text(item.prescription)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("previewSets")
            }
            if let unit = item.unit, let targets = item.targets, let first = targets.first,
               targets.contains(where: { $0.load > 0 }) {
                let top = targets.filter { !$0.isWarmup }.map(\.load).max() ?? 0
                let start = first.isWarmup ? "Warm up" : "Start"
                let each = item.id.perHand ? " each" : ""
                let weight = item.id.loadDisplay(first.load, unit: unit)
                let heaviest = top > first.load ? " · Top \(item.id.loadDisplay(top, unit: unit))\(each)" : ""
                Text("\(start) · \(weight)\(each) × \(first.reps)\(heaviest)")
                    .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("previewLoad")
            } else if item.unit != nil, item.targets == nil {
                Text("Choose a weight before starting.")
                    .font(.footnote).foregroundStyle(Brand.caution)
                    .accessibilityIdentifier("previewNeedsWeight")
            }
        }
    }

    private var transport: some View {
        HStack(spacing: 3) {
            Button {
                player.changeSpeed()
                status = player.halfSpeed ? "Half speed" : "Normal speed"
            } label: {
                Text(player.halfSpeed ? "0.5×" : "1×").font(.body.bold().monospacedDigit())
                    .foregroundStyle(player.halfSpeed ? Brand.accent : Brand.secondary)
                    .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Playback speed")
            .accessibilityValue(player.halfSpeed ? "Half speed" : "Normal speed")
            .accessibilityIdentifier("speedToggle")
            Spacer(minLength: 0)
            if multiple {
                Button {
                    select(index - 1)
                } label: {
                    Image(systemName: "backward.end.fill").frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("Previous lift").accessibilityIdentifier("previousPreview")
                Spacer(minLength: 0)
            }
            Button(action: togglePlayback) {
                Image(systemName: player.failed ? "arrow.clockwise" : player.playing ? "pause.fill" : "play.fill")
                    .font(.title2.bold())
                    .foregroundStyle(Brand.onAccent)
                    .frame(width: 58, height: 58).background(Brand.accent, in: Circle())
            }
            .accessibilityLabel(player.failed ? "Retry" : player.playing ? "Pause" : "Play")
            .accessibilityIdentifier("playPreview")
            Spacer(minLength: 0)
            if multiple {
                Button {
                    select(index + 1)
                } label: {
                    Image(systemName: "forward.end.fill").frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("Next lift").accessibilityIdentifier("nextPreview")
                Spacer(minLength: 0)
                Button {
                    replay.toggle()
                    tracker.restart()
                    status = replay ? "Repeat this lift" : "Play all lifts"
                } label: {
                    Image(systemName: "repeat.1").foregroundStyle(replay ? Brand.accent : Brand.secondary)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("Repeat this lift")
                .accessibilityValue(replay ? "On" : "Off")
                .accessibilityIdentifier("repeatPreview")
            } else {
                Button {
                    tracker.restart()
                    player.seek(0)
                } label: {
                    Image(systemName: "backward.end.fill").frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("Back to start of rep")
                .accessibilityIdentifier("restartPreview")
            }
        }
        .font(.title3)
        .buttonStyle(.plain)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
    }

    private var thumbnails: some View {
        ScrollViewReader { scroll in
            ScrollView(.horizontal) {
                HStack(spacing: 7) {
                    ForEach(items.indices, id: \.self) { i in
                        let clip = items[i]
                        let thumbShape = RoundedRectangle(cornerRadius: 8, style: .continuous)
                        Button {
                            select(i)
                        } label: {
                            VStack(spacing: 5) {
                                MovementThumbnail(exercise: clip.id)
                                    .aspectRatio(1.2, contentMode: .fit)
                                    .overlay(Color.black.opacity(i == index ? 0 : 0.10))
                                    .clipShape(thumbShape)
                                    .background {
                                        thumbShape.fill(MovementStagePalette.studioBackdrop)
                                            .shadow(color: MovementStagePalette.thumbnailShadow, radius: 2, x: 0, y: 1)
                                            .allowsHitTesting(false)
                                    }
                                    .overlay(
                                        thumbShape.stroke(
                                            i == index ? clip.tint : Brand.separator.opacity(0.85),
                                            lineWidth: i == index ? 2 : 0.75
                                        )
                                    )
                                Plate(cut: 2).fill(clip.tint.opacity(i == index ? 1 : 0.62)).frame(height: 4)
                            }
                            .padding(1)
                            .contentShape(Rectangle())
                        }
                        .containerRelativeFrame(.horizontal, count: 5, span: 1, spacing: 7)
                        .accessibilityIdentifier("demo.\(clip.id.rawValue)")
                        .accessibilityLabel(clip.id.title)
                        .accessibilityAddTraits(i == index ? .isSelected : [])
                    }
                }
            }
            .scrollIndicators(.hidden)
            .fixedSize(horizontal: false, vertical: true)
            .onChange(of: index, initial: true) {
                withAnimation(reduced ? nil : .easeOut(duration: 0.2)) {
                    scroll.scrollTo(index, anchor: .center)
                }
            }
        }
    }

    private var footer: some View {
        let layout =
            type.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout())
        return layout {
            if let end = routine.restUntil {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    let remaining = max(0, Int(ceil(end.timeIntervalSince(context.date))))
                    if remaining > 0 {
                        Text("Rest · \(clock(remaining)) left")
                            .foregroundStyle(Brand.accent).monospacedDigit()
                            .accessibilityIdentifier("previewRest")
                    }
                }
            } else if multiple {
                Text(replay ? "Repeating this lift" : "Next · \(items[(index + 1) % items.count].id.title)")
            } else {
                Text("Drag the progress bar to inspect a rep.")
            }
            if !type.isAccessibilitySize { Spacer(minLength: 9) }
            if routine.restUntil != nil {
                Text(replay ? "Repeating this lift" : "Playing all lifts")
            } else if let rest = item.rest {
                Text("\(clock(rest)) rest").monospacedDigit().accessibilityIdentifier("previewPlanRest")
            }
        }
        .font(.footnote)
        .foregroundStyle(Brand.secondary)
    }

    private func clock(_ duration: Int) -> String {
        String(format: "%d:%02d", duration / 60, duration % 60)
    }

    private func reportClose() {
        guard !reportedClose else { return }
        reportedClose = true
        let state = tracker.playbackState(
            exercise: item.id,
            seconds: player.seconds,
            angle: angle,
            halfSpeed: player.halfSpeed,
            playerPlaying: player.playing,
            playerFailed: player.failed
        )
        onClose?(state)
    }

    private func togglePlayback() {
        if player.failed { player.load(guide, angle: angle) }
        if !player.failed {
            let next = !player.playing
            tracker.userSetPlaying(next)
            player.setPlaying(next)
        }
    }

    private func select(_ destination: Int) {
        status = nil
        tracker.resetForNewExercise()
        index = (destination + items.count) % items.count
        player.load(guide, angle: angle)
    }
}
