package app.hearthfit.android.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import app.hearthfit.android.R
import app.hearthfit.core.TrainingGroup
import androidx.compose.foundation.isSystemInDarkTheme

/**
 * Blue Steel semantic tokens synced 1:1 from `design/brand/palettes.json`.
 */
@Immutable
data class HearthColors(
    val canvas: Color,
    val surface: Color,
    val raised: Color,
    val text: Color,
    val secondary: Color,
    val separator: Color,
    val control: Color,
    val accent: Color,
    val onAccent: Color,
    val success: Color,
    val caution: Color,
    val danger: Color,
    val push: Color,
    val pull: Color,
    val legs: Color,
    val isDark: Boolean,
) {
    fun colorFor(group: TrainingGroup): Color = when (group) {
        TrainingGroup.push -> push
        TrainingGroup.pull -> pull
        TrainingGroup.legs -> legs
        TrainingGroup.core -> success
    }
}

val LightHearthColors: HearthColors = LightPaletteProvisional.brandColors

val DarkHearthColors = HearthColors(
    canvas = Color(0xFF0B111B),
    surface = Color(0xFF151E2C),
    raised = Color(0xFF202D40),
    text = Color(0xFFF4F8FF),
    secondary = Color(0xFFAAB9CD),
    separator = Color(0xFF304055),
    control = Color(0xFF8598AE),
    accent = Color(0xFF69CEFF),
    onAccent = Color(0xFF071828),
    success = Color(0xFF72DDB6),
    caution = Color(0xFFF6C567),
    danger = Color(0xFFFF92A1),
    push = Color(0xFF69CEFF),
    pull = Color(0xFFBCA6FF),
    legs = Color(0xFFFFB47E),
    isDark = true,
)

val LocalHearthColors = staticCompositionLocalOf { LightHearthColors }

/**
 * Convenience accessor mirroring iOS `Brand.*` tokens inside any composable tree
 * wrapped in [HearthFitTheme].
 */
object Brand {
    val colors: HearthColors
        @Composable
        @ReadOnlyComposable
        get() = LocalHearthColors.current

    val canvas: Color
        @Composable @ReadOnlyComposable get() = colors.canvas

    val surface: Color
        @Composable @ReadOnlyComposable get() = colors.surface

    val raised: Color
        @Composable @ReadOnlyComposable get() = colors.raised

    val text: Color
        @Composable @ReadOnlyComposable get() = colors.text

    val secondary: Color
        @Composable @ReadOnlyComposable get() = colors.secondary

    val separator: Color
        @Composable @ReadOnlyComposable get() = colors.separator

    val control: Color
        @Composable @ReadOnlyComposable get() = colors.control

    val accent: Color
        @Composable @ReadOnlyComposable get() = colors.accent

    val onAccent: Color
        @Composable @ReadOnlyComposable get() = colors.onAccent

    val success: Color
        @Composable @ReadOnlyComposable get() = colors.success

    val caution: Color
        @Composable @ReadOnlyComposable get() = colors.caution

    val danger: Color
        @Composable @ReadOnlyComposable get() = colors.danger

    val push: Color
        @Composable @ReadOnlyComposable get() = colors.push

    val pull: Color
        @Composable @ReadOnlyComposable get() = colors.pull

    val legs: Color
        @Composable @ReadOnlyComposable get() = colors.legs

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = colors.isDark

    val plateShadow: Color
        @Composable @ReadOnlyComposable
        get() = if (colors.isDark) {
            Color(0xFF04080F).copy(alpha = 0.35f)
        } else {
            LightPaletteProvisional.health.plateShadow
        }

    @Composable
    @ReadOnlyComposable
    fun color(group: TrainingGroup): Color = colors.colorFor(group)
}

const val TabularFontFeatureSettings = "tnum"

val TextStyle.tabular: TextStyle
    get() = copy(fontFeatureSettings = TabularFontFeatureSettings)

fun hearthMaterialColorScheme(colors: HearthColors) = if (colors.isDark) {
    darkColorScheme(
        primary = colors.accent,
        onPrimary = colors.onAccent,
        primaryContainer = colors.raised,
        onPrimaryContainer = colors.text,
        secondary = colors.pull,
        onSecondary = colors.onAccent,
        secondaryContainer = colors.raised,
        onSecondaryContainer = colors.text,
        tertiary = colors.legs,
        onTertiary = colors.onAccent,
        tertiaryContainer = colors.raised,
        onTertiaryContainer = colors.text,
        background = colors.canvas,
        onBackground = colors.text,
        surface = colors.surface,
        onSurface = colors.text,
        surfaceVariant = colors.raised,
        onSurfaceVariant = colors.secondary,
        surfaceContainerLowest = colors.canvas,
        surfaceContainerLow = colors.surface,
        surfaceContainer = colors.surface,
        surfaceContainerHigh = colors.raised,
        surfaceContainerHighest = colors.raised,
        outline = colors.separator,
        outlineVariant = colors.separator,
        error = colors.danger,
        onError = colors.onAccent,
    )
} else {
    lightColorScheme(
        primary = colors.accent,
        onPrimary = colors.onAccent,
        primaryContainer = colors.raised,
        onPrimaryContainer = colors.text,
        secondary = colors.pull,
        onSecondary = colors.onAccent,
        secondaryContainer = colors.raised,
        onSecondaryContainer = colors.text,
        tertiary = colors.legs,
        onTertiary = colors.onAccent,
        tertiaryContainer = colors.raised,
        onTertiaryContainer = colors.text,
        background = colors.canvas,
        onBackground = colors.text,
        surface = colors.surface,
        onSurface = colors.text,
        surfaceVariant = colors.raised,
        onSurfaceVariant = colors.secondary,
        surfaceContainerLowest = colors.canvas,
        surfaceContainerLow = colors.surface,
        surfaceContainer = colors.surface,
        surfaceContainerHigh = colors.raised,
        surfaceContainerHighest = colors.raised,
        outline = colors.separator,
        outlineVariant = colors.separator,
        error = colors.danger,
        onError = colors.onAccent,
    )
}

@Composable
fun HearthFitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val hearthColors = if (darkTheme) DarkHearthColors else LightHearthColors
    val colorScheme = remember(hearthColors) { hearthMaterialColorScheme(hearthColors) }

    CompositionLocalProvider(LocalHearthColors provides hearthColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography(),
        ) {
            CompositionLocalProvider(LocalContentColor provides hearthColors.text) {
                content()
            }
        }
    }
}

val LocalPrivacyConcealed = compositionLocalOf { false }

/**
 * Ref-counted controller for Activity-window `FLAG_SECURE` leases.
 * Used exclusively by pairing and recovery-key screens via [SecureScreenEffect]
 * so overlapping transitions never clear `FLAG_SECURE` early.
 */
class SecureWindowController(
    private val applyFlag: (Boolean) -> Unit,
) {
    private var activeLeases = 0

    val isSecure: Boolean
        get() = activeLeases > 0

    fun acquire() {
        activeLeases += 1
        if (activeLeases == 1) {
            applyFlag(true)
        }
    }

    fun release() {
        if (activeLeases <= 0) return
        activeLeases -= 1
        if (activeLeases == 0) {
            applyFlag(false)
        }
    }
}

val LocalSecureWindowController = compositionLocalOf<SecureWindowController?> { null }

private tailrec fun Context.findHostActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

private fun findDialogWindow(view: android.view.View): android.view.Window? =
    generateSequence(view.parent) { it.parent }
        .filterIsInstance<DialogWindowProvider>()
        .firstOrNull()
        ?.window

/**
 * Applies `FLAG_SECURE` strictly while this composable is mounted and clears it on dispose.
 * Reserve exclusively for Vault pairing and recovery-key display/entry screens; normal
 * foreground screens and dialogs remain screenshot-enabled.
 */
@Composable
fun SecureScreenEffect(
    enabled: Boolean = true,
) {
    if (!enabled) return
    // App windows follow the same opt-in policy, including nested dialogs.
    if (LocalAppAppearanceStore.current?.blockScreenshots?.collectAsState()?.value == false) return
    val controller = LocalSecureWindowController.current
    val view = LocalView.current
    val context = LocalContext.current

    DisposableEffect(controller, view, context) {
        val dialogWindow = findDialogWindow(view)
        val dialogHadSecure = dialogWindow != null &&
            (dialogWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (dialogWindow != null && !dialogHadSecure) {
            dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        val activityWindow = if (controller == null && dialogWindow == null) {
            context.findHostActivity()?.window
        } else {
            null
        }
        val activityHadSecure = activityWindow != null &&
            (activityWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (controller != null) {
            controller.acquire()
        } else if (activityWindow != null && !activityHadSecure) {
            activityWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        onDispose {
            if (dialogWindow != null && !dialogHadSecure) {
                dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            if (controller != null) {
                controller.release()
            } else if (activityWindow != null && !activityHadSecure) {
                activityWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}

@Composable
fun PrivacyShieldContent(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .pointerInput(Unit) {}
            .testTag("privacyShield")
            .clearAndSetSemantics { contentDescription = "Hearth Fit privacy cover" },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hearth_mark),
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = "Hearth Fit",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
            )
        }
    }
}

/**
 * Covers separate Compose `Dialog` windows with [PrivacyShieldContent] while the host
 * is paused/concealed. Foreground dialogs allow screenshots by default; set [secure]
 * to `true` ONLY for Vault pairing or recovery-key dialogs.
 */
@Composable
fun DialogPrivacyHost(
    fullScreen: Boolean = false,
    secure: Boolean = false,
    content: @Composable () -> Unit,
) {
    val concealed = LocalPrivacyConcealed.current
    val view = LocalView.current

    if (fullScreen) {
        SideEffect {
            val window = findDialogWindow(view)
            if (window != null) {
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
                window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    val params = window.attributes
                    params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    window.attributes = params
                }
                window.setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
                window.setDimAmount(0f)
            }
        }
    }

    if (secure) {
        SecureScreenEffect(enabled = true)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (concealed) {
            PrivacyShieldContent()
        }
    }
}

/**
 * Checks Android's global animator duration scale to honor "Remove animations" /
 * Reduce Motion across spring & transition effects.
 */
fun Context.isReduceMotionEnabled(): Boolean = runCatching {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

@Composable
fun isReduceMotionEnabled(): Boolean {
    val appContext = LocalContext.current.applicationContext
    var reduced by remember(appContext) { mutableStateOf(appContext.isReduceMotionEnabled()) }

    DisposableEffect(appContext) {
        val resolver = appContext.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = appContext.isReduceMotionEnabled()
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        runCatching {
            resolver.registerContentObserver(uri, false, observer)
        }
        reduced = appContext.isReduceMotionEnabled()
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }

    return reduced
}

/**
 * Builds the opposing chamfer polygon path shared by [PlateShape] and canvas diagrams.
 * Top-left and bottom-right cuts echo the shoulders of the H and F in the wordmark.
 */
fun platePath(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    cutPx: Float,
): Path {
    val w = width.coerceAtLeast(0f)
    val h = height.coerceAtLeast(0f)
    val d = minOf(cutPx.coerceAtLeast(0f), w / 3f, h / 3f)
    val right = left + w
    val bottom = top + h
    return Path().apply {
        moveTo(left + d, top)
        lineTo(right, top)
        lineTo(right, bottom - d)
        lineTo(right - d, bottom)
        lineTo(left, bottom)
        lineTo(left, top + d)
        close()
    }
}

/**
 * Two opposing cuts repeat the shoulders of the H and F in the wordmark.
 */
class PlateShape(val cut: Dp = 7.dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cutPx = with(density) { cut.toPx() }
        return Outline.Generic(
            platePath(left = 0f, top = 0f, width = size.width, height = size.height, cutPx = cutPx)
        )
    }

    override fun equals(other: Any?): Boolean = other is PlateShape && other.cut == cut
    override fun hashCode(): Int = cut.hashCode()
}

@Composable
fun HearthSignature(
    scale: Float = 1f,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = "Hearth Fit" },
        horizontalArrangement = Arrangement.spacedBy((4f * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_hearth_mark),
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size((31f * scale).dp),
        )
        Icon(
            painter = painterResource(R.drawable.ic_hearth_wordmark),
            contentDescription = null,
            tint = Brand.text,
            modifier = Modifier.size(width = (127f * scale).dp, height = (23f * scale).dp),
        )
    }
}

@Composable
fun MainActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = remember { PlateShape(cut = 9.dp) }
    val containerColor = if (enabled) Brand.accent else Brand.raised
    val contentColor = if (enabled) Brand.onAccent else Brand.secondary

    Row(
        modifier = modifier
            .then(if (largeType) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minHeight = 46.dp)
            .alpha(if (pressed && enabled) 0.76f else 1f)
            .clip(shape)
            .background(containerColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 17.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            ProvideTextStyle(
                MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                )
            ) {
                content()
            }
        }
    }
}

@Composable
fun MainActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    MainActionButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Text(text)
    }
}

@Composable
fun SectionHeading(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.35).sp,
        ),
        color = Brand.text,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
fun PageTitle(
    title: String,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = true,
) {
    Row(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minHeight = 44.dp)
            .semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_hearth_mark),
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
            ),
            color = Brand.text,
        )
    }
}

/**
 * Places [leading] and [trailing] on one horizontal row when both fit,
 * falling back to a left-aligned vertical stack when constrained or at large text sizes.
 * Equivalent to SwiftUI's `ViewThatFits(in: .horizontal)`.
 */
@Composable
fun FitRowOrColumn(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 2.dp,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier = modifier.fillMaxWidth()) { constraints ->
        val maxWidth = constraints.maxWidth
        val gapPx = horizontalSpacing.roundToPx()
        val stackGapPx = verticalSpacing.roundToPx()
        val loose = Constraints(
            minWidth = 0,
            maxWidth = Constraints.Infinity,
            minHeight = 0,
            maxHeight = constraints.maxHeight,
        )
        val leadInline = subcompose("leadInline", leading).map { it.measure(loose) }
        val trailInline = subcompose("trailInline", trailing).map { it.measure(loose) }
        val leadW = leadInline.maxOfOrNull { it.width } ?: 0
        val trailW = trailInline.maxOfOrNull { it.width } ?: 0
        val fitsRow = maxWidth == Constraints.Infinity || (leadW + gapPx + trailW <= maxWidth)

        if (fitsRow) {
            val leadH = leadInline.maxOfOrNull { it.height } ?: 0
            val trailH = trailInline.maxOfOrNull { it.height } ?: 0
            val height = maxOf(leadH, trailH)
            val width = if (maxWidth == Constraints.Infinity) leadW + gapPx + trailW else maxWidth
            layout(width, height) {
                leadInline.forEach { it.placeRelative(0, (height - it.height) / 2) }
                trailInline.forEach { it.placeRelative((width - it.width).coerceAtLeast(0), (height - it.height) / 2) }
            }
        } else {
            val stackConstraints = constraints.copy(minWidth = 0, minHeight = 0)
            val leadStacked = subcompose("leadStacked", leading).map { it.measure(stackConstraints) }
            val trailStacked = subcompose("trailStacked", trailing).map { it.measure(stackConstraints) }
            val leadH = leadStacked.maxOfOrNull { it.height } ?: 0
            val trailH = trailStacked.maxOfOrNull { it.height } ?: 0
            val width = if (maxWidth == Constraints.Infinity) {
                maxOf(
                    leadStacked.maxOfOrNull { it.width } ?: 0,
                    trailStacked.maxOfOrNull { it.width } ?: 0,
                )
            } else {
                maxWidth
            }
            val height = leadH + if (trailH > 0) stackGapPx + trailH else 0
            layout(width, height) {
                leadStacked.forEach { it.placeRelative(0, 0) }
                trailStacked.forEach { it.placeRelative(0, leadH + stackGapPx) }
            }
        }
    }
}

@Composable
fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    controls: @Composable () -> Unit,
) {
    FitRowOrColumn(
        modifier = modifier,
        horizontalSpacing = 8.dp,
        verticalSpacing = 2.dp,
        leading = { PageTitle(title = title, fillWidth = false) },
        trailing = controls,
    )
}

@Composable
fun IndexLabel(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = Brand.secondary,
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.65.sp,
        ),
        color = tint,
        modifier = modifier.padding(end = 2.dp),
    )
}

@Composable
fun Rule(
    modifier: Modifier = Modifier,
    color: Color = Brand.separator,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(0.7.dp)
            .background(color)
            .clearAndSetSemantics {},
    )
}

/**
 * Keeps the next tap within thumb reach while the summary remains readable.
 */
@Composable
fun ActionBar(
    modifier: Modifier = Modifier,
    summary: @Composable () -> Unit,
    action: @Composable () -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Brand.canvas),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 1180.dp)
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Rule()
            if (largeType) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProvideTextStyle(
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                            color = Brand.text,
                        )
                    ) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            summary()
                        }
                    }
                    action()
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProvideTextStyle(
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                            color = Brand.text,
                        )
                    ) {
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            summary()
                        }
                    }
                    action()
                }
            }
        }
    }
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: Dp = 12.dp,
    cut: Dp = 8.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(cut) { PlateShape(cut) }
    val shadowColor = Brand.plateShadow
    val elevation = if (Brand.isDark) 1.dp else 2.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = elevation, shape = shape, ambientColor = shadowColor, spotColor = shadowColor)
            .clip(shape)
            .background(Brand.surface, shape)
            .padding(padding),
        content = content,
    )
}

fun Modifier.hearthPanel(
    padding: Dp = 12.dp,
    cut: Dp = 8.dp,
): Modifier = composed {
    val shape = remember(cut) { PlateShape(cut) }
    val shadowColor = Brand.plateShadow
    val elevation = if (Brand.isDark) 1.dp else 2.dp
    this
        .fillMaxWidth()
        .shadow(elevation = elevation, shape = shape, ambientColor = shadowColor, spotColor = shadowColor)
        .clip(shape)
        .background(Brand.surface, shape)
        .padding(padding)
}

fun Modifier.pageSurface(): Modifier = composed {
    this
        .fillMaxSize()
        .background(Brand.canvas)
}

/**
 * Keeps a single view hierarchy while a foldable opens or the phone rotates.
 * Uses a second column only when width >= 720 dp and fontScale <= 1.3.
 */
@Composable
fun TrainingPage(
    modifier: Modifier = Modifier,
    spacing: Dp = 14.dp,
    usesColumns: Boolean = true,
    bottomPadding: Dp = 14.dp,
    content: @Composable ColumnScope.(isWide: Boolean) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        val wide = usesColumns && maxWidth >= 720.dp && fontScale <= 1.3f
        val scrollState = rememberScrollState()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (wide) 1180.dp else 640.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 4.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                content(wide)
            }
        }
    }
}

@Composable
fun TrainingPage(
    modifier: Modifier = Modifier,
    spacing: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    TrainingPage(
        modifier = modifier,
        spacing = spacing,
        usesColumns = false,
    ) { _ ->
        content()
    }
}

/**
 * Adaptive two-column block helper for [TrainingPage] layouts.
 */
@Composable
fun AdaptiveColumns(
    isWide: Boolean,
    modifier: Modifier = Modifier,
    spacing: Dp = 14.dp,
    wideSpacing: Dp = 24.dp,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    if (isWide) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(wideSpacing),
            verticalAlignment = Alignment.Top,
        ) {
            Box(modifier = Modifier.weight(1f)) { leading() }
            Box(modifier = Modifier.weight(1f)) { trailing() }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            leading()
            trailing()
        }
    }
}

/**
 * Two independently scrollable panes when a foldable unfolds or the screen is wide
 * (`maxWidth >= 720.dp && fontScale <= 1.3f`), collapsing cleanly into a single
 * scrollable column on phones and at large accessibility text sizes.
 */
@Composable
fun DuoSplitPane(
    modifier: Modifier = Modifier,
    spacing: Dp = 14.dp,
    leadingFraction: Float = 0.45f,
    bottomPadding: Dp = 14.dp,
    leadingScrollEnabled: Boolean = true,
    header: @Composable (isWide: Boolean) -> Unit,
    leading: @Composable (isWide: Boolean) -> Unit,
    trailing: @Composable (isWide: Boolean) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brand.canvas),
        contentAlignment = Alignment.TopCenter,
    ) {
        val wide = maxWidth >= 720.dp && fontScale <= 1.3f
        if (wide) {
            val clampedFraction = leadingFraction.coerceIn(0.25f, 0.75f)
            val leadingScroll = rememberScrollState()
            val trailingScroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .widthIn(max = 1180.dp)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(top = 4.dp),
                ) {
                    header(true)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(clampedFraction)
                            .fillMaxHeight()
                            .then(if (leadingScrollEnabled) Modifier.verticalScroll(leadingScroll) else Modifier)
                            .padding(bottom = maxOf(18.dp, bottomPadding)),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        leading(true)
                    }
                    Box(
                        modifier = Modifier
                            .width(0.7.dp)
                            .fillMaxHeight()
                            .background(Brand.separator)
                            .clearAndSetSemantics {},
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f - clampedFraction)
                            .fillMaxHeight()
                            .verticalScroll(trailingScroll)
                            .padding(bottom = maxOf(18.dp, bottomPadding)),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        trailing(true)
                    }
                }
            }
        } else {
            val scrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(top = 4.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    header(false)
                    leading(false)
                    trailing(false)
                }
            }
        }
    }
}

/**
 * Simple left-aligned wrapping row for compact metadata and readiness chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WrapRow(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    lineSpacing: Dp = 8.dp,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalArrangement = Arrangement.spacedBy(lineSpacing),
        content = content,
    )
}
