package app.hearthfit.android.ui.health

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

internal enum class RecordedField {
    CompletedSets, HeartRateSeries, Distance, ActiveEnergy, Pauses,
}

@Serializable
internal data class Recording(
    val id: String,
    val source: String,
    val summary: String,
    val richness: Int, // Canonical vault score, independent of displayed fields.
    val activeMinutes: Int? = null,
    val fields: Map<RecordedField, String> = emptyMap(),
    val watch: Boolean = false,
    val activeWatch: Boolean = false,
    val startMinute: Long = Long.MAX_VALUE,
)

private val rank = compareByDescending<Recording> { it.richness }
    .thenByDescending { it.watch }
    .thenByDescending { it.watch && it.activeWatch }
    .thenBy { it.startMinute }
    .thenBy { it.id }

@Serializable
internal sealed interface Decision {
    @Serializable
    data class Merge(val primaryId: String) : Decision
    @Serializable
    data object Separate : Decision
}

@Serializable
internal data class DeviceChoice(val device: String, val time: String, val decision: Decision)

@Serializable
internal data class Conflict(val choices: List<DeviceChoice>) {
    init {
        require(choices.map { it.decision }.distinct().size >= 2)
    }
}

@Serializable
internal data class UnifiedWorkout(
    val title: String,
    val recordings: List<Recording>,
    val primary: Recording = recordings.minWith(rank),
    val needsReview: Boolean = false,
    val reason: String? = null,
    val conflict: Conflict? = null,
    val manualPrimary: Boolean = false,
    val reviewedEffort: Int? = null,
) {
    @Transient
    val ids = recordings.map { it.id }.toSet()
    init {
        require(primary in recordings && ids.size == recordings.size)
        require(conflict == null || needsReview)
        require(reviewedEffort == null || reviewedEffort in 1..10)
    }

    val effort get() = reviewedEffort ?: 5
    val effortLabel get() = if (reviewedEffort == null) "Effort 5/10 (default) · Add review"
        else "Effort $effort/10 · Edit review"
    val minutesSource get() = if (primary.activeMinutes != null) primary
        else recordings.filter { it.activeMinutes != null }.minWithOrNull(rank)
    val load get() = minutesSource?.activeMinutes?.let { it * effort / 5.0 }

    fun choiceLabel(choice: DeviceChoice): String {
        val action = when (val decision = choice.decision) {
            Decision.Separate -> "Keep separate"
            is Decision.Merge -> "Merge with " + recordings.single { it.id == decision.primaryId }.source + " primary"
        }
        return "${choice.device} · ${choice.time} · $action"
    }

    fun sourceFor(field: RecordedField): Recording? =
        if (field in primary.fields) primary else recordings.filter { field in it.fields }.minWithOrNull(rank)

    fun separate() = recordings.map { record ->
        UnifiedWorkout(title, listOf(record), reviewedEffort = reviewedEffort.takeIf { record == primary })
    }

    fun applyDecision(decision: Decision): List<UnifiedWorkout> = when (decision) {
        Decision.Separate -> separate()
        is Decision.Merge -> listOf(copy(
            primary = recordings.single { it.id == decision.primaryId },
            needsReview = false,
            conflict = null,
            manualPrimary = true,
        ))
    }
}

@Serializable
internal data class WorkoutEdit(val decision: Decision, val resolvedConflict: Conflict? = null)
