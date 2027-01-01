import SwiftUI
import UIKit

struct ActiveWorkoutView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let session: TrainingSession
    @State private var confirmEnd = false
    @State private var editor: SetEdit?
    @State private var showingPlan = false
    @State private var swapTarget: Exercise?
    @State private var preview: MovementRoutine?
    @State private var previewPlayback: MovementPlaybackState?
    @State private var pendingPlayback: MovementPlaybackState?
    @State private var adjustment: SetAdjustment?
    @State private var viewportSize: CGSize = .zero
    @State private var pageHeight: CGFloat = 0

    private func target(_ position: SetPosition) -> SetTarget {
        adjustment?.target(for: position) ?? position.target
    }

    private func savePendingAdjustment() {
        // Persist an interrupted wheel edit once, without writing the whole
        // training log for every tick of a moving wheel.
        guard editor == nil, let adjustment, let position = session.next, adjustment.matches(position),
              store.log.active?.next == position else { return }
        let set = adjustment.target(for: position)
        if store.save({ try $0.prepareNext(position, load: set.load, reps: set.reps) }) {
            self.adjustment = nil
        }
    }

    var body: some View {
        ScrollViewReader { scroll in
            workout
                .modifier(WorkoutScreenAwakeModifier())
                .onChange(of: session.next?.lift) { _, _ in
                    withAnimation(reduceMotion ? nil : .easeOut(duration: 0.22)) {
                        scroll.scrollTo("activeTop", anchor: .top)
                    }
                }
        }
    }

    private var compact: Bool {
        viewportSize.height > 0 && viewportSize.height <= 720 && viewportSize.width < 720 && type <= .xxLarge
    }

    private var workout: some View {
        let wide = viewportSize.width >= 720 && type <= .xxLarge
        let isResting = session.next != nil && session.restUntil != nil
        let page = TrainingPage(spacing: compact ? 5 : 10) { columns in
            activeHeader
            if let issue = store.restExpiryIssue {
                Text(issue).font(.subheadline).accessibilityIdentifier("rest.expiryIssue")
            }
            if let position = session.next {
                let lift = session.plan.lifts[position.lift]
                let set = target(position)
                columns {
                    activeLeading(lift: lift, position: position, wide: wide)
                    activeTrailing(lift: lift, set: set, position: position, wide: wide)
                }
            } else {
                completion
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.28), value: session.next == nil)
        // Keep the scroll viewport above the dock. During rest the dock can
        // occupy most of a folded screen, especially at larger text sizes.
        return VStack(spacing: 0) {
            page
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { pageHeight = $0 }
            VStack(spacing: 0) {
                if let position = session.next, let until = session.restUntil {
                    let lift = session.plan.lifts[position.lift]
                    let set = target(position)
                    RestingCard(
                        startedAt: session.restStartedAt ?? session.completed.last?.loggedAt,
                        until: until,
                        viewportHeight: viewportSize.height,
                        wide: wide,
                        nextTitle: lift.exercise.title,
                        nextDetail: type.isAccessibilitySize && set.load == 0
                            ? set.description(unit: session.plan.gym.unit)
                            : set.description(for: lift.exercise, unit: session.plan.gym.unit),
                        nextSet: setLabel(lift, set, position),
                        barbellPrep: session.barbellPreparation(to: set.load),
                        prepare: {
                            editor = SetEdit(action: .prepare(position, set), label: setLabel(lift, set, position))
                        },
                        adjust: { delta in store.adjustRest(by: delta) },
                        skip: { store.skipRest() }
                    )
                }
                ActionBar {
                    if isResting, let last = session.completed.last {
                        lastSetButton(last, compact: true)
                    } else if let position = session.next {
                        let lift = session.plan.lifts[position.lift]
                        let next = target(position)
                        let detail = next.description(for: lift.exercise, unit: session.plan.gym.unit)
                        Text(detail)
                            .monospacedDigit()
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("currentTarget")
                    } else {
                        Text(session.plan.gym.name).font(.footnote)
                    }
                } action: {
                    if let position = session.next {
                        let lift = session.plan.lifts[position.lift]
                        let set = target(position)
                        Group {
                            if isResting {
                                Button {
                                    store.save { try $0.record(position, load: set.load, reps: set.reps) }
                                } label: {
                                    Text("Log next set")
                                        .frame(minWidth: 100)
                                }
                                .buttonStyle(SoftActionStyle())
                            } else {
                                Button {
                                    store.save { try $0.record(position, load: set.load, reps: set.reps) }
                                } label: {
                                    Label("Log set", systemImage: "checkmark")
                                        .frame(minWidth: 100)
                                }
                            }
                        }
                        .accessibilityValue(set.description(for: lift.exercise, unit: session.plan.gym.unit))
                        .accessibilityIdentifier("logSet")
                    } else {
                        Button("Finish workout") { store.end(showSummary: false) }
                            .accessibilityIdentifier("finish")
                    }
                }
            }
        }
        .background { Brand.canvas.ignoresSafeArea() }
        .onGeometryChange(for: CGSize.self) { $0.size } action: { viewportSize = $0 }
        .fullScreenCover(item: $preview) { routine in
            RoutinePreview(routine: routine, initialPlayback: previewPlayback, onClose: { state in
                previewPlayback = nil
                if let position = session.next, state.exercise == session.plan.lifts[position.lift].exercise {
                    pendingPlayback = state
                }
            })
        }
        .sheet(isPresented: $showingPlan) {
            ActivePlanSheet()
        }
        .sheet(item: $swapTarget) { exercise in
            ActiveLiftPickerSheet(
                gym: session.plan.gym,
                light: session.plan.split == .light,
                replacing: exercise
            )
        }
        // Keep the editor mounted if a rest expires while the sheet is open.
        .sheet(item: $editor) { edit in
            EditSetView(edit: edit, gym: session.plan.gym) { adjustment = nil }
        }
        .onChange(of: session.next) { _, next in
            if adjustment?.matches(next) == false { adjustment = nil }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in
            savePendingAdjustment()
        }
        .onDisappear { savePendingAdjustment() }
        .sensoryFeedback(.success, trigger: session.completed.count) { previous, current in current > previous }
        .confirmationDialog("End workout?", isPresented: $confirmEnd, titleVisibility: .visible) {
            if session.completed.isEmpty {
                Button("Discard empty workout", role: .destructive) { store.end(showSummary: false) }
            } else {
                Button("Save logged sets") { store.end(showSummary: true) }
            }
            Button("Keep training", role: .cancel) {}
        } message: {
            Text(endMessage)
        }
    }

    private var activeHeader: some View {
        VStack(alignment: .leading, spacing: compact ? 3 : 10) {
            controls.id("activeTop")
            progress
            if let next = session.next, next.set == 0 {
                ForEach(store.log.notes(for: next.exercise)) { note in
                    Label("\(note.station) · Seat \(note.seat) · \(note.grip.rawValue) grip", systemImage: "bookmark")
                        .font(.footnote.weight(.medium)).foregroundStyle(Brand.accent)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if store.fitnessReminder && session.completed.isEmpty {
                Label("Start Strength Training in Fitness or Workout on your Apple Watch.", systemImage: "applewatch")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.accent)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("fitnessReminder")
            }
        }
    }

    private func stageWidth(for position: SetPosition, wide: Bool) -> CGFloat {
        let maximum: CGFloat = wide ? 460 : 378
        guard pageHeight > 0, type <= .xxLarge else { return maximum }
        let paired = session.plan.supersetRoundLabel(at: position) != nil
        if session.restUntil != nil {
            // Leave room for the movement cue above the timer. Plate
            // changes and longer next targets already reduce pageHeight.
            var reserved: CGFloat = compact ? 118 : 158
            if paired { reserved += 32 }
            if type > .large { reserved += 38 }
            return min(maximum, max(172, (pageHeight - reserved) * 1.2))
        }
        guard !wide, compact || !session.completed.isEmpty else { return maximum }
        // The folded display keeps the full 6:5 demo. Budget for the controls,
        // coaching text and the last logged set before sizing it.
        var reserved: CGFloat = compact ? 289 : 324
        if position.exercise.gear.contains(.barbell) { reserved += compact ? 32 : 40 }
        if !session.completed.isEmpty { reserved += compact ? 29 : 48 }
        if paired { reserved += 32 }
        if store.fitnessReminder && session.completed.isEmpty { reserved += 40 }
        if type > .large { reserved += 42 }
        return min(maximum, max(224, (pageHeight - reserved) * 1.2))
    }

    // At accessibility sizes the timer can leave room for only the header.
    // Keep the next exercise in view even when the demo needs a scroll.
    private var restingExercise: Exercise? {
        guard type.isAccessibilitySize, session.restUntil != nil else { return nil }
        return session.next?.exercise
    }

    @ViewBuilder
    private func liftTitle(_ exercise: Exercise, number: Int) -> some View {
        Text("\(number). \(exercise.title)")
            .font(compact ? .headline : .title2.bold()).tracking(-0.6)
            .foregroundStyle(Brand.text)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityLabel("Exercise \(number) of \(session.plan.lifts.count), \(exercise.title)")
            .accessibilityAddTraits(.isHeader)
        Text(exercise.equipmentLabel + " · " + exercise.muscle.rawValue)
            .font(.footnote.weight(.medium))
            .foregroundStyle(Brand.text)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func activeLeading(lift: PlannedLift, position: SetPosition, wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: compact ? 6 : 12) {
            if restingExercise == nil {
                HStack(alignment: .center, spacing: 8) {
                    ViewThatFits(in: .horizontal) {
                        if compact {
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                liftTitle(lift.exercise, number: position.lift + 1)
                            }
                            .fixedSize(horizontal: true, vertical: false)
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            liftTitle(lift.exercise, number: position.lift + 1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if session.canSwapLift(at: position.lift),
                       !store.eligibleActiveReplacements(for: lift.exercise).isEmpty {
                        Button {
                            swapTarget = lift.exercise
                        } label: {
                            Text("Swap")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Brand.accent)
                                .padding(.horizontal, 10)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .fixedSize()
                        .accessibilityLabel("Swap \(lift.exercise.title)")
                        .accessibilityIdentifier("active.swap")
                    }
                }
            }
            if let roundLabel = session.plan.supersetRoundLabel(at: position) {
                let partnerTitle = session.plan.supersetPartner(of: position.lift)
                    .map { session.plan.lifts[$0].exercise.title }
                HStack(spacing: 6) {
                    Image(systemName: "link")
                        .font(.caption.bold())
                        .accessibilityHidden(true)
                    Text(partnerTitle.map { "\(roundLabel) · with \($0)" } ?? roundLabel)
                        .font(.caption.weight(.semibold))
                }
                .foregroundStyle(Brand.onAccent)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(Brand.accent, in: Plate(cut: 5))
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isStaticText)
                .accessibilityIdentifier("supersetRoundBadge")
            }
            ActiveMovement(
                exercise: lift.exercise,
                covered: preview != nil || editor != nil || confirmEnd || showingPlan || swapTarget != nil,
                syncedPlayback: $pendingPlayback,
                maxStageWidth: stageWidth(for: position, wide: wide)
            ) { playback in
                let plan = session.plan
                previewPlayback = playback
                preview = MovementRoutine(lifts: plan.lifts, split: plan.split, minutes: plan.minutes,
                                          focus: lift.exercise, restUntil: session.restUntil, unit: plan.gym.unit)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func activeTrailing(lift: PlannedLift, set: SetTarget, position: SetPosition, wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: compact ? 4 : 10) {
            // During rest the pinned target already shows the plate change.
            // At accessibility sizes the timer uses a shorter target instead.
            if session.restUntil == nil || type.isAccessibilitySize,
               let prep = session.barbellPreparation(to: set.load) {
                LoadChange(cue: prep.change, breakdown: prep.breakdown)
            }
            entry(lift, set, position)
            if session.restUntil == nil, let last = session.completed.last {
                lastSetButton(last)
            }
            if let last = store.log.previousWorkSet(for: session) {
                previous(last, set, position)
            }
            Rule()
            SetDiagram(sets: actuals(lift, position), unit: session.plan.gym.unit,
                       completed: loggedSets(for: lift).count, active: true,
                       tint: Brand.color(for: lift.exercise.muscle.group),
                       exercise: lift.exercise)
            if wide {
                upNextCard(after: position)
            } else {
                Rule()
                if let nextLift = nextDifferentLift(after: position) {
                    Label("Next lift · \(nextLift.title)", systemImage: "arrow.turn.down.right")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var endMessage: String {
        let text = session.completed.isEmpty ? "No sets have been logged." : "Keep your completed sets and skip the rest."
        return store.fitnessReminder ? text + " If you started a Fitness workout, end it there too." : text
    }

    private var completion: some View {
        VStack(alignment: .leading, spacing: 15) {
            Label("All sets logged", systemImage: "checkmark.circle.fill")
                .font(.title2.bold()).foregroundStyle(Brand.success)
            if let last = session.completed.last { lastSetButton(last) }
            SessionRecapCard(session: session, recap: store.recap(for: session))
            if !session.completed.isEmpty {
                WorkoutExportActions(session: session)
            }
            if session.plan.isReplay != true, session.plan.split.method == store.log.method,
               store.log.method.days.count > 1 {
                Label("Up next · \(store.log.method.after(session.plan.split).shortTitle)", systemImage: "arrow.right")
                    .font(.subheadline.weight(.medium)).foregroundStyle(Brand.accent)
            }
            if store.fitnessReminder {
                Label("End your Fitness workout, then rate the session in Journal.", systemImage: "applewatch")
                    .font(.subheadline.weight(.medium)).foregroundStyle(Brand.accent)
            }
            Text("Rate lifts for future workouts. Tap again to clear.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            ForEach(session.plan.lifts) { lift in
                Rule()
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                    : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(lift.exercise.title).font(.subheadline.weight(.semibold))
                        Text("\(lift.workingSets) \(lift.workingSets == 1 ? "work set" : "work sets")").font(.footnote).foregroundStyle(Brand.secondary)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    RatingControls(exercise: lift.exercise,
                                   current: store.log.preferences[lift.exercise] ?? .neutral) { preference in
                        store.setPreference(preference, for: lift.exercise, keepOrder: true)
                    }
                }
            }
        }.padding(.top, 15)
    }

    private var sessionProgress: some View {
        Text("\(session.completed.count) of \(session.plan.totalSets) sets")
            .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
            .contentTransition(reduceMotion ? .identity : .numericText())
            .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: session.completed.count)
            .accessibilityIdentifier("sessionProgress")
    }

    private var controls: some View {
        let stacked = type.isAccessibilitySize || (liveAccess.configured && (viewportSize.width < 380 || type > .large))
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(spacing: 9))
        return layout {
            HStack(spacing: 8) {
                if liveAccess.configured, store.log.strengthProfile?.age != .under18 {
                    LiveCoachButton(edited: session.next.map { ($0, target($0)) })
                } else {
                    Image("HearthMark").resizable().scaledToFit().frame(width: 22, height: 22)
                        .foregroundStyle(Brand.accent).accessibilityHidden(true)
                }
                if let exercise = restingExercise {
                    Text(exercise.title)
                        .font(.subheadline.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityValue("\(session.plan.split.rawValue) · \(exercise.equipmentLabel) · \(exercise.muscle.rawValue)")
                        .accessibilityIdentifier("restExercise")
                } else {
                    Text(session.plan.split.rawValue).font(.subheadline.weight(.semibold))
                }
                if stacked {
                    Spacer(minLength: 0)
                    if !type.isAccessibilitySize { sessionProgress }
                }
            }
            if type.isAccessibilitySize { sessionProgress }
            HStack(spacing: type.isAccessibilitySize ? 18 : 9) {
                if !stacked { sessionProgress }
                Spacer(minLength: 0)
                if !session.completed.isEmpty {
                    Button { store.save { try $0.undo() } } label: {
                        Image(systemName: "arrow.uturn.backward")
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }.accessibilityLabel("Undo last set")
                }
                if session.next != nil {
                    if let exercise = restingExercise,
                       let position = session.next,
                       session.canSwapLift(at: position.lift),
                       !store.eligibleActiveReplacements(for: exercise).isEmpty {
                        Button { swapTarget = exercise } label: {
                            Text("Swap")
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .accessibilityLabel("Swap \(exercise.title)")
                        .accessibilityIdentifier("active.swap")
                    }
                    Button { showingPlan = true } label: {
                        Text("Plan")
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .accessibilityIdentifier("activePlanEditor")
                    Button { confirmEnd = true } label: {
                        Text("End")
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .font(.subheadline.weight(.semibold))
                    .accessibilityIdentifier("end")
                }
            }
        }.frame(minHeight: 44)
    }

    private var progress: some View {
        HStack(spacing: 6) {
            ForEach(Array(session.plan.lifts.enumerated()), id: \.element.id) { _, lift in
                let logged = loggedSets(for: lift).count
                Plate(cut: 2).fill(Brand.separator)
                    .overlay(alignment: .leading) {
                        Plate(cut: 2).fill(Brand.color(for: lift.exercise.muscle.group))
                            .scaleEffect(x: CGFloat(logged) / CGFloat(max(1, lift.sets.count)), y: 1, anchor: .leading)
                            .animation(reduceMotion ? nil : .spring(duration: 0.34, bounce: 0.08), value: logged)
                    }
                    .frame(height: 5)
            }
        }
        .padding(.top, type.isAccessibilitySize ? 0 : -7)
        .accessibilityHidden(true)
    }

    private func loggedSets(for lift: PlannedLift) -> [LoggedSet] {
        session.completed.filter { $0.exercise == lift.exercise }
    }

    private func upcomingLiftIndices(after position: SetPosition, limit: Int = 3) -> [Int] {
        let slots = session.plan.orderedSetSlots()
        let start = session.completed.count + 1
        guard start < slots.count else { return [] }
        var seen: Set<Int> = [position.lift]
        var result: [Int] = []
        for slot in slots[start...] {
            guard !seen.contains(slot.lift) else { continue }
            seen.insert(slot.lift)
            result.append(slot.lift)
            if result.count == limit { break }
        }
        return result
    }

    @ViewBuilder
    private func upNextCard(after position: SetPosition) -> some View {
        let upcoming = upcomingLiftIndices(after: position)
        if !upcoming.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    IndexLabel("Up next", tint: Brand.secondary)
                    Spacer(minLength: 0)
                    Button("Plan") { showingPlan = true }
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .frame(minWidth: 44, minHeight: 32)
                        .contentShape(Rectangle())
                }
                VStack(spacing: 0) {
                    ForEach(Array(upcoming.enumerated()), id: \.element) { offset, liftIndex in
                        let upcomingLift = session.plan.lifts[liftIndex]
                        let tint = Brand.color(for: upcomingLift.exercise.muscle.group)
                        let isSuperset = session.plan.supersetPartner(of: liftIndex) != nil
                        if offset > 0 { Rule() }
                        HStack(spacing: 10) {
                            IndexLabel(String(format: "%02d", liftIndex + 1), tint: tint)
                            VStack(alignment: .leading, spacing: 2) {
                                HStack(spacing: 5) {
                                    Text(upcomingLift.exercise.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                        .lineLimit(1)
                                    if isSuperset {
                                        Image(systemName: "link")
                                            .font(.caption2.bold())
                                            .foregroundStyle(Brand.accent)
                                            .accessibilityLabel("Superset")
                                    }
                                }
                                Text("\(upcomingLift.workingSets) work \(upcomingLift.workingSets == 1 ? "set" : "sets") · \(upcomingLift.exercise.muscle.rawValue)")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                            }
                            Spacer(minLength: 0)
                        }
                        .padding(.vertical, 7)
                    }
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.surface, in: Plate(cut: 10))
        }
    }

    private func nextDifferentLift(after position: SetPosition) -> Exercise? {
        let slots = session.plan.orderedSetSlots()
        let start = session.completed.count + 1
        guard start < slots.count else { return nil }
        let current = session.plan.lifts[position.lift].exercise
        return slots[start...].map { session.plan.lifts[$0.lift].exercise }.first { $0 != current }
    }

    private func actuals(_ lift: PlannedLift, _ position: SetPosition) -> [SetTarget] {
        let completedForLift = loggedSets(for: lift)
        return lift.sets.indices.map { i in
            if i < completedForLift.count { return completedForLift[i].actual }
            return i == position.set ? target(position) : session.effectiveTarget(lift: position.lift, set: i)
        }
    }

    private func previous(_ last: PriorSet, _ set: SetTarget, _ position: SetPosition) -> some View {
        let date = last.date.formatted(.dateTime.month(.abbreviated).day())
        let exercise = session.plan.lifts[position.lift].exercise
        let value = last.target.description(for: exercise, unit: last.unit)
        return HStack(spacing: 12) {
            Label("Last time · \(date) · \(value)", systemImage: "clock.arrow.circlepath")
                .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                .accessibilityIdentifier("lastTime")
            Spacer(minLength: 0)
            if last.canMatch && set != last.target {
                Button {
                    adjustment = SetAdjustment(position: position, target: last.target)
                } label: {
                    Text("Match")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Brand.accent)
                .accessibilityHint("Use the previous weight and reps without logging the set")
                .accessibilityIdentifier("matchPrevious")
            }
        }.frame(minHeight: 44)
    }

    private func lastSetButton(_ last: LoggedSet, compact: Bool = false) -> some View {
        let number = session.completed.filter {
            $0.exercise == last.exercise && $0.actual.isWarmup == last.actual.isWarmup
        }.count
        let label = last.actual.isWarmup ? "Warm-up \(number)" : "Work set \(number)"
        return LoggedSetButton(set: last, unit: session.plan.gym.unit, label: label, compact: compact) {
            editor = SetEdit(action: .correct(session.id, last), label: label)
        }
    }

    private func setLabel(_ lift: PlannedLift, _ set: SetTarget, _ position: SetPosition) -> String {
        set.isWarmup ? "Warm-up \(position.set + 1) of \(lift.warmups)"
            : "Work set \(position.set + 1 - lift.warmups) of \(lift.workingSets)"
    }

    private func entry(_ lift: PlannedLift, _ set: SetTarget, _ position: SetPosition) -> some View {
        let label = setLabel(lift, set, position)
        return VStack(alignment: .leading, spacing: 0) {
            let layout = type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
                : AnyLayout(HStackLayout(spacing: 8))
            layout {
                Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(Brand.accent)
                if !type.isAccessibilitySize { Spacer() }
                Button { editor = SetEdit(action: .log(position, set), label: label) } label: {
                    Label("Edit or add effort", systemImage: "pencil")
                        .font(.footnote.weight(.medium))
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("editSet")
            }
            if type.isAccessibilitySize {
                VStack(spacing: 8) { steppers(lift, set, position) }
            } else {
                HStack(spacing: 10) { steppers(lift, set, position) }
            }
        }.padding(.bottom, 6)
    }

    @ViewBuilder
    private func steppers(_ lift: PlannedLift, _ set: SetTarget, _ position: SetPosition) -> some View {
        let gym = session.plan.gym
        if let range = gym.range(for: lift.exercise) {
            let index = range.index(atOrBelow: set.load)
            let options = range.lastIndex <= 200
                ? Array(0...range.lastIndex)
                : Array(max(0, index - 100)...min(range.lastIndex, index + 100))
            let binding = Binding<Int>(
                get: { index },
                set: { nextIndex in
                    let clamped = min(range.lastIndex, max(0, nextIndex))
                    guard clamped != index else { return }
                    var updated = target(position)
                    updated.load = range.load(at: clamped)
                    adjustment = SetAdjustment(position: position, target: updated)
                }
            )
            WheelAdjustment(
                label: "weight",
                header: "WEIGHT · \(gym.unit.rawValue)",
                options: options,
                selection: binding,
                rowLabel: { range.load(at: $0).loadLabel },
                canLower: index > 0,
                canRaise: index < range.lastIndex
            ) { delta in
                binding.wrappedValue = index + delta
            }
        } else if lift.exercise.offersAddedWeight || set.load > 1e-7 {
            let step = gym.addedWeightStep
            let maxStep = Int((gym.addedWeightMaximum / step).rounded())
            let currentStep = min(maxStep, max(0, Int((set.load / step).rounded())))
            let options = Array(0...maxStep)
            let binding = Binding<Int>(
                get: { currentStep },
                set: { nextStep in
                    let clamped = min(maxStep, max(0, nextStep))
                    guard clamped != currentStep else { return }
                    var updated = target(position)
                    let raw = (Double(clamped) * step * 100).rounded() / 100
                    updated.load = min(gym.addedWeightMaximum, max(0, raw))
                    adjustment = SetAdjustment(position: position, target: updated)
                }
            )
            WheelAdjustment(
                label: "weight",
                header: "ADDED · \(gym.unit.rawValue)",
                options: options,
                selection: binding,
                rowLabel: { i in i == 0 ? "BW" : "+\((Double(i) * step).loadLabel)" },
                canLower: currentStep > 0,
                canRaise: currentStep < maxStep
            ) { delta in
                binding.wrappedValue = currentStep + delta
            }
        }
        let maxReps = max(100, min(999, set.reps + 50))
        let repOptions = Array(1...maxReps)
        let repBinding = Binding<Int>(
            get: { set.reps },
            set: { nextReps in
                let clamped = min(999, max(1, nextReps))
                guard clamped != set.reps else { return }
                var updated = target(position)
                updated.reps = clamped
                adjustment = SetAdjustment(position: position, target: updated)
            }
        )
        WheelAdjustment(
            label: "reps",
            header: "REPS",
            options: repOptions,
            selection: repBinding,
            rowLabel: { String($0) },
            canLower: set.reps > 1,
            canRaise: set.reps < 999
        ) { delta in
            repBinding.wrappedValue = set.reps + delta
        }
    }
}

private struct WheelAdjustment: View {
    let label: String
    let header: String
    let options: [Int]
    let selection: Binding<Int>
    let rowLabel: (Int) -> String
    let canLower: Bool
    let canRaise: Bool
    let change: (Int) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            IndexLabel(header)
                .padding(.top, 6)
                .padding(.horizontal, 10)
            HStack(spacing: 0) {
                control(-1).disabled(!canLower)
                Picker(label.capitalized, selection: selection) {
                    ForEach(options, id: \.self) { value in
                        Text(rowLabel(value))
                            .font(.title3.weight(.semibold).monospacedDigit())
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                            .tag(value)
                    }
                }
                .pickerStyle(.wheel)
                .labelsHidden()
                .frame(minWidth: 0, maxWidth: .infinity)
                .frame(height: 72)
                .clipped()
                .contentShape(Rectangle())
                .accessibilityIdentifier("wheel.\(label)")
                control(1).disabled(!canRaise)
            }
            .padding(.bottom, 2)
        }
        .frame(maxWidth: .infinity)
        .background(Brand.surface, in: Plate(cut: 8))
        .overlay { Plate(cut: 8).stroke(Brand.separator, lineWidth: 0.7) }
    }

    private func control(_ delta: Int) -> some View {
        let action = delta < 0 ? "Decrease" : "Increase"
        return Button { change(delta) } label: {
            Image(systemName: delta < 0 ? "minus" : "plus")
                .font(.subheadline.bold()).foregroundStyle(Brand.accent)
                .frame(width: 44, height: 52).contentShape(Rectangle())
        }
        .accessibilityLabel(action + " " + label)
        .accessibilityIdentifier(action.lowercased() + "." + label)
        .opacity((delta < 0 ? canLower : canRaise) ? 1 : 0.38)
    }
}

private struct LoadChange: View {
    let cue: String
    let breakdown: String?
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(cue).font((compact ? Font.caption : .subheadline).weight(.semibold).monospacedDigit())
                .foregroundStyle(Brand.accent)
                .accessibilityIdentifier("barChange")
            if let breakdown {
                Text(breakdown)
                    .font((compact ? Font.caption2 : .caption).weight(.medium).monospacedDigit())
                    .foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("barPlateBreakdown")
            }
        }
    }
}

private struct SoftActionStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.dynamicTypeSize) private var type

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 17)
            .padding(.vertical, type.isAccessibilitySize ? 6 : 0)
            .frame(maxWidth: type.isAccessibilitySize ? .infinity : nil, minHeight: 46)
            .foregroundStyle(enabled ? Brand.accent : Brand.secondary)
            .background(Brand.surface, in: Plate(cut: 9))
            .overlay {
                Plate(cut: 9).stroke(enabled ? Brand.accent.opacity(0.65) : Brand.separator, lineWidth: 1.2)
            }
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.72 : 1)
    }
}

private struct RestingCard: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let startedAt: Date?
    let until: Date
    let viewportHeight: CGFloat
    let wide: Bool
    let nextTitle: String
    let nextDetail: String
    let nextSet: String
    let barbellPrep: (change: String, breakdown: String?)?
    let prepare: () -> Void
    let adjust: (Int) -> Void
    let skip: () -> Void

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let raw = until.timeIntervalSince(context.date)
            let remainingExact = raw.isFinite ? min(max(0, raw), 86_400) : 0
            let remaining = Int(ceil(remainingExact))
            let startDate = startedAt ?? context.date
            let total = max(1, until.timeIntervalSince(startDate))
            let progress = max(0, min(1, remainingExact / total))
            let tint = Brand.accent
            let targetHeight: CGFloat? = type.isAccessibilitySize ? nil : max(240, min(330, viewportHeight * 0.42))

            Group {
                if wide && !type.isAccessibilitySize {
                    HStack(alignment: .center, spacing: 24) {
                        VStack(alignment: .leading, spacing: 14) {
                            statusHeader(tint: tint)
                            countdownHero(remaining: remaining, tint: tint, size: 60)
                            progressTrack(progress: progress, remaining: remaining, tint: tint)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        VStack(alignment: .leading, spacing: 14) {
                            upNextPrepCard
                            controlsDeck(tint: tint)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.horizontal, 22)
                    .padding(.vertical, 20)
                } else {
                    VStack(alignment: .leading, spacing: type.isAccessibilitySize ? 8 : 10) {
                        if type.isAccessibilitySize || viewportHeight <= 720 {
                            HStack(spacing: 8) {
                                Image(systemName: "timer")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(tint)
                                    .accessibilityHidden(true)
                                countdownHero(remaining: remaining, tint: tint, size: 50, leading: true)
                                alertButton
                            }
                        } else {
                            statusHeader(tint: tint)
                            countdownHero(remaining: remaining, tint: tint, size: 58)
                        }
                        progressTrack(progress: progress, remaining: remaining, tint: tint)
                        if type.isAccessibilitySize {
                            HStack(spacing: 6) {
                                Text("Next · \(nextDetail)")
                                    .font(.footnote.weight(.semibold).monospacedDigit())
                                    .accessibilityLabel("Next, \(nextTitle), \(nextSet), \(nextDetail)")
                                    .accessibilityIdentifier("currentTarget")
                                Spacer(minLength: 0)
                                prepareButton
                            }
                        } else {
                            upNextPrepCard
                        }
                        controlsDeck(tint: tint)
                    }
                    .padding(.horizontal, type.isAccessibilitySize ? 14 : 20)
                    .padding(.vertical, type.isAccessibilitySize ? 10 : 16)
                }
            }
            .frame(maxWidth: .infinity, minHeight: targetHeight, alignment: .center)
            .fixedSize(horizontal: false, vertical: true)
            .background(Brand.surface, in: Plate(cut: 16))
            .overlay(alignment: .top) {
                Rectangle()
                    .fill(tint)
                    .frame(height: 3)
                    .padding(.horizontal, 18)
                    .accessibilityHidden(true)
            }
            .overlay {
                Plate(cut: 16).stroke(tint, lineWidth: 1.6)
            }
            .clipShape(Plate(cut: 16))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("restingBanner")
        }
        .padding(.horizontal, 18)
        .padding(.top, 6)
        .padding(.bottom, 6)
        .frame(maxWidth: 1180)
        .frame(maxWidth: .infinity)
    }

    private func statusHeader(tint: Color) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "timer")
                .font(.body.weight(.semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            IndexLabel("Resting", tint: Brand.text)
            Spacer(minLength: 0)
            alertButton
        }
        .frame(minHeight: 44)
    }

    @ViewBuilder private var alertButton: some View {
        if store.canRequestRestNotifications {
            Button {
                store.requestRestNotifications()
            } label: {
                ViewThatFits(in: .horizontal) {
                    if !type.isAccessibilitySize {
                        Label("Alert me", systemImage: "bell").fixedSize()
                    }
                    Image(systemName: "bell")
                }
                .font(.subheadline.weight(.semibold))
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .accessibilityLabel("Alert me when rest ends")
            .accessibilityHint("Allow rest notifications when you leave the app.")
            .accessibilityIdentifier("allowRestNotifications")
        }
    }

    private func countdownHero(remaining: Int, tint: Color, size: CGFloat, leading: Bool = false) -> some View {
        Text(String(format: "%d:%02d", remaining / 60, remaining % 60))
            .font((type.isAccessibilitySize ? Font.title2.bold() : .system(size: size, weight: .bold)).monospacedDigit())
            .contentTransition(reduceMotion ? .identity : .numericText(countsDown: true))
            .foregroundStyle(tint)
            .lineLimit(1)
            .minimumScaleFactor(0.75)
            .frame(maxWidth: .infinity, alignment: leading ? .leading : .center)
            .accessibilityIdentifier("restTime")
    }

    private func progressTrack(progress: Double, remaining: Int, tint: Color) -> some View {
        Plate(cut: 3).fill(Brand.separator)
            .overlay(alignment: .leading) {
                Plate(cut: 3).fill(tint)
                    .scaleEffect(x: progress, y: 1, anchor: .leading)
                    .animation(reduceMotion ? nil : .linear(duration: 0.95), value: remaining)
            }
            .frame(height: type.isAccessibilitySize ? 5 : 8)
            .clipped()
            .accessibilityHidden(true)
    }

    private var prepareButton: some View {
        Button(action: prepare) {
            Group {
                if type > .xLarge {
                    Image(systemName: "slider.horizontal.3")
                } else {
                    Text("Adjust")
                }
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Brand.accent)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Adjust next set")
        .accessibilityValue("\(nextTitle), \(nextSet), \(nextDetail)")
        .accessibilityHint("Change the target without logging a set.")
        .accessibilityIdentifier("adjustNextSet")
    }

    private var upNextPrepCard: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    IndexLabel("Up next · \(nextTitle)", tint: Brand.secondary)
                    Text(nextDetail)
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                        .foregroundStyle(Brand.text)
                        .accessibilityIdentifier("currentTarget")
                    Text(nextSet).font(.footnote).foregroundStyle(Brand.secondary)
                }
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                prepareButton.fixedSize()
            }
            if let barbellPrep {
                Rule()
                LoadChange(cue: barbellPrep.change, breakdown: barbellPrep.breakdown, compact: true)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.raised, in: Plate(cut: 8))
    }

    private func controlsDeck(tint: Color) -> some View {
        HStack(spacing: type.isAccessibilitySize ? 6 : 10) {
            adjustButton(delta: -TrainingSession.restAdjustmentStep, title: "-15s",
                         label: "Subtract 15 seconds", id: "decreaseRest")
            adjustButton(delta: TrainingSession.restAdjustmentStep, title: "+15s",
                         label: "Add 15 seconds", id: "increaseRest")
            Button(action: skip) {
                Text(type.isAccessibilitySize ? "Skip" : "Skip rest")
                    .font((type.isAccessibilitySize ? Font.caption : .subheadline).weight(.semibold))
                    .foregroundStyle(Brand.onAccent)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                    .padding(.horizontal, type.isAccessibilitySize ? 8 : 12)
                    .frame(maxWidth: .infinity, minHeight: type.isAccessibilitySize ? 44 : 48)
                    .background(tint, in: Plate(cut: 8))
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("skipRest")
        }
    }

    private func adjustButton(delta: Int, title: String, label: String, id: String) -> some View {
        Button { adjust(delta) } label: {
            Text(title)
                .font((type.isAccessibilitySize ? Font.caption : .subheadline).weight(.semibold).monospacedDigit())
                .foregroundStyle(Brand.accent)
                .lineLimit(1)
                .minimumScaleFactor(0.65)
                .padding(.horizontal, type.isAccessibilitySize ? 4 : 12)
                .frame(maxWidth: .infinity, minHeight: type.isAccessibilitySize ? 44 : 48)
                .background(Brand.raised, in: Plate(cut: 8))
                .overlay {
                    Plate(cut: 8).stroke(Brand.separator, lineWidth: 0.9)
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityIdentifier(id)
    }
}

extension SetTarget {
    func description(unit: WeightUnit) -> String {
        load > 0 ? "\(load.loadLabel) \(unit.rawValue) × \(reps)" : "\(reps) \(reps == 1 ? "rep" : "reps")"
    }

    func description(for exercise: Exercise, unit: WeightUnit) -> String {
        if exercise.offersAddedWeight || (exercise.allowsAddedWeight && load > 1e-7) {
            return "\(exercise.loadDisplay(load, unit: unit)) × \(reps)"
        }
        return description(unit: unit)
    }
}
