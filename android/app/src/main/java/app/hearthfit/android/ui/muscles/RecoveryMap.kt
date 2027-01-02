package app.hearthfit.android.ui.muscles

import app.hearthfit.android.ui.health.LocalReplica
import app.hearthfit.android.ui.health.trainingLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.AlphaMask
import app.hearthfit.core.Muscle
import app.hearthfit.core.MuscleHitMap
import app.hearthfit.core.RecoveryAtlas
import app.hearthfit.core.RecoverySide
import app.hearthfit.core.StrengthProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Use the same 5-stop 0–100% scale for the anatomy, the legend, and the list.
 * Missing data stays on the uncolored model, separate from an actual estimate of zero.
 */
object RecoveryPalette {
    private data class Rgb(val r: Double, val g: Double, val b: Double)

    private val stops: List<Rgb> = listOf(
        Rgb(255.0, 135.0, 77.0),
        Rgb(249.0, 125.0, 119.0),
        Rgb(178.0, 133.0, 249.0),
        Rgb(91.0, 161.0, 255.0),
        Rgb(73.0, 218.0, 255.0),
    )

    fun tint(level: Int): Color {
        val clamped = min(100, max(0, level))
        val t = clamped.toDouble() * (stops.size - 1).toDouble() / 100.0
        val index = min(t.toInt(), stops.size - 2)
        val frac = t - index.toDouble()
        val a = stops[index]
        val b = stops[index + 1]
        return Color(
            red = ((a.r + (b.r - a.r) * frac) / 255.0).toFloat(),
            green = ((a.g + (b.g - a.g) * frac) / 255.0).toFloat(),
            blue = ((a.b + (b.b - a.b) * frac) / 255.0).toFloat(),
            alpha = 1f,
        )
    }

    fun gradientBrush(): Brush = Brush.horizontalGradient(
        colors = listOf(0, 25, 50, 75, 100).map(::tint),
    )
}

@Composable
fun RecoveryMeter(
    level: Int,
    modifier: Modifier = Modifier,
) {
    val fraction = (level.coerceIn(0, 100) / 100f)
    Box(
        modifier = modifier
            .height(5.dp)
            .clip(CircleShape)
            .background(Brand.separator)
            .clearAndSetSemantics {},
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(RecoveryPalette.tint(level)),
        )
    }
}

internal data class LoadedAtlasLayers(
    val base: ImageBitmap?,
    val muscles: Map<Muscle, ImageBitmap>,
)

internal object RecoveryAssetCache {
    private val imageCache = ConcurrentHashMap<String, ImageBitmap>()
    private val hitMapCache = ConcurrentHashMap<RecoveryAtlas, MuscleHitMap>()

    fun cachedLayers(atlas: RecoveryAtlas): LoadedAtlasLayers? {
        val base = imageCache[atlas.assetPath()] ?: return null
        val muscles = LinkedHashMap<Muscle, ImageBitmap>(atlas.side.groups.size)
        for (muscle in atlas.side.groups) {
            val layer = imageCache[atlas.assetPath(muscle)] ?: return null
            muscles[muscle] = layer
        }
        return LoadedAtlasLayers(base = base, muscles = muscles)
    }

    fun hitMapOrNull(atlas: RecoveryAtlas): MuscleHitMap? = hitMapCache[atlas]

    fun cachedHitMap(atlas: RecoveryAtlas): MuscleHitMap? = hitMapOrNull(atlas)

    fun loadLayers(context: Context, atlas: RecoveryAtlas): LoadedAtlasLayers {
        val base = decodeImage(context, atlas.assetPath())
        val muscles = LinkedHashMap<Muscle, ImageBitmap>(atlas.side.groups.size)
        for (muscle in atlas.side.groups) {
            decodeImage(context, atlas.assetPath(muscle))?.let { muscles[muscle] = it }
        }
        return LoadedAtlasLayers(base = base, muscles = muscles)
    }

    fun loadHitMap(context: Context, atlas: RecoveryAtlas): MuscleHitMap {
        hitMapCache[atlas]?.let { return it }
        val built = MuscleHitMap(atlas.side) { muscle ->
            decodeAlphaMask(context, atlas.assetPath(muscle))
        }
        hitMapCache.putIfAbsent(atlas, built)
        return hitMapCache[atlas] ?: built
    }

    private fun decodeBitmap(context: Context, assetPath: String): Bitmap? = runCatching {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        context.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
    }.getOrNull()

    private fun decodeImage(context: Context, assetPath: String): ImageBitmap? {
        imageCache[assetPath]?.let { return it }
        val bitmap = decodeBitmap(context, assetPath) ?: return null
        val image = bitmap.asImageBitmap()
        imageCache.putIfAbsent(assetPath, image)
        return imageCache[assetPath] ?: image
    }

    private fun decodeAlphaMask(context: Context, assetPath: String): AlphaMask? {
        val bitmap = decodeBitmap(context, assetPath) ?: return null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        // Also populate image cache so we don't decode twice when hit map is built first.
        imageCache.putIfAbsent(assetPath, bitmap.asImageBitmap())
        val alpha = ByteArray(width * height) { i ->
            ((pixels[i] ushr 24) and 0xFF).toByte()
        }
        return AlphaMask(width = width, height = height, alpha = alpha)
    }
}

@Composable
private fun rememberAtlasLayers(atlas: RecoveryAtlas): LoadedAtlasLayers {
    val context = LocalContext.current.applicationContext
    val initial = remember(atlas) {
        RecoveryAssetCache.cachedLayers(atlas) ?: LoadedAtlasLayers(null, emptyMap())
    }
    var state by remember { mutableStateOf(initial) }
    LaunchedEffect(atlas) {
        if (state.base == null || state.muscles.size < atlas.side.groups.size) {
            state = withContext(Dispatchers.IO) {
                RecoveryAssetCache.loadLayers(context, atlas)
            }
        }
    }
    return state
}

@Composable
private fun AnatomyCanvas(
    atlas: RecoveryAtlas,
    levels: Map<Muscle, Int>,
    modifier: Modifier = Modifier,
    focus: Muscle? = null,
) {
    val isDark = Brand.isDark
    val layers = rememberAtlasLayers(atlas)

    Canvas(
        modifier = modifier
            .aspectRatio(0.5f)
            .clearAndSetSemantics {},
    ) {
        val dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        if (dstSize.width <= 0 || dstSize.height <= 0) return@Canvas

        layers.base?.let { base ->
            val gray = if (focus == null) (if (isDark) 0.88f else 1f) else 0.68f
            val baseTint = Color(red = gray, green = gray, blue = gray, alpha = 1f)
            drawImage(
                image = base,
                dstOffset = IntOffset.Zero,
                dstSize = dstSize,
                colorFilter = ColorFilter.tint(baseTint, BlendMode.Modulate),
            )
        }

        for (muscle in atlas.side.groups) {
            val shouldDraw = focus == muscle || (focus == null && levels[muscle] != null)
            if (!shouldDraw) continue
            val layer = layers.muscles[muscle] ?: continue
            val tint = levels[muscle]?.let(RecoveryPalette::tint) ?: Color.White
            drawImage(
                image = layer,
                dstOffset = IntOffset.Zero,
                dstSize = dstSize,
                colorFilter = ColorFilter.tint(tint, BlendMode.Modulate),
            )
        }
    }
}

private data class MuscleCrop(
    val side: RecoverySide,
    val x: Float,
    val y: Float,
    val width: Float,
)

/**
 * A close-up uses the exact same anatomy and lighting as the full map.
 */
@Composable
fun MusclePortrait(
    muscle: Muscle,
    level: Int?,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val sex = store.log.strengthProfile?.sex
    val crop = remember(muscle, sex) {
        // Arm positions move with the shoulder sockets on each model.
        val inset = when (sex) {
            StrengthProfile.Sex.male -> 0f
            null -> 0.016f
            StrengthProfile.Sex.female -> 0.032f
        }
        when (muscle) {
            Muscle.chest -> MuscleCrop(RecoverySide.front, 0.50f, 0.232f, 0.54f)
            Muscle.shoulders -> MuscleCrop(RecoverySide.front, 0.28f + inset, 0.217f, 0.35f)
            Muscle.triceps -> MuscleCrop(RecoverySide.back, 0.25f + inset, 0.290f, 0.33f)
            Muscle.back -> MuscleCrop(RecoverySide.back, 0.50f, 0.271f, 0.62f)
            Muscle.biceps -> MuscleCrop(RecoverySide.front, 0.24f + inset, 0.295f, 0.34f)
            Muscle.core -> MuscleCrop(RecoverySide.front, 0.50f, 0.363f, 0.40f)
            Muscle.quads -> MuscleCrop(RecoverySide.front, 0.50f, 0.572f, 0.52f)
            Muscle.glutes -> MuscleCrop(RecoverySide.back, 0.50f, 0.475f, 0.46f)
            Muscle.hamstrings -> MuscleCrop(RecoverySide.back, 0.50f, 0.580f, 0.52f)
            Muscle.calves -> MuscleCrop(RecoverySide.back, 0.50f, 0.798f, 0.49f)
        }
    }
    val atlas = remember(crop.side, sex) { RecoveryAtlas(side = crop.side, sex = sex) }
    val layers = rememberAtlasLayers(atlas)
    val shape = remember { RoundedCornerShape(11.dp) }

    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(Brand.raised, shape)
            .clipToBounds()
            .clearAndSetSemantics {},
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val figWidth = size.width / crop.width
        val figHeight = figWidth * 2f
        val left = (size.width / 2f - figWidth * crop.x).roundToInt()
        val top = (size.height / 2f - figHeight * crop.y).roundToInt()
        val dstOffset = IntOffset(left, top)
        val dstSize = IntSize(figWidth.roundToInt(), figHeight.roundToInt())
        if (dstSize.width <= 0 || dstSize.height <= 0) return@Canvas

        layers.base?.let { base ->
            val dim = Color(0.68f, 0.68f, 0.68f, 1f)
            drawImage(
                image = base,
                dstOffset = dstOffset,
                dstSize = dstSize,
                colorFilter = ColorFilter.tint(dim, BlendMode.Modulate),
            )
        }
        layers.muscles[muscle]?.let { layer ->
            val tint = level?.let(RecoveryPalette::tint) ?: Color.White
            drawImage(
                image = layer,
                dstOffset = dstOffset,
                dstSize = dstSize,
                colorFilter = ColorFilter.tint(tint, BlendMode.Modulate),
            )
        }
    }
}

@Composable
private fun RecoveryFigure(
    side: RecoverySide,
    levels: Map<Muscle, Int>,
    enlarged: Boolean = false,
    onSelect: (Muscle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val isDark = Brand.isDark
    val density = LocalDensity.current.density
    val context = LocalContext.current.applicationContext
    val sex = store.log.strengthProfile?.sex
    val atlas = remember(side, sex) { RecoveryAtlas(side = side, sex = sex) }
    var hitMap by remember(atlas) { mutableStateOf(RecoveryAssetCache.hitMapOrNull(atlas)) }
    val currentOnSelect by rememberUpdatedState(onSelect)

    LaunchedEffect(atlas) {
        if (hitMap == null) {
            hitMap = withContext(Dispatchers.Default) {
                RecoveryAssetCache.loadHitMap(context, atlas)
            }
        }
    }

    val a11yActions = remember(side, levels, onSelect) {
        side.groups.map { muscle ->
            val estimate = levels[muscle]?.let { "$it%" } ?: "No estimate"
            CustomAccessibilityAction("${muscle.rawValue}, $estimate") {
                onSelect(muscle)
                true
            }
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(0.5f)
            .testTag(if (enlarged) "enlargedRecoveryMap.${side.rawValue}" else "recoveryMap.${side.rawValue}")
            .semantics {
                contentDescription = if (enlarged) {
                    "Enlarged ${side.rawValue} muscle map"
                } else {
                    "${side.title} muscle map"
                }
                role = Role.Image
                customActions = a11yActions
            }
            .pointerInput(atlas, hitMap, density) {
                detectTapGestures { offset ->
                    val resolvedMap = hitMap ?: RecoveryAssetCache.hitMapOrNull(atlas) ?: return@detectTapGestures
                    val xDp = offset.x / density
                    val yDp = offset.y / density
                    val wDp = size.width / density
                    val hDp = size.height / density
                    resolvedMap.muscle(xDp, yDp, wDp, hDp)?.let(currentOnSelect)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Subtle grounded elliptical shadow beneath the figure.
        Canvas(modifier = Modifier.fillMaxSize().clearAndSetSemantics {}) {
            val shadowWidth = size.width * 0.63f
            val shadowHeight = (size.height * 0.028f).coerceAtLeast(4f)
            val center = Offset(size.width / 2f, size.height * 0.98f)
            val alpha = if (isDark) 0.43f else 0.18f
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = alpha), Color.Transparent),
                    center = center,
                    radius = (shadowWidth / 2f).coerceAtLeast(1f),
                ),
                topLeft = Offset(center.x - shadowWidth / 2f, center.y - shadowHeight / 2f),
                size = Size(shadowWidth, shadowHeight),
            )
        }
        AnatomyCanvas(
            atlas = atlas,
            levels = levels,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun RecoveryKey(
    empty: Boolean,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    if (empty) {
        Text(
            text = "Log a work set to start.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.text,
            modifier = modifier.fillMaxWidth(),
        )
    } else {
        val semanticsMod = modifier.clearAndSetSemantics {
            contentDescription = "Recovery estimates range from zero to 100 percent. Gray means no estimate."
        }
        val gradientBar: @Composable () -> Unit = {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = if (largeType) Modifier.fillMaxWidth() else Modifier,
                ) {
                    Text(
                        text = "0%",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium).tabular,
                        color = Brand.secondary,
                    )
                    Box(
                        modifier = Modifier
                            .then(if (largeType) Modifier.weight(1f) else Modifier.widthIn(min = 96.dp).weight(1f, fill = true))
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(RecoveryPalette.gradientBrush()),
                    )
                    Text(
                        text = "100%",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium).tabular,
                        color = Brand.secondary,
                    )
                }
            }
        }
        val noEstimateBadge: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Brand.control),
                )
                Text(
                    text = "No estimate",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.secondary,
                )
            }
        }

        if (largeType) {
            Column(
                modifier = semanticsMod.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                gradientBar()
                noEstimateBadge()
            }
        } else {
            Row(
                modifier = semanticsMod.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) { gradientBar() }
                noEstimateBadge()
            }
        }
    }
}

@Composable
private fun AnatomyBackdrop(
    modifier: Modifier = Modifier,
) {
    val surface = Brand.surface
    val accent = Brand.accent
    val isDark = Brand.isDark
    Canvas(modifier = modifier.clearAndSetSemantics {}) {
        drawRect(color = surface)
        val radius = max(size.width, size.height) * 0.7f
        if (radius > 0f) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = if (isDark) 0.105f else 0.09f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.42f),
                    radius = radius,
                ),
            )
        }
    }
}

@Composable
fun RecoveryMap(
    levels: Map<Muscle, Int>,
    onSelect: (Muscle) -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val cardShape = remember { RoundedCornerShape(18.dp) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("muscles.map")
            .clip(cardShape),
    ) {
        AnatomyBackdrop(modifier = Modifier.matchParentSize())

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 15.dp, end = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SectionHeading("Estimated recovery")
                    if (!largeType) {
                        Text(
                            text = "Tap a muscle for details",
                            style = MaterialTheme.typography.labelSmall,
                            color = Brand.secondary,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                IconButton(
                    onClick = onExpand,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("muscles.expand"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = "Enlarge muscle map",
                        tint = Brand.accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .aspectRatio(1.23f),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RecoverySide.entries.forEach { side ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center,
                        ) {
                            RecoveryFigure(
                                side = side,
                                levels = levels,
                                onSelect = onSelect,
                                modifier = Modifier.fillMaxHeight(),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .widthIn(max = 500.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                RecoverySide.entries.forEach { side ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clearAndSetSemantics {},
                        contentAlignment = Alignment.Center,
                    ) {
                        IndexLabel(side.title)
                    }
                }
            }

            RecoveryKey(
                empty = levels.isEmpty(),
                modifier = Modifier
                    .padding(horizontal = 15.dp)
                    .padding(top = 7.dp, bottom = 14.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnlargedRecoveryMapSheet(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val rev = rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    var side by remember { mutableStateOf(RecoverySide.front) }
    var selectedMuscle by remember { mutableStateOf<Muscle?>(null) }
    var clock by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            clock = Instant.now()
        }
    }

    val replica = LocalReplica.current
    val levels = remember(rev, replica, healthState, clock) {
        val now = maxOf(clock, Instant.now())
        replica?.trainingLog(store.log)?.recovery(now, emptyList()) ?: store.log.recovery(now, store.recoveryActivities)
    }

    BackHandler(onBack = onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        AnatomyBackdrop(modifier = Modifier.fillMaxSize())
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "Estimated recovery",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("enlargedRecovery.done"),
                        ) {
                            Text("Done", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = Brand.text,
                        actionIconContentColor = Brand.accent,
                    ),
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .testTag("recoveryView"),
                ) {
                    RecoverySide.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = side == option,
                            onClick = { side = option },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = RecoverySide.entries.size,
                            ),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = Brand.accent,
                                activeContentColor = Brand.onAccent,
                                inactiveContainerColor = Brand.surface,
                                inactiveContentColor = Brand.text,
                                activeBorderColor = Brand.accent,
                                inactiveBorderColor = Brand.separator,
                            ),
                        ) {
                            Text(option.title)
                        }
                    }
                }

                RecoveryFigure(
                    side = side,
                    levels = levels,
                    enlarged = true,
                    onSelect = { selectedMuscle = it },
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .heightIn(min = 420.dp, max = 660.dp),
                )

                Text(
                    text = "Tap a muscle to see its history.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )

                RecoveryKey(
                    empty = levels.isEmpty(),
                    modifier = Modifier.widthIn(max = 560.dp),
                )
            }
        }

        val picked = selectedMuscle
        if (picked != null) {
            MuscleHistorySheet(
                muscle = picked,
                onDismiss = { selectedMuscle = null },
            )
        }
    }
}
