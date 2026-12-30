# Hearth Fit Android — Shared Core & UI Contract

All Kotlin core files live in `android/core/src/main/kotlin/app/hearthfit/core/` under `package app.hearthfit.core`.
All Android app files live in `android/app/src/main/java/app/hearthfit/android/`.

## Core Serialization Rules (already implemented in `Serialization.kt`)
- Use `HearthJson` for all JSON encode/decode.
- Use `java.time.Instant` annotated with `@Serializable(with = InstantSerializer::class)` (Apple Reference Date Double seconds for 100% iOS backup interop).
- Use `java.util.UUID` annotated with `@Serializable(with = UuidSerializer::class)` (uppercase UUID string).
- Use `@Serializable(with = DoubleIntMapSerializer::class)` for `barPlatePairs: Map<Double, Int>?`.
- Helper extensions in `Serialization.kt`: `Double.isFiniteDouble()`, `Double.formatLoadLabel()`.

## Exact Enum Names & Serial Names (1:1 with Swift)
For Swift JSON compatibility, enums use Swift camelCase entry names (with `@SerialName` where Swift rawValue has spaces/caps):

### `Equipment.kt`
- `enum class WeightUnit(val rawValue: String)`: `@SerialName("lb") lb`, `@SerialName("kg") kg`
  - `fun convert(value: Double, to: WeightUnit): Double`
- `enum class Equipment(val rawValue: String)`:
  `barbell, bench, rack, dumbbells, pullUpBar, dipBar, kettlebell, resistanceBand, lowCable, highCable, chestPressMachine, latPulldownMachine, rowMachine, legPressMachine, legExtensionMachine, legCurlMachine`
  - `val label: String`, `val isWeighted: Boolean`, `fun defaultRange(unit: WeightUnit): LoadRange?`
- `@Serializable data class LoadRange(val minimum: Double, val increment: Double, val maximum: Double, val available: List<Double>? = null)`
  - `companion object { fun exact(weights: List<Double>): LoadRange? }`
  - `val isValid: Boolean`, `val lastIndex: Int`, `fun load(at: Int): Double`, `fun indexAtOrBelow(value: Double): Int`, `fun contains(value: Double): Boolean`, `fun next(after: Double): Double?`
- `@Serializable data class Gym(...)`:
  - `id: UUID = UUID.randomUUID()`, `name: String`, `equipment: Set<Equipment>`, `unit: WeightUnit = WeightUnit.lb`, `bar: LoadRange = defaultBar(unit)`, `dumbbell: LoadRange = defaultDumbbell(unit)`, `singleDumbbell: Boolean? = null`, `barPlates: List<Double>? = null`, `@Serializable(with = DoubleIntMapSerializer::class) barPlatePairs: Map<Double, Int>? = null`, `usePlateIncrements: Boolean? = null`, `customRanges: Map<Equipment, LoadRange>? = null`
  - `val isValid: Boolean`, `val effectiveBarPlates: List<Double>`, `val barbellRange: LoadRange`, `val equipmentSummary: String`, `val addedWeightStep: Double`, `val addedWeightMaximum: Double`
  - `fun inventory(forItem: Equipment): LoadRange?`, `fun withInventory(range: LoadRange, forItem: Equipment): Gym`, `fun withSwitchedUnit(to: WeightUnit): Gym`, `fun restoringRanges(from: Gym): Gym`
  - `fun range(forLift: Exercise): LoadRange?`, `fun allowsAddedWeight(load: Double): Boolean`, `fun allowsLoad(load: Double, forLift: Exercise): Boolean`, `fun supports(lift: Exercise): Boolean`
  - `fun platesPerSide(forTotalLoad: Double): List<Double>?`, `fun plateBreakdownLabel(forTotalLoad: Double): String?`, `fun plateBreakdownLabel(plates: List<Double>): String`
  - `companion object`: `starters`, `defaultBar(unit)`, `defaultDumbbell(unit)`, `defaultBarPlates(unit)`, `selectableBarPlates(unit)`, `normalizeBarPlates(plates)`, `plateList(plates)`
- `object BarbellPlateMath`: `class Solver(barWeight: Double, plates: List<Double>, maxTotal: Double, pairs: Map<Double, Int>? = null)`, `fun normalizedPlates(plates: List<Double>): List<Double>`, `fun platesPerSide(forTotalLoad: Double, barWeight: Double, plates: List<Double>, pairs: Map<Double, Int>? = null): List<Double>?`

### `Exercises.kt`
- `enum class TrainingGroup(val rawValue: String)`: `@SerialName("Push") push("Push")`, `@SerialName("Pull") pull("Pull")`, `@SerialName("Legs") legs("Legs")`, `@SerialName("Core") core("Core")`
  - `companion object { val splitGroups = listOf(push, pull, legs) }`
- `enum class Muscle(val rawValue: String)`:
  `@SerialName("Chest") chest("Chest")`, `@SerialName("Shoulders") shoulders("Shoulders")`, `@SerialName("Triceps") triceps("Triceps")`, `@SerialName("Back") back("Back")`, `@SerialName("Biceps") biceps("Biceps")`, `@SerialName("Core") core("Core")`, `@SerialName("Quads") quads("Quads")`, `@SerialName("Glutes") glutes("Glutes")`, `@SerialName("Hamstrings") hamstrings("Hamstrings")`, `@SerialName("Calves") calves("Calves")`
  - `val group: TrainingGroup`
- `enum class TrainingMethod(val rawValue: String)`:
  `@SerialName("Full body") fullBody("Full body")`, `@SerialName("Push / Pull / Legs") pushPullLegs("Push / Pull / Legs")`, `@SerialName("Upper / Lower") upperLower("Upper / Lower")`
  - `val days: List<Split>`, `fun after(day: Split): Split`
- `enum class Split(val rawValue: String)`:
  `@SerialName("Push") push("Push")`, `@SerialName("Pull") pull("Pull")`, `@SerialName("Legs") legs("Legs")`, `@SerialName("Upper body") upper("Upper body")`, `@SerialName("Lower body") lower("Lower body")`, `@SerialName("Full body") full("Full body")`, `@SerialName("Fresh muscles") fresh("Fresh muscles")`, `@SerialName("Light day") light("Light day")`
  - `val method: TrainingMethod?`, `val shortTitle: String`, `val groups: List<TrainingGroup>`
- `enum class Preference(val rawValue: String)`:
  `@SerialName("Preferred") preferred("Preferred")`, `@SerialName("Neutral") neutral("Neutral")`, `@SerialName("Less often") less("Less often")`, `@SerialName("Exclude") excluded("Exclude")`
  - `val rank: Int`
- `enum class Exercise`: ALL 100 entries in exact Swift camelCase catalog order (`benchPress`, `overheadPress`, ..., `legPressCalfRaise`).
  - `val rawValue: String get() = name`
  - `val title: String`, `val muscle: Muscle`, `val gear: Set<Equipment>`, `val isCore: Boolean`, `val heavy: Boolean`, `val isDumbbellHero: Boolean`, `val allowsAddedWeight: Boolean`, `val offersAddedWeight: Boolean`, `val movement: Exercise`, `val perHand: Boolean`, `val equipmentLabel: String`, `val weightInstructions: String`
  - `fun loadDisplay(load: Double, unit: WeightUnit): String`
  - `fun matchesLibrarySearch(query: String): Boolean`

### `LoadingScheme.kt`
- `enum class TrainingGoal`: `balanced, strength, hypertrophy` (`val label: String`, `val summary: String`)
- `enum class ExerciseTier(val rawValue: String)`: `@SerialName("Heavy compound") heavyCompound`, `@SerialName("Secondary compound") secondaryCompound`, `@SerialName("Isolation") isolation`
- `enum class LoadingScheme`: `straight, rampPyramid, topSetBackOff, doubleProgression` (`val label: String`, `val summary: String`)
- Extension properties on `Exercise`: `val Exercise.tier: ExerciseTier`, `val Exercise.defaultScheme: LoadingScheme`, `fun Exercise.defaultScheme(forGoal: TrainingGoal): LoadingScheme`
- `object LoadingSchemeBuilder`: exact port of all Swift methods.

### `Workout.kt`
- `@Serializable data class SetTarget(val load: Double, val reps: Int, val isWarmup: Boolean = false)`
- `@Serializable data class PlannedLift(val exercise: Exercise, val sets: List<SetTarget>, @Serializable(with = UuidSerializer::class) val supersetID: UUID? = null)`
  - `val warmups: Int`, `val workingSets: Int`, `val hasCanonicalWarmups: Boolean`
  - `companion object { fun build(...): PlannedLift; fun withHeroWarmup(...): List<SetTarget>; fun retarget(...): List<SetTarget> }`
- `data class SetSlot(val lift: Int, val set: Int)`
- `@Serializable data class WorkoutPlan(val gym: Gym, val split: Split, val minutes: Int, val lifts: List<PlannedLift>, val isReplay: Boolean? = null, val isCustom: Boolean? = null)`
  - `val totalSets: Int`, `val hasValidSupersets: Boolean`, `fun orderedSetSlots(): List<SetSlot>`, `fun supersetPartner(of: Int): Int?`, `fun supersetRoundLabel(at: SetPosition): String?`, `val timing: WorkoutTiming`
- `data class SetPosition(val workout: UUID, val lift: Int, val set: Int, val exercise: Exercise, val target: SetTarget)`
- `@Serializable data class SetAdjustment(@Serializable(with = UuidSerializer::class) val workout: UUID, val exercise: Exercise, val set: Int, val load: Double? = null, val reps: Int? = null)`
- `@Serializable data class LoggedSet(@Serializable(with = UuidSerializer::class) val id: UUID? = null, val exercise: Exercise, val actual: SetTarget, val repsInReserve: Int? = null, @Serializable(with = InstantSerializer::class) val loggedAt: Instant)`
- `@Serializable data class TrainingSession(...)`: immutable data class with functional mutation methods returning updated `TrainingSession` (e.g., `recording(...)`, `preparingNext(...)`, `correctingLastSet(...)`, `adjustingRest(...)`, `skippingRest()`, `undoing()`, `finishing(...)`, `addingLift(...)`, `removingUpcomingLift(...)`, `movingUpcomingLift(...)`, `togglingSuperset(...)`, `withReview(...)`) so Compose/StateFlow reactivity is rock-solid!
- `class TrainingException(val error: TrainingError) : Exception(error.errorDescription)` and `enum class TrainingError(val errorDescription: String)`.

### `WorkoutReview.kt`, `HealthSync.kt`, `HealthMatches.kt`, `Analytics.kt`, `Routine.kt`, `StrengthProfile.kt`, `TrainingLog.kt`, `Coach*.kt`
- Immutable Kotlin `data class` models with `@Serializable` matching Swift JSON property names verbatim (`version`, `gyms`, `selectedGymID`, `setupGymID`, `defaultSplit`, `pausedDays`, `strengthProfile`, `health`, `routines`, `minutes`, `preferences`, `preferenceNotes`, `loadingSchemes`, `recoveryOverrides`, `variability`, `goal`, `trainingDaysPerWeek`, `startWithSuggestions`, `restAlertsEnabled`, `anchorHeavyBarbellFirst`, `coachPriority`, `stationNotes`, `temporaryGymReturnID`, `weeklyGoal`, `active`, `history`).
- All domain methods that mutate in Swift either return a new immutable copy (for data classes like `TrainingLog`, `TrainingSession`, `Gym`) or mutate internal state + emit `StateFlow` updates (for stateful coordinators like `WorkoutStore`, `HealthSync`, `RestActivityCoordinator`, `RestAlertCoordinator`, `CoachReview`, `CoachConversation`).
- `WorkoutStore` exposes `val state: StateFlow<WorkoutStoreSnapshot>` (or observable Compose/Flow properties + `version: StateFlow<Long>`) AND direct getters/methods matching every public property and method in `WorkoutStore.swift`!

### `Exercise` & Android Media Asset Paths
- Motion videos: `assets/motion/demo-${exercise.rawValue}-${angle}.mp4`
- Motion covers: `assets/motion/demo-${exercise.rawValue}.png`
- Motion guides JSON: `assets/motion/ExerciseGuides.json`
- Recovery PNGs: `assets/recovery/recovery-${sexKey}-${side.rawValue}.png` and `assets/recovery/recovery-${sexKey}-${side.rawValue}-${muscle.rawValue}.png`
