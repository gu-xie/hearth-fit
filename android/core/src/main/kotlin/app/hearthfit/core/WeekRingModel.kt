package app.hearthfit.core

import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Use the classifier's recommendation only on the next calendar day. */
fun WeekActivitySummary.rings(showSuggestion: Boolean = true) = days.map { day ->
    WeekRingModel(day, suggestion.takeIf { showSuggestion && day.date == tomorrow })
}

class WeekRingModel internal constructor(val day: WeekActivityDay, val suggestion: WeekActivity?) {
    val activity = suggestion ?: day.activity
    val glyph = activity?.glyph ?: "—"
    val title = if (suggestion != null) "Suggested" else day.kind.title
    data class Caption(val activity: WeekActivity, val text: String)

    private val training = day.sessions.filterNot { it.activity == WeekActivity.Rest }
    private val walkMinutes = day.timeline.pastItems.sumOf { it.walk?.minutes ?: 0 }
    val walkNote = if (walkMinutes > 0) "◌ Walk $walkMinutes min" else null
    val captions = training.map { session ->
        Caption(session.activity, "${session.activity.glyph} ${session.name}")
    }.ifEmpty { listOfNotNull(activity?.let { Caption(it, "$glyph " + it.title) }) }
    val names = captions.map { it.text }
    val percent = if (day.total > 0) (100 * day.strength / day.total).roundToInt() else 0
    private val movement = when {
        day.cardioActivity == null -> "light activity"
        (day.readings.steps ?: 0) > 0 || day.sessions.any { it.activity == WeekActivity.Rest } -> "cardio and light activity"
        else -> "cardio"
    }
    val shares = "$percent% strength · ${100 - percent}% $movement"
    val amount = when {
        day.kind == WeekDayKind.Cardio -> "${training.sumOf { it.minutes }} min"
        day.kind == WeekDayKind.Rest || day.sets > 0 -> "${day.sets} sets"
        else -> "—"
    }
    val metric = if (training.size > 1) "${training.size} sessions" else amount
    val strain = "${TodayStrainFormatter.format(day.total)} of ${TodayStrainFormatter.format(day.target)} strain"

    fun spoken(locale: Locale): String {
        val parts = mutableListOf(day.date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale)))
        when {
            suggestion != null -> parts += "Tomorrow’s suggestion, ${suggestion.title} day, non-binding"
            day.kind.isRecorded -> {
                parts += title
                if (training.size > 1) parts += metric
                parts += training.joinToString(" and ") { it.name }.ifEmpty { activity?.title.orEmpty() }
                if (amount != "—") parts += amount.replace(" min", " active minutes")
                if (walkMinutes > 0) parts += "with a $walkMinutes minute walk"
                parts += strain
                if (day.total > 0) parts += shares
                if (day.inProgress) parts += "Workout in progress now"
            }
            day.kind == WeekDayKind.Planned -> parts += "Planned, not logged"
            day.kind == WeekDayKind.Ahead -> parts += "Ahead"
            else -> parts += "No data recorded"
        }
        return parts.joinToString(", ") + ". Double tap to open timeline."
    }
}
