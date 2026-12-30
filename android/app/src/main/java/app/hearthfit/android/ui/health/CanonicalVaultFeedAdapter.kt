package app.hearthfit.android.ui.health

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Authenticated, decrypted canonical vault feed source (`GET /api/v1/sync/canonical/feed`).
 * Production implementations read directly from the paired vault over mandatory v2 E2EE.
 */
internal fun interface CanonicalFeedSource {
    suspend fun fetchFeedJson(date: LocalDate, sleepGoalMinutes: Int): String?
}

/**
 * Optional batch range reader for canonical vault history snapshots.
 */
internal fun interface CanonicalHistorySource {
    suspend fun fetchFeedJsonRange(
        from: LocalDate,
        through: LocalDate,
        sleepGoalMinutes: Int,
    ): Map<LocalDate, String>
}

internal data class CanonicalFeedSnapshot(
    val date: LocalDate,
    val vaultRevision: Long,
    val day: HealthDay,
    val workouts: List<UnifiedWorkout>,
    val meta: CanonicalFeedMeta,
)

/**
 * Decodes canonical vault feed JSON (`CanonicalFeedResponse`) into #26 domain models
 * ([HealthDay], [UnifiedWorkout], [VaultTrendDay]) plus v2 presentation metadata ([CanonicalFeedMeta]).
 *
 * Readiness scoring, gating, goal matching, and missing reasons ALWAYS flow through #26's
 * [HealthDay.withCanonicalReadiness] so missing or `<7d` signals remain `null` (`"—"` + reason).
 */
internal object CanonicalVaultFeedParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneOffset.UTC)

    fun parse(payload: String, expectedDate: LocalDate? = null): CanonicalFeedSnapshot {
        val dto = json.decodeFromString<CanonicalFeedWire>(payload)
        val summary = dto.healthSummary
        val date = expectedDate ?: LocalDate.parse(summary.date)
        require(summary.date == date.toString()) {
            "Canonical feed date ${summary.date} does not match expected date $date."
        }

        val sleepRecords = buildSleepRecords(summary.sleep)
        val hrvMap = buildHrvMap(summary.hrv)
        val rhrBpm = summary.restingHr?.latestBpm?.takeIf { it > 0.0 }?.roundToInt()
        val history = buildHistoryNights(summary)
        val previousLoads = buildPreviousLoads(summary.strain)
        val daily = summary.dailyActivity

        val baseDay = HealthDay(
            sleep = sleepRecords,
            hrvMs = hrvMap,
            restingBpm = rhrBpm,
            steps = daily?.steps?.toInt(),
            distanceKm = daily?.distanceMeters?.let { roundOneDecimal(it / 1000.0) },
            activeKcal = daily?.activeEnergyKcal?.roundToInt(),
            history = history,
            previousLoads = previousLoads,
        )

        // Delegate canonical readiness decoding, goal verification, and gating strictly to #26.
        val readinessDay = baseDay.withCanonicalReadiness(payload, date)
        val enrichedDay = enrichHrvComponentScores(readinessDay, summary.readinessComponents)

        val (canonicalWorkouts, workoutMetaMap) = mapCanonicalWorkouts(dto.canonicalWorkouts)
        val triageConflictsMeta = dto.triageConflicts.map(::mapTriageConflictMeta)
        val triageWorkouts = mapTriageWorkouts(dto.triageItems, dto.triageConflicts)

        val sleepStages = summary.sleep?.lastNight?.let { night ->
            val totals = night.stageTotalsMs
            val efficiencyPct = night.efficiency?.takeIf { it in 0.0..1.0 }?.let { (it * 100.0).roundToInt() }
            val inBedMin = night.inBedDurationMs?.takeIf { it > 0L }?.let { (it / 60_000L).toInt() }
            if (totals != null) {
                CanonicalSleepStagesMeta(
                    deepMinutes = msToMinutes(totals.deepMs),
                    coreMinutes = msToMinutes(totals.coreMs),
                    remMinutes = msToMinutes(totals.remMs),
                    awakeMinutes = msToMinutes(totals.awakeMs),
                    unspecifiedMinutes = msToMinutes(totals.unspecifiedMs),
                    efficiencyPercent = efficiencyPct,
                    inBedMinutes = inBedMin,
                )
            } else if (efficiencyPct != null || inBedMin != null) {
                CanonicalSleepStagesMeta(
                    deepMinutes = 0,
                    coreMinutes = 0,
                    remMinutes = 0,
                    awakeMinutes = 0,
                    efficiencyPercent = efficiencyPct,
                    inBedMinutes = inBedMin,
                )
            } else {
                null
            }
        }

        val hrvBaselines = summary.hrv?.baselines.orEmpty().mapNotNull { series ->
            val method = parseHrvMethod(series.method) ?: return@mapNotNull null
            val key = HrvKey(series.deviceId, method)
            key to CanonicalHrvBaselineMeta(
                key = key,
                sourceLabel = series.sourceLabel.ifBlank { series.deviceId },
                latestValueMs = series.latestValueMs?.takeIf { it > 0.0 }?.roundToInt(),
                baselineMedianMs = series.baselineMedianMs?.takeIf { it > 0.0 },
                baselineDays = series.baselineDays,
            )
        }.toMap()

        val rhrMeta = summary.restingHr?.let { rhr ->
            CanonicalRhrMeta(
                latestBpm = rhr.latestBpm?.takeIf { it > 0.0 }?.roundToInt(),
                baselineMedianBpm = rhr.baselineMedianBpm?.takeIf { it > 0.0 },
                baselineDays = rhr.baselineDays,
                sourceLabel = rhr.selectedSourceLabel ?: rhr.sources.firstOrNull(),
            )
        }

        val strainContributors = summary.strain?.contributors.orEmpty().map { contributor ->
            CanonicalStrainContributorMeta(
                kind = contributor.kind,
                id = contributor.id,
                label = contributor.label,
                load = roundOneDecimal(contributor.load),
                activeMinutes = contributor.activeMinutes,
                effortUsed = contributor.effortUsed,
                usedDefaultEffort = contributor.usedDefaultEffort,
                steps = contributor.steps?.toInt(),
                sourceLabel = contributor.sourceLabel,
            )
        }

        val meta = CanonicalFeedMeta(
            date = date,
            vaultRevision = dto.vaultRevision,
            readOnlyHealth = dto.readOnlyHealth,
            sleepStages = sleepStages,
            sleepSources = summary.sleep?.lastNight?.sources?.ifEmpty { summary.sleep.sources }.orEmpty(),
            hrvBaselines = hrvBaselines,
            rhrMeta = rhrMeta,
            strainContributors = strainContributors,
            strainSevenDayAverage = summary.strain?.sevenDayAverage?.let(::roundOneDecimal),
            mayIncludeDuplicates = daily?.mayIncludeDuplicates == true || triageWorkouts.isNotEmpty(),
            workoutMetaByIds = workoutMetaMap,
            triageConflicts = triageConflictsMeta,
        )

        return CanonicalFeedSnapshot(
            date = date,
            vaultRevision = dto.vaultRevision,
            day = enrichedDay,
            workouts = canonicalWorkouts + triageWorkouts,
            meta = meta,
        )
    }

    fun toTrendDay(snapshot: CanonicalFeedSnapshot, goalMinutes: Int): VaultTrendDay {
        val metrics = HealthMetrics(snapshot.day, goalMinutes, snapshot.workouts)
        return VaultTrendDay(
            readiness = metrics.readiness,
            sleepMinutes = snapshot.day.mainSleep?.asleepMinutes,
            strain = metrics.strain ?: snapshot.meta.strainContributors
                .takeIf { it.isNotEmpty() }
                ?.sumOf { it.load }
                ?.let(::roundOneDecimal),
            hrv = snapshot.day.hrvMs,
            restingBpm = snapshot.day.restingBpm,
            steps = snapshot.day.steps,
            distanceKm = snapshot.day.distanceKm,
            activeKcal = snapshot.day.activeKcal,
        )
    }

    private fun enrichHrvComponentScores(
        day: HealthDay,
        rawComponents: VaultReadinessComponentsWire?,
    ): HealthDay {
        val scores = rawComponents?.hrvScores.orEmpty()
        if (scores.isEmpty()) return day
        val extra = buildMap {
            putAll(day.components.hrvScores)
            for (item in scores) {
                val method = parseHrvMethod(item.method) ?: continue
                if (item.score in 0..100) {
                    put(HrvKey(item.deviceId, method), item.score)
                }
            }
        }
        return if (extra == day.components.hrvScores) {
            day
        } else {
            day.copy(components = day.components.copy(hrvScores = extra))
        }
    }

    private fun buildSleepRecords(sleep: SleepSummaryWire?): List<SleepRecord> {
        if (sleep == null) return emptyList()
        val records = mutableListOf<SleepRecord>()
        sleep.lastNight?.let { night ->
            val startMin = night.startMs / 60_000L
            val rawEndMin = night.endMs / 60_000L
            val asleepMin = msToMinutes(night.asleepDurationMs)
            if (asleepMin > 0) {
                val endMin = maxOf(rawEndMin, startMin + asleepMin)
                val primarySource = night.sources.firstOrNull().orEmpty().ifBlank { "Sleep source" }
                val stageCount = when {
                    night.stages.isNotEmpty() -> night.stages.size
                    night.stageTotalsMs != null -> listOf(
                        night.stageTotalsMs.deepMs,
                        night.stageTotalsMs.coreMs,
                        night.stageTotalsMs.remMs,
                        night.stageTotalsMs.awakeMs,
                    ).count { it > 0 }
                    else -> 0
                }
                records.add(
                    SleepRecord(
                        id = "sleep-main-${night.date}",
                        source = primarySource,
                        startMinute = startMin,
                        endMinute = endMin,
                        asleepMinutes = asleepMin,
                        stages = stageCount,
                        watch = isWatchSource(primarySource),
                        primaryWatch = isWatchSource(primarySource),
                    ),
                )
                night.sources.drop(1).forEachIndexed { index, extraSource ->
                    records.add(
                        SleepRecord(
                            id = "sleep-overlap-${night.date}-$index",
                            source = extraSource,
                            startMinute = startMin,
                            endMinute = endMin,
                            asleepMinutes = (asleepMin - 1).coerceAtLeast(1),
                            stages = stageCount,
                            watch = isWatchSource(extraSource),
                            primaryWatch = false,
                        ),
                    )
                }
            }
        }
        sleep.naps.forEachIndexed { index, nap ->
            val startMin = nap.startMs / 60_000L
            val asleepMin = msToMinutes(nap.asleepDurationMs)
            if (asleepMin > 0) {
                val endMin = maxOf(nap.endMs / 60_000L, startMin + asleepMin)
                val source = nap.sources.firstOrNull().orEmpty().ifBlank { "Sleep source" }
                records.add(
                    SleepRecord(
                        id = "sleep-nap-${nap.date}-$index",
                        source = source,
                        startMinute = startMin,
                        endMinute = endMin,
                        asleepMinutes = asleepMin,
                        stages = nap.stages.size,
                        watch = isWatchSource(source),
                    ),
                )
            }
        }
        return records
    }

    private fun buildHrvMap(hrv: HrvSummaryWire?): Map<HrvKey, Int> {
        if (hrv == null) return emptyMap()
        return buildMap {
            for (series in hrv.baselines) {
                val method = parseHrvMethod(series.method) ?: continue
                val value = series.latestValueMs?.takeIf { it > 0.0 }?.roundToInt() ?: continue
                put(HrvKey(series.deviceId, method), value)
            }
            hrv.selected?.let { selected ->
                val method = parseHrvMethod(selected.method) ?: return@let
                val value = selected.valueMs.takeIf { it > 0.0 }?.roundToInt() ?: return@let
                putIfAbsent(HrvKey(selected.deviceId, method), value)
            }
        }
    }

    private fun buildHistoryNights(summary: HealthSummaryWire): List<Night> {
        val sleepByDate = summary.sleep?.history7d.orEmpty().associate {
            it.date to it.asleepDurationMs?.let(::msToMinutes)?.takeIf { mins -> mins > 0 }
        }
        val rhrByDate = summary.restingHr?.history7d.orEmpty().associate {
            it.date to it.value?.takeIf { bpm -> bpm > 0.0 }?.roundToInt()
        }
        val hrvByDate = mutableMapOf<String, MutableMap<HrvKey, Int>>()
        for (series in summary.hrv?.baselines.orEmpty()) {
            val method = parseHrvMethod(series.method) ?: continue
            val key = HrvKey(series.deviceId, method)
            for (point in series.history7d) {
                val ms = point.value?.takeIf { it > 0.0 }?.roundToInt() ?: continue
                hrvByDate.getOrPut(point.date) { mutableMapOf() }[key] = ms
            }
        }
        val dates = (sleepByDate.keys + rhrByDate.keys + hrvByDate.keys).toSortedSet()
        val recentNights = dates.map { date ->
            Night(
                sleepMinutes = sleepByDate[date],
                hrvMs = hrvByDate[date]?.toMap().orEmpty(),
                restingBpm = rhrByDate[date],
            )
        }

        // Preserve vault-reported baseline depth strictly when the vault confirms status == "ready".
        val inputs = summary.readiness.inputs
        val reportedBaseline = minOf(inputs.hrvBaselineDays, inputs.rhrBaselineDays).coerceAtMost(28)
        if (summary.readiness.status != "ready" || summary.readiness.missingReasons.isNotEmpty() || reportedBaseline <= recentNights.size) {
            return recentNights
        }
        val extraCount = reportedBaseline - recentNights.size
        val medianHrvMap = buildMap {
            for (series in summary.hrv?.baselines.orEmpty()) {
                val method = parseHrvMethod(series.method) ?: continue
                val med = series.baselineMedianMs?.takeIf { it > 0.0 }?.roundToInt() ?: continue
                put(HrvKey(series.deviceId, method), med)
            }
        }
        val medianRhr = summary.restingHr?.baselineMedianBpm?.takeIf { it > 0.0 }?.roundToInt()
            ?: inputs.rhrBaselineBpm?.takeIf { it > 0.0 }?.roundToInt()
        val avgSleep = summary.sleep?.sevenDayAverageAsleepMs?.let(::msToMinutes)?.takeIf { it > 0 }
            ?: recentNights.mapNotNull { it.sleepMinutes }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
            ?: summary.sleep?.lastNight?.asleepDurationMs?.let(::msToMinutes)?.takeIf { it > 0 }
        val priorBaselineNight = Night(
            sleepMinutes = avgSleep,
            hrvMs = medianHrvMap,
            restingBpm = medianRhr,
        )
        return List(extraCount) { priorBaselineNight } + recentNights
    }

    private fun buildPreviousLoads(strain: StrainSummaryWire?): List<Double?> {
        if (strain == null) return emptyList()
        val history = strain.history7d.sortedBy { it.date }.map { it.value?.let(::roundOneDecimal) }
        if (history.size >= 7) return history.takeLast(7)
        val avg = strain.sevenDayAverage?.let(::roundOneDecimal)
        return if (avg != null && history.isEmpty()) List(7) { avg } else history
    }

    private fun mapCanonicalWorkouts(
        items: List<CanonicalWorkoutWire>,
    ): Pair<List<UnifiedWorkout>, Map<Set<String>, CanonicalWorkoutMeta>> {
        val workouts = mutableListOf<UnifiedWorkout>()
        val metaMap = mutableMapOf<Set<String>, CanonicalWorkoutMeta>()

        for (cw in items) {
            val activeMinutes = msToMinutes(cw.durationMs).takeIf { it > 0 }
            val startMin = cw.startMs / 60_000L
            val windowText = formatWindow(cw.startMs, cw.endMs)
            val durationLabel = activeMinutes?.let { "${it}m" }.orEmpty()
            val primarySummary = listOf(windowText, durationLabel).filter { it.isNotBlank() }.joinToString(" · ")

            val primaryFields = buildMap<RecordedField, String> {
                if (cw.attachedSets.isNotEmpty()) {
                    put(RecordedField.CompletedSets, formatSetsSummary(cw.attachedSets))
                }
                if (cw.avgHrBpm != null || cw.maxHrBpm != null || cw.hrSeriesCount != null) {
                    val hrLabel = buildList {
                        cw.avgHrBpm?.value?.roundToInt()?.let { add("$it avg") }
                        cw.maxHrBpm?.value?.roundToInt()?.let { add("$it max") }
                    }.joinToString(" / ").let { if (it.isNotEmpty()) "$it bpm" else "${cw.hrSeriesCount?.value ?: 0} samples" }
                    put(RecordedField.HeartRateSeries, hrLabel)
                }
                cw.distanceMeters?.value?.takeIf { it > 0.0 }?.let { meters ->
                    put(RecordedField.Distance, String.format(Locale.US, "%.1f km", meters / 1000.0))
                }
                cw.activeEnergyKcal?.value?.takeIf { it > 0.0 }?.let { kcal ->
                    put(RecordedField.ActiveEnergy, "${kcal.roundToInt()} kcal")
                }
                if (cw.hasPauseIntervals?.value == true) {
                    put(RecordedField.Pauses, "Pauses recorded")
                }
            }

            val primaryId = cw.primaryKey.stableKey()
            val primaryRecording = Recording(
                id = primaryId,
                source = cw.primarySourceLabel,
                summary = primarySummary.ifBlank { durationLabel },
                richness = cw.richnessBreakdown.total,
                activeMinutes = activeMinutes,
                fields = primaryFields,
                watch = isWatchSource(cw.primarySourceLabel),
                activeWatch = isWatchSource(cw.primarySourceLabel),
                startMinute = startMin,
            )

            val secondaryRecordings = cw.sourceKeys
                .filter { it.stableKey() != primaryId }
                .distinctBy { it.stableKey() }
                .map { key ->
                    val label = inferSecondaryLabel(key, cw)
                    val secondaryFields = buildMap<RecordedField, String> {
                        if (key.ecosystem.equals("HearthFit", ignoreCase = true) || key.ecosystem.equals("hearth_fit", ignoreCase = true)) {
                            if (cw.attachedSets.isNotEmpty()) {
                                put(RecordedField.CompletedSets, formatSetsSummary(cw.attachedSets))
                            }
                        }
                        if (cw.distanceMeters?.sourceKey == key) {
                            put(RecordedField.Distance, String.format(Locale.US, "%.1f km", cw.distanceMeters.value / 1000.0))
                        }
                        if (cw.activeEnergyKcal?.sourceKey == key) {
                            put(RecordedField.ActiveEnergy, "${cw.activeEnergyKcal.value.roundToInt()} kcal")
                        }
                    }
                    val secondaryRichness = if (secondaryFields.containsKey(RecordedField.CompletedSets)) {
                        5
                    } else {
                        (cw.richnessBreakdown.total - 1).coerceAtLeast(1)
                    }
                    Recording(
                        id = key.stableKey(),
                        source = label,
                        summary = primarySummary.ifBlank { durationLabel },
                        richness = secondaryRichness,
                        activeMinutes = activeMinutes,
                        fields = secondaryFields,
                        watch = isWatchSource(label),
                        startMinute = startMin,
                    )
                }

            val recordings = listOf(primaryRecording) + secondaryRecordings
            val reviewedEffort = cw.attachedReviews.firstOrNull { it.effort != null && it.effort in 1..10 }?.effort
            val title = cw.title?.takeIf { it.isNotBlank() } ?: formatSubtypeTitle(cw.subtype)

            val workout = UnifiedWorkout(
                title = title,
                recordings = recordings,
                primary = primaryRecording,
                needsReview = cw.possibleDuplicate && recordings.size > 1,
                manualPrimary = cw.manualPrimary != null,
                reviewedEffort = reviewedEffort,
            )
            workouts.add(workout)

            val setsSummary = cw.attachedSets.takeIf { it.isNotEmpty() }?.let(::formatSetsSummary)
            val isStrength = cw.subtype.contains("strength", ignoreCase = true) ||
                cw.subtype.contains("lift", ignoreCase = true) ||
                cw.attachedSets.isNotEmpty()
            metaMap[workout.ids] = CanonicalWorkoutMeta(
                canonicalId = cw.id,
                recordingIds = workout.ids,
                subtype = cw.subtype,
                isStrength = isStrength,
                setsSummary = setsSummary,
                distanceKm = cw.distanceMeters?.value?.takeIf { it > 0.0 }?.let { roundOneDecimal(it / 1000.0) },
                activeEnergyKcal = cw.activeEnergyKcal?.value?.takeIf { it > 0.0 }?.roundToInt(),
                avgHrBpm = cw.avgHrBpm?.value?.takeIf { it > 0.0 }?.roundToInt(),
                maxHrBpm = cw.maxHrBpm?.value?.takeIf { it > 0.0 }?.roundToInt(),
                richnessSummary = formatRichnessBreakdown(cw.primarySourceLabel, cw.richnessBreakdown),
                richnessTotal = cw.richnessBreakdown.total,
                plainSourceReason = buildPlainSourceReason(cw),
                manualPrimary = cw.manualPrimary != null,
            )
        }

        return workouts to metaMap
    }

    private fun mapTriageWorkouts(
        triageItems: List<TriageItemWire>,
        triageConflicts: List<FeedCanonicalTriageConflictWire>,
    ): List<UnifiedWorkout> {
        val openConflicts = triageConflicts.filter { it.status.equals("open", ignoreCase = true) }
        val result = mutableListOf<UnifiedWorkout>()

        for (item in triageItems) {
            if (!item.status.equals("open", ignoreCase = true) && !item.status.equals("unresolved", ignoreCase = true)) {
                continue
            }
            if (item.recordKeys.size < 2) continue
            val recordings = item.recordKeys.mapIndexed { index, key ->
                val label = item.sourceLabels.getOrNull(index)?.takeIf { it.isNotBlank() } ?: key.ecosystemDisplay()
                val range = item.timeRanges.getOrNull(index)?.takeIf { it.size >= 2 }
                val minutes = range?.let { msToMinutes(it[1] - it[0]).takeIf { mins -> mins > 0 } }
                val summary = range?.let {
                    val window = formatWindow(it[0], it[1])
                    if (minutes != null) "$window · ${minutes}m" else window
                }.orEmpty()
                Recording(
                    id = key.stableKey(),
                    source = label,
                    summary = summary,
                    richness = (item.recordKeys.size - index).coerceAtLeast(1),
                    activeMinutes = minutes,
                    watch = isWatchSource(label),
                    startMinute = range?.firstOrNull()?.div(60_000L) ?: Long.MAX_VALUE,
                )
            }
            val ids = recordings.map { it.id }.toSet()
            val matchingConflict = openConflicts.firstOrNull { conflict ->
                ids.any { id -> conflict.targetKey.contains(id) }
            }
            val localConflict = matchingConflict?.let { projectCanonicalConflict(it, recordings) }
            val reason = item.reasons.joinToString(" · ") { formatTriageReason(it) }
                .ifBlank { "Possible duplicate recordings require review" }
            val title = item.title?.takeIf { it.isNotBlank() } ?: formatTriageKindTitle(item.kind)

            result.add(
                UnifiedWorkout(
                    title = title,
                    recordings = recordings,
                    needsReview = true,
                    reason = reason,
                    conflict = localConflict,
                ),
            )
        }
        return result
    }

    private fun projectCanonicalConflict(
        conflict: FeedCanonicalTriageConflictWire,
        recordings: List<Recording>,
    ): Conflict? {
        val choiceA = proposalToDeviceChoice(conflict.proposalA, recordings) ?: return null
        val choiceB = proposalToDeviceChoice(conflict.proposalB, recordings) ?: return null
        if (choiceA.decision == choiceB.decision) return null
        return Conflict(listOf(choiceA, choiceB))
    }

    private fun proposalToDeviceChoice(
        proposal: FeedTriageConflictProposalWire,
        recordings: List<Recording>,
    ): DeviceChoice? {
        val obj = proposal.action as? JsonObject ?: return null
        val decision = when {
            "Merge" in obj || "merge" in obj -> {
                val mergeObj = (obj["Merge"] ?: obj["merge"]) as? JsonObject
                val primaryKeyObj = mergeObj?.get("manual_primary") as? JsonObject
                val primaryId = primaryKeyObj?.let { decodeStableKey(it) }
                    ?.takeIf { id -> recordings.any { it.id == id } }
                    ?: recordings.first().id
                Decision.Merge(primaryId)
            }
            "KeepSeparate" in obj || "keep_separate" in obj -> Decision.Separate
            else -> return null
        }
        return DeviceChoice(
            device = proposal.deviceId,
            time = proposal.decidedAt,
            decision = decision,
        )
    }

    private fun mapTriageConflictMeta(conflict: FeedCanonicalTriageConflictWire): CanonicalTriageConflictMeta =
        CanonicalTriageConflictMeta(
            conflictId = conflict.conflictId,
            targetKey = conflict.targetKey,
            deviceA = conflict.proposalA.deviceId,
            actionA = describeTriageActionElement(conflict.proposalA.action),
            decidedAtA = conflict.proposalA.decidedAt,
            deviceB = conflict.proposalB.deviceId,
            actionB = describeTriageActionElement(conflict.proposalB.action),
            decidedAtB = conflict.proposalB.decidedAt,
            status = conflict.status,
        )

    private fun describeTriageActionElement(element: JsonElement): String {
        val obj = element as? JsonObject ?: return element.toString()
        return when {
            "Merge" in obj || "merge" in obj -> "Merge"
            "KeepSeparate" in obj || "keep_separate" in obj -> "Keep separate"
            "Split" in obj || "split" in obj -> "Split"
            "SetManualPrimary" in obj || "set_manual_primary" in obj -> "Pick primary"
            else -> obj.keys.firstOrNull() ?: "Decision"
        }
    }

    private fun decodeStableKey(obj: JsonObject): String? {
        val ecosystem = obj["ecosystem"]?.jsonPrimitive?.content ?: return null
        val origin = obj["origin_record_id"]?.jsonPrimitive?.content ?: return null
        return "${normalizeEcosystem(ecosystem)}:$origin"
    }

    private fun formatSetsSummary(sets: List<LoggedSetWire>): String {
        val totalLb = sets.sumOf { set ->
            val kg = set.weightKg ?: 0.0
            set.reps * kg * 2.20462262
        }.roundToInt()
        return if (totalLb > 0) {
            "${sets.size} sets · ${String.format(Locale.US, "%,d lb", totalLb)}"
        } else {
            "${sets.size} sets"
        }
    }

    private fun formatRichnessBreakdown(sourceLabel: String, breakdown: RichnessBreakdownWire): String {
        val parts = buildList {
            if (breakdown.hearthFitSetsPts > 0) add("completed sets +${breakdown.hearthFitSetsPts}")
            if (breakdown.hrSeriesPts > 0) add("heart rate series +${breakdown.hrSeriesPts}")
            if (breakdown.hrSummaryPts > 0) add("heart rate summary +${breakdown.hrSummaryPts}")
            if (breakdown.gpsRoutePts > 0) add("GPS route +${breakdown.gpsRoutePts}")
            if (breakdown.distancePts > 0) add("distance +${breakdown.distancePts}")
            if (breakdown.activeEnergyPts > 0) add("active energy +${breakdown.activeEnergyPts}")
            if (breakdown.extrasPts > 0) add("pauses/splits +${breakdown.extrasPts}")
        }
        val detail = if (parts.isEmpty()) "telemetry richness" else parts.joinToString(", ")
        return "$sourceLabel ($detail = ${breakdown.total} pts)."
    }

    private fun buildPlainSourceReason(cw: CanonicalWorkoutWire): String {
        val features = buildList {
            if (cw.avgHrBpm != null || cw.hrSeriesCount != null) add("heart rate")
            if (cw.distanceMeters != null) add("distance")
            if (cw.activeEnergyKcal != null) add("energy")
            if (cw.hasPauseIntervals?.value == true) add("pauses")
        }
        val base = when (features.size) {
            0 -> "Selected from canonical vault records."
            1 -> "Has ${features[0]}."
            2 -> "Has ${features[0]} and ${features[1]}."
            else -> "Has ${features.dropLast(1).joinToString(", ")} and ${features.last()}."
        }
        return if (cw.attachedSets.isNotEmpty()) {
            base.removeSuffix(".") + "; your completed sets stay attached."
        } else {
            base
        }
    }

    private fun inferSecondaryLabel(key: RecordKeyWire, cw: CanonicalWorkoutWire): String {
        val attributed = listOfNotNull(
            cw.distanceMeters,
            cw.activeEnergyKcal,
            cw.avgHrBpm,
            cw.maxHrBpm,
        ).firstOrNull { it.sourceKey == key }?.sourceLabel
        return attributed?.takeIf { it.isNotBlank() } ?: key.ecosystemDisplay()
    }

    private fun formatWindow(startMs: Long, endMs: Long): String {
        if (startMs <= 0L || endMs <= startMs) return ""
        val start = timeFormatter.format(Instant.ofEpochMilli(startMs))
        val end = timeFormatter.format(Instant.ofEpochMilli(endMs))
        return "$start–$end"
    }

    private fun formatSubtypeTitle(subtype: String): String =
        subtype.replace('_', ' ').split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part -> part.replaceFirstChar { it.titlecase(Locale.US) } }
            .ifBlank { "Workout" }

    private fun formatTriageKindTitle(kind: String): String = when (kind.lowercase(Locale.US)) {
        "possible_duplicate", "duplicate" -> "Possible duplicate workout"
        else -> formatSubtypeTitle(kind)
    }

    private fun formatTriageReason(raw: String): String = when (raw) {
        "StartDiffExceeded", "start_diff_exceeded" -> "Start times differ outside the 15-minute auto-merge window"
        "EndDiffExceeded", "end_diff_exceeded" -> "End times differ outside the auto-merge window"
        "OverlapBelowAutoThreshold", "overlap_below_auto_threshold" -> "Overlap is below the automatic merge threshold"
        "DurationRatioBelowThreshold", "duration_ratio_below_threshold" -> "Durations differ significantly"
        "SubtypeReviewOnly", "subtype_review_only" -> "Activity types require review before merging"
        "SameSource", "same_source" -> "Multiple recordings from the same source"
        "FailedClique", "failed_clique" -> "Multi-source overlap requires manual grouping"
        "ConflictsWithManualGroup", "conflicts_with_manual_group" -> "Conflicts with an existing manual grouping"
        else -> raw
    }

    private fun parseHrvMethod(raw: String?): HrvMethod? =
        HrvMethod.entries.find { it.name.equals(raw?.trim(), ignoreCase = true) }

    private fun isWatchSource(sourceLabel: String): Boolean =
        sourceLabel.contains("Watch", ignoreCase = true) || sourceLabel.contains("Ultra", ignoreCase = true)

    private fun msToMinutes(ms: Long): Int = (ms / 60_000L).toInt().coerceAtLeast(0)
    private fun roundOneDecimal(value: Double): Double = round(value * 10.0) / 10.0
    private fun normalizeEcosystem(raw: String): String = when (raw.lowercase(Locale.US)) {
        "applehealth", "apple_health" -> "apple_health"
        "healthconnect", "health_connect" -> "health_connect"
        "hearthfit", "hearth_fit" -> "hearth_fit"
        else -> raw.lowercase(Locale.US)
    }
}

/**
 * Vault-backed [VaultHealthRepository] reading daily canonical feed snapshots from
 * [CanonicalFeedSource] (or batch [CanonicalHistorySource]). Never computes trends from
 * phone-only `WorkoutStore` data; preserves exact `null` calendar gaps through [trends90].
 */
internal class CanonicalVaultHealthRepository(
    private val source: CanonicalFeedSource,
    private val sleepGoalProvider: () -> Int = { DEFAULT_SLEEP_GOAL },
    private val historySource: CanonicalHistorySource? = null,
) : VaultHealthRepository {
    override suspend fun history(from: LocalDate, through: LocalDate): Map<LocalDate, VaultTrendDay> {
        if (from > through) return emptyMap()
        val goal = sleepGoalProvider().takeIf(::validGoal) ?: DEFAULT_SLEEP_GOAL
        val result = linkedMapOf<LocalDate, VaultTrendDay>()

        if (historySource != null) {
            val payloads = historySource.fetchFeedJsonRange(from, through, goal)
            for ((date, payload) in payloads) {
                if (date in from..through) {
                    val snapshot = CanonicalVaultFeedParser.parse(payload, date)
                    result[date] = CanonicalVaultFeedParser.toTrendDay(snapshot, goal)
                }
            }
            return result
        }

        var cursor = from
        while (!cursor.isAfter(through)) {
            val payload = source.fetchFeedJson(cursor, goal)
            if (payload != null) {
                val snapshot = CanonicalVaultFeedParser.parse(payload, cursor)
                result[cursor] = CanonicalVaultFeedParser.toTrendDay(snapshot, goal)
            }
            cursor = cursor.plusDays(1)
        }
        return result
    }
}

internal data class VaultConflictResolutionResult(
    val resolved: VaultConflict,
    val remainingConflicts: List<VaultConflict>,
    val refreshedState: HealthViewState? = null,
    val refreshedSnapshot: CanonicalFeedSnapshot? = null,
)

internal data class UnifiedConflictResolutionResult(
    val resolved: UnifiedConflict? = null,
    val remainingConflicts: List<UnifiedConflict> = emptyList(),
    val refreshedState: HealthViewState? = null,
    val refreshedMeta: CanonicalFeedMeta? = null,
    val error: Throwable? = null,
) {
    val isSuccess: Boolean get() = error == null && resolved != null
}

/**
 * Coordinates persisted #26 [HealthSession] transitions, #32 [CanonicalFeedSource] refreshes,
 * #26 [VaultHealthRepository.trends90] loading, and unified #24/#32 [UnifiedConflictInbox] resolution.
 */
internal class HealthV2VaultCoordinator(
    private val session: HealthSession,
    private val feedSource: CanonicalFeedSource? = null,
    private val vaultRepository: VaultHealthRepository? = null,
    private val unifiedConflictInbox: UnifiedConflictInbox? = null,
    private val conflictInbox: VaultConflictInbox? = null,
) {
    suspend fun loadSession(): HealthViewState = session.state()

    suspend fun applyFeedSnapshot(snapshot: CanonicalFeedSnapshot): HealthViewState =
        session.update { current ->
            current.copy(day = snapshot.day, offline = false).resync(snapshot.workouts)
        }

    suspend fun refreshCanonicalFeed(date: LocalDate): Pair<HealthViewState, CanonicalFeedMeta>? {
        val source = feedSource ?: return null
        val current = session.state()
        val payload = source.fetchFeedJson(date, current.goalMinutes) ?: return null
        val snapshot = CanonicalVaultFeedParser.parse(payload, date)
        val updated = applyFeedSnapshot(snapshot)
        return updated to snapshot.meta
    }

    suspend fun loadTrends90(through: LocalDate): List<TrendPoint> {
        val repo = vaultRepository ?: return emptyList()
        return repo.trends90(through)
    }

    suspend fun refreshUnifiedConflicts(): List<UnifiedConflict> {
        val inbox = unifiedConflictInbox ?: return emptyList()
        inbox.refresh()
        return inbox.conflicts.value
    }

    /**
     * Resolves an open [UnifiedConflict] through [UnifiedConflictInbox.resolve], routing
     * `#24` sync conflicts to `/api/v1/sync/conflicts/{id}/resolve` and `#32` canonical triage
     * conflicts to `/api/v1/sync/canonical/triage/conflicts/{id}/resolve`.
     * On failure, both choices remain visible in `remainingConflicts` and [error] is populated.
     * On success, refreshes the canonical feed when [refreshDate] is provided.
     */
    suspend fun resolveUnifiedConflict(
        conflict: UnifiedConflict,
        choice: UnifiedConflictChoice,
        refreshDate: LocalDate? = null,
    ): UnifiedConflictResolutionResult {
        val inbox = unifiedConflictInbox
            ?: return UnifiedConflictResolutionResult(
                error = IllegalStateException("Unified conflict inbox is not configured."),
            )
        return try {
            val resolved = inbox.resolve(conflict, choice)
            val refreshed = if (feedSource != null && refreshDate != null) {
                runCatching { refreshCanonicalFeed(refreshDate) }.getOrNull()
            } else {
                null
            }
            UnifiedConflictResolutionResult(
                resolved = resolved,
                remainingConflicts = inbox.conflicts.value,
                refreshedState = refreshed?.first,
                refreshedMeta = refreshed?.second,
                error = null,
            )
        } catch (err: Throwable) {
            UnifiedConflictResolutionResult(
                resolved = null,
                remainingConflicts = inbox.conflicts.value,
                error = err,
            )
        }
    }

    suspend fun refreshVaultConflicts(): Result<List<VaultConflict>> = runCatching {
        val inbox = conflictInbox ?: return@runCatching emptyList()
        inbox.refresh()
        inbox.conflicts.value
    }

    suspend fun resolveVaultConflict(
        conflict: VaultConflict,
        choice: VaultChoice,
        refreshDate: LocalDate? = null,
    ): Result<VaultConflictResolutionResult> = runCatching {
        val inbox = requireNotNull(conflictInbox) { "Vault conflict inbox is not configured." }
        val resolved = inbox.resolve(conflict, choice)
        val refreshed = if (feedSource != null && refreshDate != null) {
            val current = session.state()
            val payload = feedSource.fetchFeedJson(refreshDate, current.goalMinutes)
            payload?.let { raw ->
                val snap = CanonicalVaultFeedParser.parse(raw, refreshDate)
                applyFeedSnapshot(snap) to snap
            }
        } else {
            null
        }
        VaultConflictResolutionResult(
            resolved = resolved,
            remainingConflicts = inbox.conflicts.value,
            refreshedState = refreshed?.first,
            refreshedSnapshot = refreshed?.second,
        )
    }
}

// ---- Wire DTOs mirroring #32 CanonicalFeedResponse ----

@Serializable
private data class CanonicalFeedWire(
    @SerialName("vault_revision") val vaultRevision: Long = 0L,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    @SerialName("canonical_workouts") val canonicalWorkouts: List<CanonicalWorkoutWire> = emptyList(),
    @SerialName("health_summary") val healthSummary: HealthSummaryWire,
    @SerialName("triage_items") val triageItems: List<TriageItemWire> = emptyList(),
    @SerialName("triage_conflicts") val triageConflicts: List<FeedCanonicalTriageConflictWire> = emptyList(),
)

@Serializable
private data class HealthSummaryWire(
    val date: String,
    val readiness: ReadinessSummaryWire,
    @SerialName("readiness_components") val readinessComponents: VaultReadinessComponentsWire? = null,
    val sleep: SleepSummaryWire? = null,
    val hrv: HrvSummaryWire? = null,
    @SerialName("resting_hr") val restingHr: RestingHrSummaryWire? = null,
    val strain: StrainSummaryWire? = null,
    @SerialName("daily_activity") val dailyActivity: DailyActivityWire? = null,
)

@Serializable
private data class ReadinessSummaryWire(
    val status: String = "not_enough_data",
    val score: Double? = null,
    val inputs: ReadinessInputsWire = ReadinessInputsWire(),
    @SerialName("missing_reasons") val missingReasons: List<String> = emptyList(),
)

@Serializable
private data class ReadinessInputsWire(
    @SerialName("sleep_goal_hours") val sleepGoalHours: Double = 8.0,
    @SerialName("hrv_baseline_days") val hrvBaselineDays: Int = 0,
    @SerialName("rhr_baseline_days") val rhrBaselineDays: Int = 0,
    @SerialName("rhr_baseline_bpm") val rhrBaselineBpm: Double? = null,
)

@Serializable
private data class VaultReadinessComponentsWire(
    @SerialName("hrv_scores") val hrvScores: List<VaultHrvComponentScoreWire> = emptyList(),
)

@Serializable
private data class VaultHrvComponentScoreWire(
    @SerialName("device_id") val deviceId: String,
    val method: String,
    val score: Int,
)

@Serializable
private data class SleepStageTotalsMsWire(
    @SerialName("awake_ms") val awakeMs: Long = 0L,
    @SerialName("rem_ms") val remMs: Long = 0L,
    @SerialName("core_ms") val coreMs: Long = 0L,
    @SerialName("deep_ms") val deepMs: Long = 0L,
    @SerialName("unspecified_ms") val unspecifiedMs: Long = 0L,
)

@Serializable
private data class SleepNightSummaryWire(
    val date: String,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    @SerialName("asleep_duration_ms") val asleepDurationMs: Long,
    @SerialName("in_bed_duration_ms") val inBedDurationMs: Long? = null,
    val efficiency: Double? = null,
    val stages: List<JsonElement> = emptyList(),
    @SerialName("stage_totals_ms") val stageTotalsMs: SleepStageTotalsMsWire? = null,
    val sources: List<String> = emptyList(),
)

@Serializable
private data class DailySleepPointWire(
    val date: String,
    @SerialName("asleep_duration_ms") val asleepDurationMs: Long? = null,
)

@Serializable
private data class SleepSummaryWire(
    @SerialName("last_night") val lastNight: SleepNightSummaryWire? = null,
    val naps: List<SleepNightSummaryWire> = emptyList(),
    @SerialName("history_7d") val history7d: List<DailySleepPointWire> = emptyList(),
    @SerialName("seven_day_average_asleep_ms") val sevenDayAverageAsleepMs: Long? = null,
    val sources: List<String> = emptyList(),
)

@Serializable
private data class DailyScalarPointWire(
    val date: String,
    val value: Double? = null,
    val source: String? = null,
)

@Serializable
private data class HrvBaselineSeriesWire(
    val method: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("source_label") val sourceLabel: String = "",
    @SerialName("latest_value_ms") val latestValueMs: Double? = null,
    @SerialName("baseline_median_ms") val baselineMedianMs: Double? = null,
    @SerialName("baseline_days") val baselineDays: Int = 0,
    @SerialName("history_7d") val history7d: List<DailyScalarPointWire> = emptyList(),
)

@Serializable
private data class SelectedHrvMetricWire(
    val method: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("value_ms") val valueMs: Double,
)

@Serializable
private data class HrvSummaryWire(
    val selected: SelectedHrvMetricWire? = null,
    val baselines: List<HrvBaselineSeriesWire> = emptyList(),
)

@Serializable
private data class RestingHrSummaryWire(
    @SerialName("latest_bpm") val latestBpm: Double? = null,
    @SerialName("baseline_median_bpm") val baselineMedianBpm: Double? = null,
    @SerialName("baseline_days") val baselineDays: Int = 0,
    @SerialName("selected_source_label") val selectedSourceLabel: String? = null,
    @SerialName("history_7d") val history7d: List<DailyScalarPointWire> = emptyList(),
    val sources: List<String> = emptyList(),
)

@Serializable
private data class StrainContributorWire(
    val kind: String,
    val id: String? = null,
    val label: String,
    val load: Double,
    @SerialName("active_minutes") val activeMinutes: Double? = null,
    @SerialName("effort_used") val effortUsed: Double? = null,
    @SerialName("used_default_effort") val usedDefaultEffort: Boolean = true,
    val steps: Long? = null,
    @SerialName("source_label") val sourceLabel: String? = null,
)

@Serializable
private data class StrainSummaryWire(
    @SerialName("daily_load") val dailyLoad: Double? = null,
    val contributors: List<StrainContributorWire> = emptyList(),
    @SerialName("seven_day_average") val sevenDayAverage: Double? = null,
    @SerialName("history_7d") val history7d: List<DailyScalarPointWire> = emptyList(),
)

@Serializable
private data class DailyActivityWire(
    val steps: Long? = null,
    @SerialName("distance_meters") val distanceMeters: Double? = null,
    @SerialName("active_energy_kcal") val activeEnergyKcal: Double? = null,
    @SerialName("may_include_duplicates") val mayIncludeDuplicates: Boolean = false,
)

@Serializable
private data class RecordKeyWire(
    val ecosystem: String,
    @SerialName("origin_record_id") val originRecordId: String,
) {
    fun stableKey(): String {
        val eco = when (ecosystem.lowercase(Locale.US)) {
            "applehealth", "apple_health" -> "apple_health"
            "healthconnect", "health_connect" -> "health_connect"
            "hearthfit", "hearth_fit" -> "hearth_fit"
            else -> ecosystem.lowercase(Locale.US)
        }
        return "$eco:$originRecordId"
    }

    fun ecosystemDisplay(): String = when (ecosystem.lowercase(Locale.US)) {
        "applehealth", "apple_health" -> "Apple Health"
        "healthconnect", "health_connect" -> "Health Connect"
        "hearthfit", "hearth_fit" -> "Hearth Fit"
        else -> ecosystem
    }
}

@Serializable
private data class RichnessBreakdownWire(
    @SerialName("hearth_fit_sets_pts") val hearthFitSetsPts: Int = 0,
    @SerialName("hr_series_pts") val hrSeriesPts: Int = 0,
    @SerialName("hr_summary_pts") val hrSummaryPts: Int = 0,
    @SerialName("gps_route_pts") val gpsRoutePts: Int = 0,
    @SerialName("distance_pts") val distancePts: Int = 0,
    @SerialName("active_energy_pts") val activeEnergyPts: Int = 0,
    @SerialName("extras_pts") val extrasPts: Int = 0,
    val total: Int = 0,
)

@Serializable
private data class AttributedDoubleWire(
    val value: Double,
    @SerialName("source_key") val sourceKey: RecordKeyWire,
    @SerialName("source_label") val sourceLabel: String,
)

@Serializable
private data class AttributedIntWire(
    val value: Int,
    @SerialName("source_key") val sourceKey: RecordKeyWire,
    @SerialName("source_label") val sourceLabel: String,
)

@Serializable
private data class AttributedBoolWire(
    val value: Boolean,
    @SerialName("source_key") val sourceKey: RecordKeyWire,
    @SerialName("source_label") val sourceLabel: String,
)

@Serializable
private data class LoggedSetWire(
    @SerialName("set_id") val setId: String = "",
    val exercise: String = "",
    val reps: Int = 0,
    @SerialName("weight_kg") val weightKg: Double? = null,
)

@Serializable
private data class WorkoutReviewWire(
    @SerialName("review_id") val reviewId: String = "",
    val effort: Int? = null,
)

@Serializable
private data class CanonicalWorkoutWire(
    val id: String,
    @SerialName("primary_key") val primaryKey: RecordKeyWire,
    @SerialName("primary_source_label") val primarySourceLabel: String,
    @SerialName("source_keys") val sourceKeys: List<RecordKeyWire> = emptyList(),
    val title: String? = null,
    val subtype: String = "workout",
    @SerialName("start_ms") val startMs: Long = 0L,
    @SerialName("end_ms") val endMs: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("manual_primary") val manualPrimary: RecordKeyWire? = null,
    @SerialName("possible_duplicate") val possibleDuplicate: Boolean = false,
    @SerialName("richness_breakdown") val richnessBreakdown: RichnessBreakdownWire = RichnessBreakdownWire(),
    @SerialName("distance_meters") val distanceMeters: AttributedDoubleWire? = null,
    @SerialName("active_energy_kcal") val activeEnergyKcal: AttributedDoubleWire? = null,
    @SerialName("avg_hr_bpm") val avgHrBpm: AttributedDoubleWire? = null,
    @SerialName("max_hr_bpm") val maxHrBpm: AttributedDoubleWire? = null,
    @SerialName("hr_series_count") val hrSeriesCount: AttributedIntWire? = null,
    @SerialName("has_pause_intervals") val hasPauseIntervals: AttributedBoolWire? = null,
    @SerialName("attached_sets") val attachedSets: List<LoggedSetWire> = emptyList(),
    @SerialName("attached_reviews") val attachedReviews: List<WorkoutReviewWire> = emptyList(),
)

@Serializable
private data class TriageItemWire(
    val id: String,
    val kind: String = "possible_duplicate",
    val title: String? = null,
    @SerialName("record_keys") val recordKeys: List<RecordKeyWire> = emptyList(),
    @SerialName("source_labels") val sourceLabels: List<String> = emptyList(),
    @SerialName("time_ranges") val timeRanges: List<List<Long>> = emptyList(),
    val reasons: List<String> = emptyList(),
    val status: String = "open",
)

@Serializable
private data class FeedTriageConflictProposalWire(
    @SerialName("device_id") val deviceId: String,
    @SerialName("mutation_id") val mutationId: String = "",
    val action: JsonElement,
    @SerialName("decided_at") val decidedAt: String = "",
)

@Serializable
private data class FeedCanonicalTriageConflictWire(
    @SerialName("conflict_id") val conflictId: String,
    @SerialName("target_key") val targetKey: String,
    @SerialName("proposal_a") val proposalA: FeedTriageConflictProposalWire,
    @SerialName("proposal_b") val proposalB: FeedTriageConflictProposalWire,
    val status: String = "open",
)
