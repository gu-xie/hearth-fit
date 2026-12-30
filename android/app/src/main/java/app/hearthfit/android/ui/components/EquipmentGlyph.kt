package app.hearthfit.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.core.Equipment
import kotlin.math.PI
import kotlin.math.min

/**
 * A small, single-stroke drawing of each station using the exact 32 pt grid from iOS.
 */
@Composable
fun EquipmentGlyph(
    item: Equipment,
    modifier: Modifier = Modifier.size(32.dp),
    color: Color = Brand.secondary,
    strokeWidth: Dp = 1.65.dp,
) {
    Canvas(modifier = modifier.clearAndSetSemantics {}) {
        val scale = min(size.width, size.height) / 32f
        if (scale <= 0f) return@Canvas

        val path = buildEquipmentPath(item)
        val stroke = Stroke(
            width = strokeWidth.toPx() / scale,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        withTransform({
            translate(
                left = size.width / 2f - 16f * scale,
                top = size.height / 2f - 16f * scale,
            )
            scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
        }) {
            if (item == Equipment.resistanceBand) {
                val degrees = (0.6 * 180.0 / PI).toFloat()
                rotate(degrees = degrees, pivot = Offset(16f, 16f)) {
                    drawPath(path = path, color = color, style = stroke)
                }
            } else {
                drawPath(path = path, color = color, style = stroke)
            }
        }
    }
}

private fun buildEquipmentPath(item: Equipment): Path {
    val drawing = Path()

    fun stroke(vararg points: Pair<Float, Float>) {
        points.forEachIndexed { index, (x, y) ->
            if (index == 0) drawing.moveTo(x, y) else drawing.lineTo(x, y)
        }
    }

    fun circle(x: Float, y: Float, r: Float) {
        drawing.addOval(Rect(x - r, y - r, x + r, y + r))
    }

    fun box(x: Float, y: Float, w: Float, h: Float, corner: Float = 1.6f) {
        drawing.addRoundRect(
            RoundRect(
                rect = Rect(x, y, x + w, y + h),
                cornerRadius = CornerRadius(corner, corner),
            )
        )
    }

    fun seat() {
        stroke(4f to 10f, 6f to 20f, 15f to 20f)
        stroke(10f to 20f, 10f to 27f)
        stroke(4f to 27f, 27f to 27f)
    }

    when (item) {
        Equipment.dumbbells -> {
            for (x in listOf(5f, 21f)) {
                box(x, 4f, 6f, 24f, 2f)
                box(if (x == 5f) 1f else 27f, 9f, 4f, 14f)
            }
            stroke(11f to 14f, 21f to 14f)
            stroke(11f to 18f, 21f to 18f)
        }

        Equipment.barbell -> {
            stroke(1f to 16f, 31f to 16f)
            for (x in listOf(6f, 26f)) {
                box(x - 2f, 5f, 4f, 22f)
                val endX = if (x < 16f) 2f else 30f
                stroke(endX to 10f, endX to 22f)
            }
        }

        Equipment.bench -> {
            box(2f, 12f, 28f, 5f)
            for (x in listOf(7f, 25f)) {
                stroke(x to 17f, x to 25f)
                stroke((x - 3f) to 25f, (x + 3f) to 25f)
            }
        }

        Equipment.rack -> {
            stroke(6f to 28f, 6f to 4f, 26f to 4f, 26f to 28f)
            for (x in listOf(6f, 26f)) {
                stroke((x - 4f) to 28f, (x + 4f) to 28f)
                stroke(x to 14f, (if (x < 16f) 10f else 22f) to 14f)
                for (y in listOf(9f, 19f, 23f)) {
                    circle(x, y, 0.6f)
                }
            }
        }

        Equipment.pullUpBar -> {
            stroke(2f to 12f, 6f to 8f, 26f to 8f, 30f to 12f)
            for (x in listOf(9f, 23f)) {
                stroke(x to 8f, x to 22f)
                stroke((x - 3f) to 22f, (x + 3f) to 22f)
            }
        }

        Equipment.dipBar -> {
            for (x in listOf(4f, 19f)) {
                stroke(x to 27f, x to 11f, (x + 9f) to 5f, (x + 9f) to 21f)
                stroke((x - 1f) to 28f, (x + 10f) to 20f)
            }
            stroke(4f to 27f, 19f to 27f)
        }

        Equipment.kettlebell -> {
            box(7f, 12f, 18f, 16f, 7f)
            stroke(11f to 12f, 9f to 7f, 12f to 4f, 20f to 4f, 23f to 7f, 21f to 12f)
            circle(16f, 20f, 3f)
        }

        Equipment.resistanceBand -> {
            box(9f, 2f, 14f, 28f, 7f)
            box(13f, 6f, 6f, 20f, 3f)
        }

        Equipment.lowCable, Equipment.highCable -> {
            val y = if (item == Equipment.lowCable) 24f else 7f
            box(19f, 4f, 8f, 24f)
            circle(16f, y, 2.6f)
            stroke(14f to y, 6f to 16f)
            stroke(3f to 13f, 9f to 19f)
            for (i in listOf(19f, 22f, 25f)) {
                stroke(20f to i, 26f to i)
            }
        }

        Equipment.chestPressMachine -> {
            seat()
            stroke(21f to 27f, 21f to 12f, 16f to 12f)
            stroke(15f to 9f, 15f to 15f)
            stroke(25f to 8f, 29f to 12f, 25f to 16f)
        }

        Equipment.latPulldownMachine -> {
            stroke(26f to 28f, 26f to 4f, 12f to 4f, 12f to 11f)
            stroke(3f to 14f, 6f to 11f, 18f to 11f, 21f to 14f)
            stroke(7f to 21f, 16f to 21f)
            stroke(12f to 21f, 12f to 28f)
            stroke(6f to 28f, 29f to 28f)
        }

        Equipment.rowMachine -> {
            seat()
            stroke(24f to 7f, 24f to 27f)
            stroke(12f to 14f, 24f to 14f)
            stroke(12f to 10f, 12f to 18f)
            circle(24f, 14f, 2f)
        }

        Equipment.legPressMachine -> {
            seat()
            stroke(22f to 18f, 28f to 6f)
            stroke(24f to 14f, 28f to 21f, 28f to 27f)
        }

        Equipment.legExtensionMachine, Equipment.legCurlMachine -> {
            seat()
            circle(18f, 19f, 2.2f)
            if (item == Equipment.legCurlMachine) {
                stroke(19f to 21f, 22f to 24f)
                circle(23f, 24f, 2.4f)
                stroke(12f to 15f, 17f to 15f)
            } else {
                stroke(20f to 18f, 26f to 14f)
                circle(27f, 13f, 2.6f)
            }
        }
    }

    return drawing
}
