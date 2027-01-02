package app.hearthfit.android.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.health.connect.client.contracts.ExerciseRouteRequestContract
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseRouteResult
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.LocalReplica
import app.hearthfit.android.ui.health.LocalHistory
import app.hearthfit.android.ui.health.ReplicaWorkout
import app.hearthfit.android.ui.health.asHealthWorkout
import app.hearthfit.android.ui.health.detail
import app.hearthfit.android.ui.health.uuid
import app.hearthfit.android.ui.journal.ReplicaFacts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.core.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class CardioNavigation {
    var canonical by mutableStateOf<ReplicaWorkout?>(null)
    var selection by mutableStateOf<HealthWorkout?>(null)
    var origin by mutableStateOf("today")
    var deleted by mutableStateOf<HealthWorkout?>(null)
    fun open(workout: HealthWorkout, from: String) {
        origin = from
        deleted = null
        selection = workout
    }
}

internal val LocalCardio = staticCompositionLocalOf { CardioNavigation() }

@Composable
internal fun CardioEntries(date: LocalDate, origin: String) {
    val state by LocalWorkoutStore.current.health.state.collectAsState()
    val navigation = LocalCardio.current
    val replica = LocalReplica.current
    val zone = replica?.zone ?: ZoneId.systemDefault()
    val workouts = replica?.workouts?.map { it.asHealthWorkout() } ?: state.workouts
    for (w in workouts.filter { WeekActivity.from(it) == WeekActivity.Cardio && it.startedAt.atZone(zone).toLocalDate() == date }) {
        Row(Modifier.fillMaxWidth().background(Brand.surface, RoundedCornerShape(14.dp))
            .clickable(role = Role.Button) {
                if (replica == null) navigation.open(w, origin)
                else navigation.canonical = replica.workouts.find { it.uuid == w.id }
            }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("♥  ", color = Brand.danger)
            Column(Modifier.weight(1f)) {
                Text(w.title, style = MaterialTheme.typography.titleSmall, color = Brand.text)
                val time = DateTimeFormatter.ofPattern("h:mm a").withZone(zone).format(w.startedAt)
                Text("$time · ${w.reportSource}", style = MaterialTheme.typography.bodySmall, color = Brand.secondary)
            }
            Text("${(w.duration/60).toInt()} min  ›", color = Brand.text)
        }
    }
}

@Composable
internal fun CardioFixture(fixture: String) {
    if (BuildConfig.DEBUG) ReportDocument(null, "today", fixture, 0) { _, _ -> }
}

@Composable
internal fun CardioHost(store: WorkoutStore, healthUi: HealthV5UiState, content: @Composable () -> Unit) {
    val history = LocalHistory.current
    val nav = remember(store, history?.replica) { CardioNavigation() }
    nav.canonical?.let { selected ->
        var detail by remember(selected) { mutableStateOf<ReplicaWorkout?>(selected) }
        LaunchedEffect(selected, history?.publication) {
            val replica = history?.replica ?: return@LaunchedEffect
            if (!selected.pending) detail = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                replica.detail(selected.id)
            }
        }
        ModalBottomSheet(onDismissRequest = { nav.canonical = null }, containerColor = Brand.canvas) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                detail?.let {
                    Text(it.asHealthWorkout().title, style = MaterialTheme.typography.titleLarge, color = Brand.text)
                    ReplicaFacts(it)
                } ?: Text("Workout removed", color = Brand.secondary)
                TextButton(onClick = { nav.canonical = null }) { Text("Done") }
            }
        }
    }
    val easing = CubicBezierEasing(.2f, 0f, 0f, 1f)
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalCardio provides nav) {
            Box(if (nav.selection != null) Modifier.clearAndSetSemantics {} else Modifier) { content() }
        }
        AnimatedContent(nav.selection, transitionSpec = {
            if (targetState != null) slideInHorizontally(tween(180, easing = easing)) { it } togetherWith ExitTransition.None
            else EnterTransition.None togetherWith slideOutHorizontally(tween(160, easing = easing)) { it }
        }, label = "Cardio detail") { workout ->
            if (workout != null) CardioScreen(workout, store, nav, healthUi)
        }
        AnimatedVisibility(nav.deleted != null, modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
            Snackbar(modifier = Modifier.navigationBarsPadding().padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, action = {
                TextButton(onClick = {
                    nav.deleted?.let { if (store.health.decide(it, store, deleted = false)) nav.deleted = null }
                }) { Text("Undo") }
            }, dismissAction = { TextButton(onClick = { nav.deleted = null }) { Text("Dismiss") } }) {
                Text("Workout deleted")
            }
        }
    }
}

@Composable
private fun CardioScreen(workout: HealthWorkout, store: WorkoutStore, nav: CardioNavigation, healthUi: HealthV5UiState) {
    val health = store.health
    val context = LocalContext.current
    val adapter = (context.applicationContext as HearthFitApplication).healthConnectAdapter
    var data by remember { mutableStateOf<CardioWorkoutSamples?>(null) }
    var offline by remember { mutableStateOf<Instant?>(null) }
    var session by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableIntStateOf(0) }
    fun route(value: ExerciseRoute) = RouteAvailability.Available(value.route.map {
        RouteCoordinatePoint(Duration.between(workout.startedAt, it.time).toMillis()/1000.0,
            it.latitude, it.longitude)
    })
    val consent = rememberLauncherForActivityResult(ExerciseRouteRequestContract()) { result ->
        if (result != null) data = data?.copy(routeAvailability = route(result))
    }

    LaunchedEffect(refresh) {
        val settings = store.log.health
        val metrics = settings?.includeMetrics == true
        try {
            val samples = health.reportSamples(workout, metrics)
            data = samples
            offline = null
            if (metrics && !workout.indoor) {
                val record = adapter.reportSession(workout)
                when (val result = record?.exerciseRouteResult) {
                    is ExerciseRouteResult.Data -> data = samples.copy(routeAvailability = route(result.exerciseRoute))
                    is ExerciseRouteResult.ConsentRequired -> {
                        session = record.metadata.id
                        data = samples.copy(routeAvailability = RouteAvailability.RequiresForegroundConsent)
                    }
                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            offline = health.lastRead ?: workout.endedAt
            if (data == null) data = CardioWorkoutSamples()
        }
    }
    val imports by health.state.collectAsState()
    val report = remember(data, offline, revision, healthUi, imports) {
        data?.let { samples ->
            val w = health.workouts.firstOrNull { it.id == workout.id } ?: workout
            val (peer, choice) = health.reportPair(w, store)
            val timeline = TodayTimelineBuilder.build(w.endedAt, store.log.history, health.workouts)
            val week = currentWeek(store, healthUi)
            cardioReport(w, samples, store.log.health ?: HealthSettings(), store.log.strengthProfile,
                timeline, peer, choice, offline, week).toString()
        }
    }
    ReportDocument(report, nav.origin, null, error, revision) { action, value ->
        val ok = when (action) {
            "back" -> { nav.selection = null; return@ReportDocument }
            "retry" -> { refresh++; return@ReportDocument }
            "route" -> { session?.let { consent.launch(it) }; return@ReportDocument }
            "delete" -> health.decide(workout, store, deleted = true).also {
                if (it) {
                    nav.deleted = workout
                    nav.selection = null
                }
            }
            "rate" -> {
                val n = value.toIntOrNull()?.takeIf { it in 1..10 } ?: return@ReportDocument
                val prior = health.workouts.firstOrNull { it.id == workout.id }?.review ?: WorkoutReview()
                health.reviewWorkout(workout.id, prior.copy(effort = n), store)
            }
            "max" -> {
                val n = value.toIntOrNull()?.takeIf { it == 0 || it in 100..240 } ?: return@ReportDocument
                store.save { it.copy(health = it.health?.copy(maxHeartRateBpm = n.takeIf { it > 0 })) }
            }
            "resolve" -> {
                val choice = ImportDecision.Choice.entries.find { it.name == value }
                if (choice == null && value != "undo") return@ReportDocument
                health.decide(workout, store, health.reportPair(workout, store).first, choice)
            }
            else -> return@ReportDocument
        }
        if (ok) revision++ else error++
    }
}

// Tomorrow belongs to the current week, even when viewing an older workout.
private fun currentWeek(store: WorkoutStore, healthUi: HealthV5UiState): WeekActivitySummary {
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val readings = healthUi.trendPoints.associateTo(mutableMapOf()) {
        it.date to WeekDayReadings(steps = it.day?.steps, sleepMinutes = it.day?.sleepMinutes, recovery = it.day?.readiness)
    }
    if (today == healthUi.scoreDate) {
        readings[today] = WeekDayReadings(
            steps = healthUi.core.day?.steps ?: readings[today]?.steps,
            sleepMinutes = healthUi.core.day?.mainSleep?.asleepMinutes ?: readings[today]?.sleepMinutes,
            recovery = healthUi.readinessScore ?: readings[today]?.recovery,
        )
    }
    val rotation = store.upcomingDays
    return WeekActivitySummary(today, now, store.log.history, store.log.active, store.health.workouts,
        readings, rotation.getOrNull(1) ?: rotation.firstOrNull() ?: Split.full, zone)
}

private class ReportBridge(val callback: (String, String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun send(message: String) {
        val parts = message.split(':', limit = 2)
        if (parts.size == 2) main.post { callback(parts[0], parts[1]) }
    }
}

private const val originUrl = "https://appassets.androidplatform.net/"

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ReportDocument(payload: String?, origin: String, fixture: String?, error: Int, revision: Int = 0,
                           command: (String, String) -> Unit) {
    val action by rememberUpdatedState(command)
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale
    val fields = fixture?.split(',').orEmpty()
    val dark = if (fixture == null) Brand.isDark else "light" !in fields
    val reduced = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    val options = JSONObject().put("android", true).put("from", origin).put("reduce", reduced)
        .put("theme", if (dark) "dark" else "light")
        .put("scale", if ("200" in fields || fontScale >= 1.8f) "200" else if (fontScale > 1f) "ax3" else "100")
        .put("state", fields.firstOrNull()).put("unit", if ("km" in fields) "km" else "mi")
    var ready by remember { mutableStateOf<WebView?>(null) }
    val script = if (BuildConfig.DEBUG && fixture != null) {
        "window.__setView($options)"
    } else "window.showReport(${payload ?: "{id:'loading'}"}, $options)"
    LaunchedEffect(ready, script, revision) { ready?.evaluateJavascript(script, null) }
    LaunchedEffect(error) { if (error > 0) ready?.evaluateJavascript("window.reportError()", null) }
    BackHandler { ready?.evaluateJavascript("window.reportBack()", null) }
    AndroidView(modifier = Modifier.fillMaxSize().background(Brand.canvas).systemBarsPadding(), factory = { ctx ->
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.textZoom = 100
            addJavascriptInterface(ReportBridge { a, v -> action(a, v) }, "ReportHost")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val file = request.url.toString().removePrefix(originUrl)
                    val mime = when (file) {
                        "index.html" -> "text/html"
                        "report.js" -> "application/javascript"
                        "report.css", "tokens.css" -> "text/css"
                        "fonts/JetBrainsMono-Variable.ttf", "fonts/Inter-Variable.ttf" -> "font/ttf"
                        else -> return WebResourceResponse("text/plain", "utf-8", null)
                    }
                    return WebResourceResponse(mime, null, ctx.assets.open(file))
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (BuildConfig.DEBUG && fixture != null) {
                        val samples = ctx.assets.open("fixtures.js").bufferedReader().use { it.readText() }
                        view.evaluateJavascript(samples) { ready = view }
                    } else ready = view
                }
            }
            loadUrl(originUrl + "index.html")
        }
    }, onRelease = { it.removeJavascriptInterface("ReportHost"); it.destroy() })
}
