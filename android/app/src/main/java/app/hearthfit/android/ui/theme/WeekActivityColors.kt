package app.hearthfit.android.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import app.hearthfit.core.WeekActivity

internal fun WeekActivity.token(dark: Boolean): Color = when (this) {
    WeekActivity.Push -> if (dark) Color(0xFF69CEFF) else Color(0xFF0858A8)
    WeekActivity.Pull -> if (dark) Color(0xFFBCA6FF) else Color(0xFF5E46B0)
    WeekActivity.Legs -> if (dark) Color(0xFFFFB47E) else Color(0xFF984B14)
    WeekActivity.Upper -> if (dark) Color(0xFF72DDB6) else Color(0xFF07654B)
    WeekActivity.Lower -> if (dark) Color(0xFFFF9DC6) else Color(0xFF972458)
    WeekActivity.FullBody -> if (dark) Color(0xFFF6D675) else Color(0xFF795000)
    WeekActivity.Cardio -> if (dark) Color(0xFFFF92A1) else Color(0xFFA8243A)
    WeekActivity.Rest -> if (dark) Color(0xFFAAB9CD) else Color(0xFF45576B)
}

internal val WeekActivity.tint: Color
    @Composable get() = token(Brand.isDark)
