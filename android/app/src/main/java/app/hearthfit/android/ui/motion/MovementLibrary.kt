package app.hearthfit.android.ui.motion

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide

/**
 * Thread-safe cached loader for bundled movement guides (`motion/ExerciseGuides.json`)
 * and transparent studio cover PNGs (`motion/demo-<exercise>.png`).
 */
object MovementLibrary {
    private const val GUIDES_ASSET_PATH = "motion/ExerciseGuides.json"
    private const val COVER_CACHE_MAX_KB = 24 * 1024 // ~24 MB (~55 decoded 360x300 RGBA bitmaps)

    private val guidesLock = Any()

    @Volatile
    private var cachedGuides: Map<Exercise, MovementGuide>? = null

    private val bitmapLock = Any()
    private val missingCovers = HashSet<Exercise>()
    private val coverCache = object : LruCache<Exercise, ImageBitmap>(COVER_CACHE_MAX_KB) {
        override fun sizeOf(key: Exercise, value: ImageBitmap): Int {
            // 4 bytes per pixel (ARGB_8888), expressed in KiB (minimum 1 KiB).
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun load(context: Context): Map<Exercise, MovementGuide> {
        cachedGuides?.let { return it }
        synchronized(guidesLock) {
            cachedGuides?.let { return it }
            val loaded = runCatching {
                context.applicationContext.assets.open(GUIDES_ASSET_PATH).use { stream ->
                    MovementGuide.catalog(stream.readBytes())
                }
            }.getOrElse { emptyMap() }
            if (loaded.isNotEmpty()) {
                cachedGuides = loaded
            }
            return loaded
        }
    }

    fun guide(context: Context, exercise: Exercise): MovementGuide? = load(context)[exercise]

    fun coverBitmap(context: Context, exercise: Exercise): ImageBitmap? {
        synchronized(bitmapLock) {
            coverCache.get(exercise)?.let { return it }
            if (exercise in missingCovers) return null
        }

        val decoded = runCatching {
            context.applicationContext.assets.open(MovementGuide.coverAssetPath(exercise)).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()

        synchronized(bitmapLock) {
            if (decoded != null) {
                coverCache.put(exercise, decoded)
            } else {
                missingCovers.add(exercise)
            }
        }
        return decoded
    }
}
