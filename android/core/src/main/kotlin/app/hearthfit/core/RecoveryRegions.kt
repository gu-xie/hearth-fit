package app.hearthfit.core

import java.time.Instant
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class RecoveryOrder(val rawValue: String) {
    group("By group"),
    lowest("Lowest first"),
    recent("Most recent");

    fun sorted(levels: Map<Muscle, Int>, latest: Map<Muscle, Instant>): List<Muscle> = when (this) {
        group -> Muscle.entries.toList()
        lowest -> Muscle.entries.sortedBy { levels[it] ?: 101 }
        recent -> Muscle.entries.sortedByDescending { latest[it] ?: Instant.MIN }
    }
}

enum class RecoverySide(val rawValue: String) {
    front("front"),
    back("back");

    val title: String
        get() = if (this == front) "Front" else "Back"

    val groups: List<Muscle>
        get() = when (this) {
            front -> listOf(
                Muscle.chest,
                Muscle.shoulders,
                Muscle.biceps,
                Muscle.core,
                Muscle.quads,
            )

            back -> listOf(
                Muscle.back,
                Muscle.shoulders,
                Muscle.triceps,
                Muscle.glutes,
                Muscle.hamstrings,
                Muscle.calves,
            )
        }
}

/**
 * A single projection supplies both the visible pixels and the touch regions.
 * Choosing Skip in the strength profile always uses the neutral illustration.
 */
data class RecoveryAtlas(
    val side: RecoverySide,
    val sex: StrengthProfile.Sex? = null,
) {
    fun filename(muscle: Muscle? = null): String {
        val model = when (sex) {
            StrengthProfile.Sex.female -> "female"
            StrengthProfile.Sex.male -> "male"
            null -> "neutral"
        }
        val suffix = if (muscle != null) "-${muscle.rawValue}" else ""
        return "recovery-$model-${side.rawValue}$suffix.png"
    }

    fun assetPath(muscle: Muscle? = null): String = "recovery/${filename(muscle)}"
}

/**
 * Pure JVM alpha channel buffer (row-major, 1 unsigned byte per pixel) so both
 * JVM unit tests and Android Bitmaps can feed masks into [MuscleHitMap] without
 * pulling android.graphics into `:core`.
 */
data class AlphaMask(
    val width: Int,
    val height: Int,
    val alpha: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AlphaMask) return false
        return width == other.width && height == other.height && alpha.contentEquals(other.alpha)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + alpha.contentHashCode()
        return result
    }
}

/**
 * Sample the very same alpha masks as the displayed layers, including both
 * limbs. Only build the small hit map when the user first touches a figure.
 */
class MuscleHitMap(
    side: RecoverySide,
    maskProvider: (Muscle) -> AlphaMask?,
) {
    private val pixels: Array<Muscle?>

    init {
        val total = GRID_WIDTH * GRID_HEIGHT
        val map = arrayOfNulls<Muscle>(total)
        val strongest = IntArray(total) { ALPHA_THRESHOLD }

        for (muscle in side.groups) {
            val layer = maskProvider(muscle) ?: continue
            if (layer.width <= 0 || layer.height <= 0) continue
            if (layer.alpha.size < layer.width * layer.height) continue

            val sampled = resampleAlpha(layer, GRID_WIDTH, GRID_HEIGHT)
            for (i in 0 until total) {
                val alpha = sampled[i]
                if (alpha > strongest[i]) {
                    map[i] = muscle
                    strongest[i] = alpha
                }
            }
        }
        pixels = map
    }

    fun muscle(x: Double, y: Double, width: Double, height: Double): Muscle? {
        if (!x.isFiniteDouble() || !y.isFiniteDouble() ||
            !width.isFiniteDouble() || !height.isFiniteDouble() ||
            width <= 0.0 || height <= 0.0 ||
            x < 0.0 || x >= width || y < 0.0 || y >= height
        ) {
            return null
        }

        val gx = min(GRID_WIDTH - 1, max(0, (x / width * GRID_WIDTH.toDouble()).toInt()))
        val gy = min(GRID_HEIGHT - 1, max(0, (y / height * GRID_HEIGHT.toDouble()).toInt()))
        pixels[gy * GRID_WIDTH + gx]?.let { return it }

        // Allow a miss of up to 10 points on narrow limbs. On compact
        // maps cap the reach at 1/16 of the figure width so a tap in
        // the space between the lower legs stays on the background.
        val reach = min(GRID_WIDTH.toDouble() / 16.0, 10.0 * GRID_WIDTH.toDouble() / width)
        val radius = ceil(reach).toInt()
        var best = (reach * reach).toInt() + 1
        var nearest: Muscle? = null

        val rowStart = max(0, gy - radius)
        val rowEnd = min(GRID_HEIGHT - 1, gy + radius)
        val colStart = max(0, gx - radius)
        val colEnd = min(GRID_WIDTH - 1, gx + radius)

        for (row in rowStart..rowEnd) {
            for (column in colStart..colEnd) {
                val dr = row - gy
                val dc = column - gx
                val distance = dr * dr + dc * dc
                if (distance < best) {
                    val target = pixels[row * GRID_WIDTH + column]
                    if (target != null) {
                        best = distance
                        nearest = target
                    }
                }
            }
        }
        return nearest
    }

    fun muscle(x: Float, y: Float, width: Float, height: Float): Muscle? =
        muscle(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble())

    companion object {
        const val GRID_WIDTH: Int = 96
        const val GRID_HEIGHT: Int = GRID_WIDTH * 2
        private const val ALPHA_THRESHOLD: Int = 80

        private fun resampleAlpha(mask: AlphaMask, dstW: Int, dstH: Int): IntArray {
            val srcW = mask.width
            val srcH = mask.height
            val src = mask.alpha
            val out = IntArray(dstW * dstH)

            if (srcW == dstW && srcH == dstH) {
                for (i in out.indices) {
                    out[i] = src[i].toInt() and 0xFF
                }
                return out
            }

            val scaleX = srcW.toDouble() / dstW.toDouble()
            val scaleY = srcH.toDouble() / dstH.toDouble()

            if (scaleX >= 1.0 && scaleY >= 1.0) {
                // Area-weighted box filter downsampling (matches CoreGraphics CGContext.draw).
                for (dy in 0 until dstH) {
                    val sy0 = dy * scaleY
                    val sy1 = (dy + 1) * scaleY
                    val iy0 = max(0, floor(sy0).toInt())
                    val iy1 = min(srcH - 1, ceil(sy1).toInt() - 1)
                    for (dx in 0 until dstW) {
                        val sx0 = dx * scaleX
                        val sx1 = (dx + 1) * scaleX
                        val ix0 = max(0, floor(sx0).toInt())
                        val ix1 = min(srcW - 1, ceil(sx1).toInt() - 1)

                        var sum = 0.0
                        var weightSum = 0.0
                        for (sy in iy0..iy1) {
                            val wy = min(sy + 1.0, sy1) - max(sy.toDouble(), sy0)
                            if (wy <= 0.0) continue
                            val rowOffset = sy * srcW
                            for (sx in ix0..ix1) {
                                val wx = min(sx + 1.0, sx1) - max(sx.toDouble(), sx0)
                                if (wx <= 0.0) continue
                                val w = wx * wy
                                sum += (src[rowOffset + sx].toInt() and 0xFF) * w
                                weightSum += w
                            }
                        }
                        out[dy * dstW + dx] = if (weightSum > 0.0) {
                            min(255, max(0, floor(sum / weightSum + 0.5).toInt()))
                        } else {
                            0
                        }
                    }
                }
            } else {
                // Bilinear sampling for smaller synthetic test masks.
                for (dy in 0 until dstH) {
                    val sy = ((dy + 0.5) * scaleY - 0.5).coerceIn(0.0, (srcH - 1).toDouble())
                    val y0 = floor(sy).toInt()
                    val y1 = min(srcH - 1, y0 + 1)
                    val fy = sy - y0
                    for (dx in 0 until dstW) {
                        val sx = ((dx + 0.5) * scaleX - 0.5).coerceIn(0.0, (srcW - 1).toDouble())
                        val x0 = floor(sx).toInt()
                        val x1 = min(srcW - 1, x0 + 1)
                        val fx = sx - x0

                        val a00 = src[y0 * srcW + x0].toInt() and 0xFF
                        val a10 = src[y0 * srcW + x1].toInt() and 0xFF
                        val a01 = src[y1 * srcW + x0].toInt() and 0xFF
                        val a11 = src[y1 * srcW + x1].toInt() and 0xFF

                        val top = a00 + (a10 - a00) * fx
                        val bottom = a01 + (a11 - a01) * fx
                        val value = top + (bottom - top) * fy
                        out[dy * dstW + dx] = min(255, max(0, floor(value + 0.5).toInt()))
                    }
                }
            }
            return out
        }
    }
}
