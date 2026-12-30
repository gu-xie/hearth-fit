package app.hearthfit.android.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import app.hearthfit.core.TrainingError
import app.hearthfit.core.TrainingException
import app.hearthfit.core.TravelRack
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * On-device dumbbell rack OCR powered by bundled Google ML Kit Latin text recognition.
 * Zero photos or recognized strings ever leave the device.
 */
object RackOcr {
    private const val MAX_SOURCE_BYTES = 32L * 1_024L * 1_024L
    private const val MAX_PIXEL_DIMENSION = 2_048
    private const val MAX_CANDIDATE_LINES = 120

    suspend fun read(context: Context, uri: Uri): List<Double> = withContext(Dispatchers.Default) {
        val appContext = context.applicationContext
        verifySourceSize(appContext, uri)
        val bitmap = decodeDownsampledBitmap(appContext, uri)
            ?: throw TrainingException(TrainingError.invalidGym)
        try {
            recognizeWeights(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun read(bitmap: Bitmap): List<Double> = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw TrainingException(TrainingError.invalidGym)
        }
        val prepared = downsampleIfNeeded(bitmap)
        try {
            recognizeWeights(prepared)
        } finally {
            if (prepared !== bitmap) {
                prepared.recycle()
            }
        }
    }

    private suspend fun recognizeWeights(bitmap: Bitmap): List<Double> {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = suspendCancellableCoroutine<Text> { continuation ->
                recognizer.process(image)
                    .addOnSuccessListener { text ->
                        if (continuation.isActive) continuation.resume(text)
                    }
                    .addOnFailureListener {
                        if (continuation.isActive) {
                            continuation.resumeWithException(TrainingException(TrainingError.invalidGym))
                        }
                    }
                    .addOnCanceledListener {
                        continuation.cancel()
                    }
                continuation.invokeOnCancellation {
                    runCatching { recognizer.close() }
                }
            }
            val lines = extractCandidateLines(result)
            return TravelRack.candidates(lines)
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun extractCandidateLines(visionText: Text): List<String> {
        val lines = ArrayList<String>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val rawLine = line.text.trim()
                if (rawLine.isNotEmpty() && lines.size < MAX_CANDIDATE_LINES) {
                    lines.add(rawLine)
                }
                // Adjacent dumbbells on a horizontal shelf can merge into one OCR line;
                // include numeric element tokens so each dumbbell label is still considered.
                if (line.elements.size > 1) {
                    for (element in line.elements) {
                        val token = element.text.trim()
                        if (token.isNotEmpty() && token.any { it.isDigit() } && lines.size < MAX_CANDIDATE_LINES) {
                            lines.add(token)
                        }
                    }
                }
            }
        }
        return lines
    }

    private fun verifySourceSize(context: Context, uri: Uri) {
        val declaredLength = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull() ?: -1L
        if (declaredLength > MAX_SOURCE_BYTES) {
            throw TrainingException(TrainingError.invalidGym)
        }
    }

    private fun decodeDownsampledBitmap(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val width = info.size.width
                    val height = info.size.height
                    val longest = max(width, height)
                    if (longest > MAX_PIXEL_DIMENSION && longest > 0) {
                        val scale = MAX_PIXEL_DIMENSION.toFloat() / longest.toFloat()
                        decoder.setTargetSize(
                            max(1, (width * scale).roundToInt()),
                            max(1, (height * scale).roundToInt()),
                        )
                    }
                }
            }.getOrNull()
        }
        return decodeLegacyBitmap(context, uri)
    }

    private fun decodeLegacyBitmap(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > MAX_PIXEL_DIMENSION) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: return null

        val rotationDegrees = readExifRotation(context, uri)
        val rotated = if (rotationDegrees != 0f) {
            val matrix = Matrix().apply { postRotate(rotationDegrees) }
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (transformed !== decoded) decoded.recycle()
            transformed
        } else {
            decoded
        }
        val scaled = downsampleIfNeeded(rotated)
        if (scaled !== rotated) rotated.recycle()
        return scaled
    }

    private fun readExifRotation(context: Context, uri: Uri): Float = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
    }.getOrDefault(0f)

    private fun downsampleIfNeeded(bitmap: Bitmap): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= MAX_PIXEL_DIMENSION) return bitmap
        val scale = MAX_PIXEL_DIMENSION.toFloat() / longest.toFloat()
        val targetW = max(1, (bitmap.width * scale).roundToInt())
        val targetH = max(1, (bitmap.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
