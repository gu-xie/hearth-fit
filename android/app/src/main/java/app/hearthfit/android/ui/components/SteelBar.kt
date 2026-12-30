package app.hearthfit.android.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A symbolic, front-on bar. The two blue rims point to the two loading sides.
 * Their widths are decorative and do not prescribe a plate inventory.
 */
@Composable
fun SteelBar(
    modifier: Modifier = Modifier,
    draftingLines: Boolean = false,
    loading: Float? = null,
    assembly: Float = 1f,
) {
    val colors = Brand.colors
    val reduceMotion = isReduceMotionEnabled()
    val animatedLoading by animateFloatAsState(
        targetValue = loading ?: 0f,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 240),
        label = "steelBarLoading",
    )
    val animatedAssembly by animateFloatAsState(
        targetValue = assembly,
        animationSpec = if (reduceMotion) snap() else spring(
            dampingRatio = 0.88f,
            stiffness = Spring.StiffnessLow,
        ),
        label = "steelBarAssembly",
    )

    Canvas(
        modifier = modifier
            .clipToBounds()
            .clearAndSetSemantics {},
    ) {
        val scaleFactor = min(size.width / 336f, size.height / 108f)
        if (scaleFactor <= 0f) return@Canvas

        val dark = colors.isDark
        val shine = if (dark) colors.text else colors.raised
        val shadow = if (dark) Color.Black else colors.text
        val steel = if (dark) colors.control else colors.secondary
        val blue = colors.accent
        val chrome = listOf(steel, shine, colors.control, colors.secondary, shadow, steel)
        val plateColors = listOf(steel, colors.control, colors.raised, shadow, colors.raised)
        val bevelColors = listOf(steel, colors.separator, colors.control, colors.raised, shadow, colors.raised)
        val rimColors = listOf(blue, shine, blue, blue.copy(alpha = 0.8f), blue)

        withTransform({
            translate(left = size.width / 2f, top = size.height / 2f)
            scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset.Zero)
        }) {
            fun rule(a: Offset, b: Offset, color: Color, stroke: Float = 0.65f) {
                drawLine(color = color, start = a, end = b, strokeWidth = stroke)
            }

            if (draftingLines) {
                for (i in -20..20) {
                    val x = i * 10f
                    rule(Offset(x, -52f), Offset(x, 52f), colors.separator.copy(alpha = 0.48f))
                }
                for (i in -5..5) {
                    val y = i * 10f
                    rule(Offset(-208f, y), Offset(208f, y), colors.separator.copy(alpha = 0.45f))
                }
                for (x in listOf(-60f, 60f)) {
                    for (y in listOf(-40f, 40f)) {
                        rule(Offset(x - 3f, y), Offset(x + 3f, y), colors.control)
                        rule(Offset(x, y - 3f), Offset(x, y + 3f), colors.control)
                    }
                }
            }

            fun cylinder(left: Float, top: Float, width: Float, height: Float, corner: Float, gradient: List<Color>) {
                val topLeft = Offset(left, top)
                val rectSize = Size(width, height)
                val radius = CornerRadius(corner, corner)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = gradient,
                        startY = top,
                        endY = top + height,
                    ),
                    topLeft = topLeft,
                    size = rectSize,
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = shadow.copy(alpha = 0.4f),
                    topLeft = topLeft,
                    size = rectSize,
                    cornerRadius = radius,
                    style = Stroke(width = 0.5f),
                )
            }

            cylinder(left = -113f, top = -3.5f, width = 226f, height = 7f, corner = 2f, gradient = chrome)

            for (sign in listOf(-1f, 1f)) {
                for (i in 0 until 26) {
                    val x = sign * (i * 2 + 10)
                    rule(Offset(x, -3f), Offset(x + sign * 2f, 3f), shadow.copy(alpha = 0.4f), 0.75f)
                }

                fun sleeveCylinder(x: Float, w: Float, h: Float, corner: Float, gradient: List<Color>) {
                    val left = if (sign > 0f) x else -x - w
                    cylinder(left = left, top = -h / 2f, width = w, height = h, corner = corner, gradient = gradient)
                }

                sleeveCylinder(82f, 81f, 13f, 2f, chrome)
                sleeveCylinder(82f, 6f, 24f, 2f, chrome)
                sleeveCylinder(159f, 3f, 13f, 0.8f, chrome)

                if (loading != null) {
                    if (animatedLoading <= 0f) continue
                    val fraction = min(1f, animatedLoading)
                    val width = min(1f, fraction * 18f) * 10f + fraction * 39f
                    val height = min(1f, fraction * 18f) * 36f + sqrt(fraction) * 58f
                    sleeveCylinder(89f, width, height, 3f, bevelColors)
                    sleeveCylinder(89f, 5f, height, 1.8f, rimColors)
                    sleeveCylinder(90f + width, 6f, 22f, 1.5f, chrome)
                    continue
                }

                val gap = max(0f, 1f - animatedAssembly)
                val stack = listOf(
                    Triple(89f, 15f, 94f),
                    Triple(105f, 14f, 87f),
                    Triple(120f, 11f, 69f),
                    Triple(132f, 7f, 42f),
                )
                for ((start, w, h) in stack) {
                    val x = start + gap * (110f + (start - 89f) * 2.5f)
                    sleeveCylinder(x, w, h, 3f, plateColors)
                    sleeveCylinder(x + 2f, w - 3f, h - 1f, 2f, bevelColors)
                }
                sleeveCylinder(89f + 110f * gap, 5f, 94f, 1.8f, rimColors)
                sleeveCylinder(141f + 240f * gap, 6f, 22f, 1.5f, chrome)
            }
        }
    }
}
