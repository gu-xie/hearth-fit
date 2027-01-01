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
    val glyph = if (day.kind == WeekDayKind.Light) "◌" else activity?.glyph ?: "—"
    val title = if (suggestion != null) "Suggested" else day.kind.title
    data class Caption(val activity: WeekActivity, val text: String)

    val captions = day.sessions.map { session ->
        val symbol = if (session.walk) "◌" else session.activity.glyph
        Caption(session.activity, "$symbol " + session.name)
    }.ifEmpty { listOfNotNull(activity?.let { Caption(it, "$glyph " + it.title) }) }
    val names = captions.map { it.text }
    val percent = if (day.total > 0) (100 * day.strength / day.total).roundToInt() else 0
    val shares = "$percent% strength · ${100 - percent}% cardio"
    val amount = when {
        day.kind == WeekDayKind.Light || day.kind == WeekDayKind.Cardio -> if (day.minutes > 0) "${day.minutes} min" else "—"
        day.sets > 0 -> "${day.sets} sets"
        else -> "—"
    }
    val metric = if (day.sessions.size > 1) "${day.sessions.size} sessions" else amount
    val strain = "${TodayStrainFormatter.format(day.total)} of ${TodayStrainFormatter.format(day.target)} strain"

    fun spoken(locale: Locale): String {
        val parts = mutableListOf(day.date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale)))
        when {
            suggestion != null -> parts += "Tomorrow’s suggestion, ${suggestion.title} day, non-binding"
            day.kind.isRecorded -> {
                parts += title
                if (day.sessions.size > 1) parts += metric
                parts += day.sessions.joinToString(" and ") { it.name }.ifEmpty { activity?.title.orEmpty() }
                if (amount != "—") parts += amount.replace(" min", " active minutes")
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
