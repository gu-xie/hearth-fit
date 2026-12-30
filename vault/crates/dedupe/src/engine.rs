use crate::matching::{compute_overlap, evaluate_pair, partition_auto_components};
use crate::passive::reconcile_passive_intervals;
use crate::richness::resolve_group_view;
use crate::sleep::reconcile_sleep_sessions;
use crate::types::{
    BatchIngestReport, CanonicalSleepEntry, CanonicalWorkout, CanonicalWorkoutId, ConflictRecord,
    DailyTotalsSummary, DecisionId, DecisionLogEntry, DecisionUndoSnapshot, DedupeError,
    DedupeStore, DeleteOutcome, Ecosystem, EngineStateSnapshot, IngestOutcome, LateDataPatch,
    ManualGroupRecord, OrphanedReview, OrphanedReviewStatus, PairOverlapDetail, PairVerdict,
    PassiveIntervalSample, PassiveTombstone, ReconciledPassiveInterval, RecordKey, SleepSession,
    SourceWorkoutRecord, SyncBatch, TimestampMs, Tombstone, TriageAction, TriageId, TriageItem,
    TriageKind, TriageReason, TriageStatus, WorkoutMetrics, WorkoutReview,
};
use std::collections::{BTreeMap, BTreeSet};

/// Internal grouping unit constructed during deterministic recomputation.
struct CandidateGroup {
    members: Vec<RecordKey>,
    manual_canonical_id: Option<CanonicalWorkoutId>,
    manual_primary: Option<RecordKey>,
    is_manual_group: bool,
    possible_duplicate: bool,
}

/// Stateful multi-source de-duplication, triage, passive interval, and sleep engine.
pub struct DedupeEngine<S: DedupeStore> {
    store: S,
    state: EngineStateSnapshot,
    canonical_workouts: Vec<CanonicalWorkout>,
    triage_items: Vec<TriageItem>,
}

impl<S: DedupeStore> DedupeEngine<S> {
    pub fn new(store: S) -> Result<Self, DedupeError> {
        let state = store.load_snapshot()?;
        let mut engine = Self {
            store,
            state,
            canonical_workouts: Vec::new(),
            triage_items: Vec::new(),
        };
        engine.recompute();
        Ok(engine)
    }

    pub fn register_mirror(
        &mut self,
        mirror: RecordKey,
        original: RecordKey,
    ) -> Result<(), DedupeError> {
        let resolved_original = self.resolve_mirror(&original);
        if mirror == resolved_original {
            return Ok(());
        }

        self.state
            .mirror_map
            .insert(mirror.clone(), resolved_original.clone());

        // Flatten any transitive chains pointing to `mirror`.
        let keys: Vec<RecordKey> = self.state.mirror_map.keys().cloned().collect();
        for key in keys {
            let root = self.resolve_mirror(&key);
            if root != key {
                self.state.mirror_map.insert(key, root);
            }
        }

        // Collapse any already-ingested mirror record without creating a duplicate workout.
        if self.state.source_records.remove(&mirror).is_some() {
            self.state.canonical_id_hints.remove(&mirror);
            self.remove_key_from_manual_groups(&mirror);
            self.state
                .auto_manual_primaries
                .retain(|_, primary| primary != &mirror);
        }

        self.recompute_and_persist()
    }

    pub fn import_legacy_link(
        &mut self,
        local_key: RecordKey,
        imported_key: RecordKey,
    ) -> Result<CanonicalWorkoutId, DedupeError> {
        let local_key = self.resolve_mirror(&local_key);
        let imported_key = self.resolve_mirror(&imported_key);

        if !self.state.source_records.contains_key(&local_key) {
            return Err(DedupeError::RecordNotFound(local_key));
        }
        if !self.state.source_records.contains_key(&imported_key) {
            return Err(DedupeError::RecordNotFound(imported_key));
        }
        if local_key == imported_key {
            return Err(DedupeError::InvalidAction(
                "legacy link requires two distinct source records".to_string(),
            ));
        }

        let mut merged_members = BTreeSet::from([local_key.clone(), imported_key.clone()]);
        let mut existing_group_ids: Vec<CanonicalWorkoutId> = Vec::new();
        let mut preserved_manual_primary: Option<RecordKey> = None;

        for (cid, mg) in &self.state.manual_groups {
            if mg.members.contains(&local_key) || mg.members.contains(&imported_key) {
                existing_group_ids.push(cid.clone());
                merged_members.extend(mg.members.iter().cloned());
                if preserved_manual_primary.is_none() {
                    preserved_manual_primary = mg.manual_primary.clone();
                }
            }
        }

        for cid in &existing_group_ids {
            self.state.manual_groups.remove(cid);
        }

        let taken_ids: BTreeSet<CanonicalWorkoutId> =
            self.state.manual_groups.keys().cloned().collect();

        let canonical_id = existing_group_ids
            .into_iter()
            .min()
            .or_else(|| {
                merged_members
                    .iter()
                    .filter_map(|k| self.state.canonical_id_hints.get(k))
                    .filter(|cid| !taken_ids.contains(*cid))
                    .min()
                    .cloned()
            })
            .unwrap_or_else(|| derive_unique_canonical_id(&merged_members, &taken_ids));

        // Remove keep-separate overrides between members of the imported legacy link.
        let members_vec: Vec<RecordKey> = merged_members.iter().cloned().collect();
        for i in 0..members_vec.len() {
            for j in (i + 1)..members_vec.len() {
                let pair =
                    RecordKey::normalized_pair(members_vec[i].clone(), members_vec[j].clone());
                self.state.keep_separate_pairs.remove(&pair);
            }
        }

        let manual_primary = preserved_manual_primary.filter(|p| merged_members.contains(p));
        self.state.manual_groups.insert(
            canonical_id.clone(),
            ManualGroupRecord {
                canonical_id: canonical_id.clone(),
                members: merged_members.clone(),
                manual_primary,
                is_legacy_link: true,
            },
        );

        for member in &merged_members {
            self.state
                .canonical_id_hints
                .insert(member.clone(), canonical_id.clone());
        }

        self.recompute_and_persist()?;
        Ok(canonical_id)
    }

    pub fn upsert_record(
        &mut self,
        record: SourceWorkoutRecord,
    ) -> Result<IngestOutcome, DedupeError> {
        let (outcome, changed) = self.upsert_record_inner(record)?;
        if changed {
            self.recompute_and_persist()?;
        }
        Ok(outcome)
    }

    pub fn ingest_sync_batch(
        &mut self,
        batch: SyncBatch,
    ) -> Result<BatchIngestReport, DedupeError> {
        if let Some(ref batch_id) = batch.batch_id {
            if self.state.processed_batch_ids.contains(batch_id) {
                return Ok(BatchIngestReport {
                    duplicate_batch_ignored: true,
                    outcomes: Vec::new(),
                    deletions_applied: 0,
                });
            }
        }

        // Pre-validate all incoming records so an invalid record never leaves partial state.
        if !batch.permission_revoked {
            for rec in &batch.records {
                if rec.end_ms <= rec.start_ms {
                    return Err(DedupeError::InvalidDuration {
                        start_ms: rec.start_ms,
                        end_ms: rec.end_ms,
                    });
                }
            }
        }

        let mut report = BatchIngestReport::default();
        let mut state_changed = false;

        // Revoked permissions or empty reads must never delete existing records.
        if !batch.permission_revoked {
            for record in batch.records {
                let key = record.key.clone();
                let (outcome, changed) = self.upsert_record_inner(record)?;
                state_changed |= changed;
                report.outcomes.push((key, outcome));
            }

            if !batch.explicit_deletions.is_empty() {
                if state_changed {
                    self.recompute();
                }
                for (key, deleted_at_ms, revision) in batch.explicit_deletions {
                    let (del_outcome, changed) =
                        self.delete_source_record_inner(&key, deleted_at_ms, revision);
                    state_changed |= changed;
                    if !matches!(del_outcome, DeleteOutcome::AlreadyDeletedOrMissing) {
                        report.deletions_applied += 1;
                    }
                }
            }
        }

        if let Some(batch_id) = batch.batch_id {
            if self.state.processed_batch_ids.insert(batch_id) {
                state_changed = true;
            }
        }

        if state_changed {
            self.recompute_and_persist()?;
        }

        Ok(report)
    }

    pub fn attach_late_data(
        &mut self,
        key: &RecordKey,
        patch: LateDataPatch,
    ) -> Result<CanonicalWorkoutId, DedupeError> {
        let effective_key = self.resolve_mirror(key);

        if self.state.tombstones.contains_key(&effective_key) {
            return Err(DedupeError::BlockedByTombstone(effective_key));
        }

        let existing = self
            .state
            .source_records
            .get(&effective_key)
            .ok_or_else(|| DedupeError::RecordNotFound(effective_key.clone()))?;

        let existing_rev = existing.metrics.gps_route_revision;
        let next_completed = patch
            .gps_route_completed
            .unwrap_or(existing.metrics.gps_route_completed);
        let next_consent = patch
            .gps_route_consent
            .unwrap_or(existing.metrics.gps_route_consent);
        let next_points = patch
            .gps_route_points
            .unwrap_or(existing.metrics.gps_route_points);
        let next_hash = patch
            .gps_route_hash
            .clone()
            .or_else(|| existing.metrics.gps_route_hash.clone());

        let gps_same = next_completed == existing.metrics.gps_route_completed
            && next_consent == existing.metrics.gps_route_consent
            && next_points == existing.metrics.gps_route_points
            && next_hash == existing.metrics.gps_route_hash;

        let has_existing_route = existing.metrics.gps_route_hash.is_some()
            || existing.metrics.gps_route_completed
            || existing.metrics.gps_route_points > 0;

        let next_gps_rev = match patch.gps_route_revision {
            Some(in_rev) if in_rev < existing_rev => {
                return Err(DedupeError::StaleRevision {
                    key: effective_key,
                    incoming: in_rev,
                    existing: existing_rev,
                });
            }
            Some(in_rev) if in_rev == existing_rev && has_existing_route => {
                if !gps_same {
                    return Err(DedupeError::StaleRevision {
                        key: effective_key,
                        incoming: in_rev,
                        existing: existing_rev,
                    });
                }
                existing_rev
            }
            Some(in_rev) => in_rev,
            None => {
                if !gps_same {
                    existing_rev + 1
                } else {
                    existing_rev
                }
            }
        };

        let mut updated = existing.clone();
        updated.metrics.gps_route_completed = next_completed;
        updated.metrics.gps_route_consent = next_consent;
        updated.metrics.gps_route_points = next_points;
        updated.metrics.gps_route_hash = next_hash;
        updated.metrics.gps_route_revision = next_gps_rev;

        if let Some(hr_count) = patch.hr_series_count {
            updated.metrics.hr_series_count = hr_count;
        }
        if let Some(avg_hr) = patch.avg_hr_bpm {
            updated.metrics.avg_hr_bpm = Some(avg_hr);
        }
        if let Some(max_hr) = patch.max_hr_bpm {
            updated.metrics.max_hr_bpm = Some(max_hr);
        }

        if &updated != existing {
            self.state
                .source_records
                .insert(effective_key.clone(), updated);
            self.recompute_and_persist()?;
        }

        self.canonical_workouts
            .iter()
            .find(|cw| cw.source_keys.contains(&effective_key))
            .map(|cw| cw.id.clone())
            .ok_or(DedupeError::RecordNotFound(effective_key))
    }

    pub fn delete_source_record(
        &mut self,
        key: &RecordKey,
        deleted_at_ms: TimestampMs,
        revision: u64,
    ) -> Result<DeleteOutcome, DedupeError> {
        let (outcome, changed) = self.delete_source_record_inner(key, deleted_at_ms, revision);
        if changed {
            self.store.save_snapshot(&self.state)?;
        }
        Ok(outcome)
    }

    pub fn attach_review(&mut self, review: WorkoutReview) -> Result<(), DedupeError> {
        self.state.reviews.insert(review.review_id.clone(), review);
        self.recompute_and_persist()
    }

    pub fn resolve_orphaned_review(
        &mut self,
        review_id: &str,
        keep: bool,
    ) -> Result<(), DedupeError> {
        if !self.state.orphaned_reviews.contains_key(review_id) {
            return Err(DedupeError::OrphanedReviewNotFound(review_id.to_string()));
        }

        if keep {
            if let Some(entry) = self.state.orphaned_reviews.get_mut(review_id) {
                entry.status = OrphanedReviewStatus::KeptPrivately;
            }
        } else {
            self.state.orphaned_reviews.remove(review_id);
        }

        self.store.save_snapshot(&self.state)
    }

    pub fn apply_triage_action(&mut self, action: TriageAction) -> Result<DecisionId, DedupeError> {
        if let TriageAction::Undo { decision_id } = action {
            let target_idx = self
                .state
                .decision_log
                .iter()
                .position(|e| e.id == decision_id)
                .ok_or_else(|| DedupeError::DecisionNotFound(decision_id.clone()))?;

            if self.state.decision_log[target_idx].undone {
                return Err(DedupeError::InvalidAction(format!(
                    "decision {} has already been undone",
                    decision_id.0
                )));
            }

            self.state.decision_log[target_idx].undone = true;

            let legacy_checkpoints = self.collect_legacy_checkpoints();
            let mut undone_keys: BTreeSet<RecordKey> = BTreeSet::new();
            for entry in &self.state.decision_log {
                if entry.undone {
                    undone_keys.extend(self.involved_keys_for_entry(entry));
                }
            }
            let base_hints = self.collect_base_hints_for_undo(&undone_keys);

            self.state.manual_groups.clear();
            self.state.keep_separate_pairs.clear();
            self.state.auto_manual_primaries.clear();
            self.state.canonical_id_hints = base_hints;

            let replay_entries: Vec<(bool, TriageAction)> = self
                .state
                .decision_log
                .iter()
                .map(|e| (e.undone, e.action.clone()))
                .collect();

            for (idx, (undone, replay_action)) in replay_entries.iter().enumerate() {
                if let Some(legacy_batch) = legacy_checkpoints.get(&idx) {
                    self.restore_legacy_groups(legacy_batch);
                }
                if *undone || matches!(replay_action, TriageAction::Undo { .. }) {
                    continue;
                }
                self.recompute();
                self.replay_triage_action_gracefully(replay_action);
            }

            if let Some(legacy_batch) = legacy_checkpoints.get(&replay_entries.len()) {
                self.restore_legacy_groups(legacy_batch);
            }

            self.recompute_and_persist()?;
            return Ok(decision_id);
        }

        let prior_state = DecisionUndoSnapshot {
            manual_groups: self.state.manual_groups.clone(),
            keep_separate_pairs: self.state.keep_separate_pairs.clone(),
            auto_manual_primaries: self.state.auto_manual_primaries.clone(),
            canonical_id_hints: self.state.canonical_id_hints.clone(),
        };

        self.apply_triage_action_effect(&action)?;

        self.state.next_decision_seq += 1;
        let decision_id = DecisionId(format!("dec-{:06}", self.state.next_decision_seq));
        self.state.decision_log.push(DecisionLogEntry {
            id: decision_id.clone(),
            action,
            undone: false,
            prior_state,
        });

        self.recompute_and_persist()?;
        Ok(decision_id)
    }

    pub fn set_primary_watch(
        &mut self,
        effective_from_ms: TimestampMs,
        device_id: Option<String>,
    ) -> Result<u64, DedupeError> {
        let version = self
            .state
            .policy
            .append_version(effective_from_ms, device_id);
        self.recompute_and_persist()?;
        Ok(version)
    }

    pub fn upsert_passive_sample(
        &mut self,
        sample: PassiveIntervalSample,
    ) -> Result<IngestOutcome, DedupeError> {
        if self
            .state
            .passive_tombstones
            .iter()
            .any(|t| t.matches(&sample.key))
        {
            return Ok(IngestOutcome::BlockedByTombstone {
                conflict_recorded: false,
            });
        }

        if let Some(existing) = self.state.passive_samples.get(&sample.key) {
            if *existing == sample {
                return Ok(IngestOutcome::IgnoredIdempotent);
            }
            self.state
                .passive_samples
                .insert(sample.key.clone(), sample);
            self.store.save_snapshot(&self.state)?;
            return Ok(IngestOutcome::Updated);
        }

        self.state
            .passive_samples
            .insert(sample.key.clone(), sample);
        self.store.save_snapshot(&self.state)?;
        Ok(IngestOutcome::Inserted)
    }

    pub fn delete_passive_by_prefix(
        &mut self,
        ecosystem: Ecosystem,
        origin_prefix: impl Into<String>,
        deleted_at_ms: TimestampMs,
    ) -> Result<usize, DedupeError> {
        let origin_prefix = origin_prefix.into();
        let tomb = PassiveTombstone {
            ecosystem,
            origin_prefix: origin_prefix.clone(),
            deleted_at_ms,
        };

        if let Some(existing) = self
            .state
            .passive_tombstones
            .iter_mut()
            .find(|t| t.ecosystem == ecosystem && t.origin_prefix == origin_prefix)
        {
            if deleted_at_ms > existing.deleted_at_ms {
                existing.deleted_at_ms = deleted_at_ms;
            }
        } else {
            self.state.passive_tombstones.push(tomb.clone());
        }

        let keys_to_remove: Vec<RecordKey> = self
            .state
            .passive_samples
            .keys()
            .filter(|k| tomb.matches(k))
            .cloned()
            .collect();

        let removed = keys_to_remove.len();
        for key in keys_to_remove {
            self.state.passive_samples.remove(&key);
        }

        self.store.save_snapshot(&self.state)?;
        Ok(removed)
    }

    pub fn reconcile_passive(&self) -> Vec<ReconciledPassiveInterval> {
        let samples: Vec<PassiveIntervalSample> =
            self.state.passive_samples.values().cloned().collect();
        reconcile_passive_intervals(&samples, &self.state.policy)
    }

    pub fn upsert_sleep_session(
        &mut self,
        session: SleepSession,
    ) -> Result<IngestOutcome, DedupeError> {
        if session.end_ms <= session.start_ms {
            return Err(DedupeError::InvalidDuration {
                start_ms: session.start_ms,
                end_ms: session.end_ms,
            });
        }

        if self.state.tombstones.contains_key(&session.key) {
            return Ok(IngestOutcome::BlockedByTombstone {
                conflict_recorded: false,
            });
        }

        if let Some(existing) = self.state.sleep_sessions.get(&session.key) {
            if *existing == session {
                return Ok(IngestOutcome::IgnoredIdempotent);
            }
            self.state
                .sleep_sessions
                .insert(session.key.clone(), session);
            self.store.save_snapshot(&self.state)?;
            return Ok(IngestOutcome::Updated);
        }

        self.state
            .sleep_sessions
            .insert(session.key.clone(), session);
        self.store.save_snapshot(&self.state)?;
        Ok(IngestOutcome::Inserted)
    }

    pub fn delete_sleep_session(
        &mut self,
        key: &RecordKey,
        deleted_at_ms: TimestampMs,
        revision: u64,
    ) -> Result<bool, DedupeError> {
        if let Some(existing) = self.state.tombstones.get_mut(key) {
            if revision > existing.revision {
                existing.revision = revision;
                existing.deleted_at_ms = existing.deleted_at_ms.max(deleted_at_ms);
            }
        } else {
            self.state.tombstones.insert(
                key.clone(),
                Tombstone {
                    key: key.clone(),
                    deleted_at_ms,
                    revision,
                },
            );
        }

        let existed = self.state.sleep_sessions.remove(key).is_some();
        self.store.save_snapshot(&self.state)?;
        Ok(existed)
    }

    pub fn reconcile_sleep(&self) -> Vec<CanonicalSleepEntry> {
        let sessions: Vec<SleepSession> = self.state.sleep_sessions.values().cloned().collect();
        reconcile_sleep_sessions(&sessions, &self.state.policy)
    }

    pub fn canonical_workouts(&self) -> &[CanonicalWorkout] {
        &self.canonical_workouts
    }

    pub fn triage_items(&self) -> &[TriageItem] {
        &self.triage_items
    }

    pub fn unresolved_triage_items(&self) -> Vec<&TriageItem> {
        self.triage_items
            .iter()
            .filter(|item| item.status == TriageStatus::Unresolved)
            .collect()
    }

    pub fn orphaned_reviews(&self) -> Vec<&OrphanedReview> {
        self.state.orphaned_reviews.values().collect()
    }

    pub fn conflicts(&self) -> &[ConflictRecord] {
        &self.state.conflicts
    }

    pub fn source_record(&self, key: &RecordKey) -> Option<&SourceWorkoutRecord> {
        let effective_key = self.resolve_mirror(key);
        self.state.source_records.get(&effective_key)
    }

    pub fn compute_daily_totals(
        &self,
        day_start_ms: TimestampMs,
        day_end_ms: TimestampMs,
    ) -> DailyTotalsSummary {
        let mut summary = DailyTotalsSummary::default();
        let mut included_keys: BTreeSet<&RecordKey> = BTreeSet::new();

        for workout in &self.canonical_workouts {
            if workout.start_ms >= day_start_ms && workout.start_ms < day_end_ms {
                summary.workout_count += 1;
                summary.total_duration_ms += workout.duration_ms;
                if let Some(ref dist) = workout.distance_meters {
                    if dist.value.is_finite() && dist.value > 0.0 {
                        summary.total_distance_meters += dist.value;
                    }
                }
                if let Some(ref energy) = workout.active_energy_kcal {
                    if energy.value.is_finite() && energy.value > 0.0 {
                        summary.total_active_energy_kcal += energy.value;
                    }
                }
                for key in &workout.source_keys {
                    included_keys.insert(key);
                }
            }
        }

        for item in &self.triage_items {
            if item.status != TriageStatus::Unresolved {
                continue;
            }
            let intersects_included = item.record_keys.iter().any(|k| included_keys.contains(k));
            let in_day_range = item
                .time_ranges
                .iter()
                .any(|&(start_ms, _)| start_ms >= day_start_ms && start_ms < day_end_ms);
            if intersects_included || in_day_range {
                summary.unresolved_triage_ids.push(item.id.clone());
            }
        }

        summary.may_include_duplicates = !summary.unresolved_triage_ids.is_empty();
        summary
    }

    pub fn state_snapshot(&self) -> &EngineStateSnapshot {
        &self.state
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    fn resolve_mirror(&self, key: &RecordKey) -> RecordKey {
        let mut current = key.clone();
        let mut visited: BTreeSet<RecordKey> = BTreeSet::new();
        visited.insert(current.clone());

        while let Some(next) = self.state.mirror_map.get(&current) {
            if !visited.insert(next.clone()) {
                break;
            }
            current = next.clone();
        }
        current
    }

    fn remove_key_from_manual_groups(&mut self, key: &RecordKey) {
        self.state.manual_groups.retain(|_, mg| {
            mg.members.remove(key);
            if mg.manual_primary.as_ref() == Some(key) {
                mg.manual_primary = None;
            }
            !mg.members.is_empty()
        });
    }

    fn apply_triage_action_effect(&mut self, action: &TriageAction) -> Result<(), DedupeError> {
        match action {
            TriageAction::Merge {
                keys,
                manual_primary,
            } => {
                let members: BTreeSet<RecordKey> =
                    keys.iter().map(|k| self.resolve_mirror(k)).collect();
                if members.len() < 2 {
                    return Err(DedupeError::InvalidAction(
                        "merge requires at least 2 distinct source records".to_string(),
                    ));
                }
                for key in &members {
                    if !self.state.source_records.contains_key(key) {
                        return Err(DedupeError::RecordNotFound(key.clone()));
                    }
                }
                let resolved_primary = match manual_primary {
                    Some(mp) => {
                        let resolved = self.resolve_mirror(mp);
                        if !members.contains(&resolved) {
                            return Err(DedupeError::InvalidAction(
                                "manual_primary must be one of the merged keys".to_string(),
                            ));
                        }
                        Some(resolved)
                    }
                    None => None,
                };

                // Determine which existing manual groups will still have members after extraction.
                let mut taken_ids: BTreeSet<CanonicalWorkoutId> = BTreeSet::new();
                for (cid, mg) in &self.state.manual_groups {
                    if mg.members.iter().any(|m| !members.contains(m)) {
                        taken_ids.insert(cid.clone());
                    }
                }

                let canonical_id = members
                    .iter()
                    .filter_map(|k| self.state.canonical_id_hints.get(k))
                    .filter(|cid| !taken_ids.contains(*cid))
                    .min()
                    .cloned()
                    .unwrap_or_else(|| derive_unique_canonical_id(&members, &taken_ids));

                for key in &members {
                    self.remove_key_from_manual_groups(key);
                }

                let members_vec: Vec<RecordKey> = members.iter().cloned().collect();
                for i in 0..members_vec.len() {
                    for j in (i + 1)..members_vec.len() {
                        let pair = RecordKey::normalized_pair(
                            members_vec[i].clone(),
                            members_vec[j].clone(),
                        );
                        self.state.keep_separate_pairs.remove(&pair);
                    }
                }

                self.state.auto_manual_primaries.remove(&canonical_id);
                self.state.manual_groups.insert(
                    canonical_id.clone(),
                    ManualGroupRecord {
                        canonical_id: canonical_id.clone(),
                        members: members.clone(),
                        manual_primary: resolved_primary,
                        is_legacy_link: false,
                    },
                );
                for key in &members {
                    self.state
                        .canonical_id_hints
                        .insert(key.clone(), canonical_id.clone());
                }
            }
            TriageAction::KeepSeparate { keys } => {
                let unique_keys: BTreeSet<RecordKey> =
                    keys.iter().map(|k| self.resolve_mirror(k)).collect();
                if unique_keys.len() < 2 {
                    return Err(DedupeError::InvalidAction(
                        "keep_separate requires at least 2 distinct source records".to_string(),
                    ));
                }
                for key in &unique_keys {
                    if !self.state.source_records.contains_key(key) {
                        return Err(DedupeError::RecordNotFound(key.clone()));
                    }
                }

                let keys_vec: Vec<RecordKey> = unique_keys.iter().cloned().collect();
                for i in 0..keys_vec.len() {
                    for j in (i + 1)..keys_vec.len() {
                        let pair =
                            RecordKey::normalized_pair(keys_vec[i].clone(), keys_vec[j].clone());
                        self.state.keep_separate_pairs.insert(pair);
                    }
                }

                let mut removed_from_manual: Vec<RecordKey> = Vec::new();
                self.state.manual_groups.retain(|_, mg| {
                    let overlap_count = mg
                        .members
                        .iter()
                        .filter(|m| unique_keys.contains(*m))
                        .count();
                    if overlap_count > 1 {
                        for key in &unique_keys {
                            if mg.members.remove(key) {
                                removed_from_manual.push(key.clone());
                                if mg.manual_primary.as_ref() == Some(key) {
                                    mg.manual_primary = None;
                                }
                            }
                        }
                        mg.members.len() > 1
                    } else {
                        true
                    }
                });

                for key in removed_from_manual {
                    self.state.canonical_id_hints.remove(&key);
                }
            }
            TriageAction::Split { canonical_id } => {
                let source_keys = self
                    .canonical_workouts
                    .iter()
                    .find(|cw| &cw.id == canonical_id)
                    .map(|cw| cw.source_keys.clone())
                    .ok_or_else(|| DedupeError::CanonicalWorkoutNotFound(canonical_id.clone()))?;

                if source_keys.len() < 2 {
                    return Err(DedupeError::InvalidAction(
                        "cannot split a canonical workout with fewer than 2 sources".to_string(),
                    ));
                }

                for i in 0..source_keys.len() {
                    for j in (i + 1)..source_keys.len() {
                        let pair = RecordKey::normalized_pair(
                            source_keys[i].clone(),
                            source_keys[j].clone(),
                        );
                        self.state.keep_separate_pairs.insert(pair);
                    }
                }

                self.state.manual_groups.remove(canonical_id);
                self.state.auto_manual_primaries.remove(canonical_id);
                for key in &source_keys {
                    self.state.canonical_id_hints.remove(key);
                }
            }
            TriageAction::SetManualPrimary {
                canonical_id,
                primary_key,
            } => {
                let resolved_primary = self.resolve_mirror(primary_key);
                let cw = self
                    .canonical_workouts
                    .iter()
                    .find(|cw| &cw.id == canonical_id)
                    .ok_or_else(|| DedupeError::CanonicalWorkoutNotFound(canonical_id.clone()))?;

                if !cw.source_keys.contains(&resolved_primary) {
                    return Err(DedupeError::MemberNotInGroup {
                        canonical_id: canonical_id.clone(),
                        key: resolved_primary,
                    });
                }

                if let Some(mg) = self.state.manual_groups.get_mut(canonical_id) {
                    mg.manual_primary = Some(resolved_primary);
                } else {
                    self.state
                        .auto_manual_primaries
                        .insert(canonical_id.clone(), resolved_primary);
                }
            }
            TriageAction::Undo { .. } => unreachable!("Undo is handled by apply_triage_action"),
        }

        Ok(())
    }

    fn collect_legacy_checkpoints(
        &self,
    ) -> BTreeMap<usize, Vec<(CanonicalWorkoutId, BTreeSet<RecordKey>)>> {
        let mut checkpoints: BTreeMap<usize, Vec<(CanonicalWorkoutId, BTreeSet<RecordKey>)>> =
            BTreeMap::new();
        let mut seen_legacy_members: BTreeSet<(CanonicalWorkoutId, RecordKey)> = BTreeSet::new();

        let snapshots = self
            .state
            .decision_log
            .iter()
            .map(|e| &e.prior_state.manual_groups)
            .chain(std::iter::once(&self.state.manual_groups));

        for (step, manual_groups) in snapshots.enumerate() {
            for (cid, mg) in manual_groups {
                if !mg.is_legacy_link {
                    continue;
                }
                let live_members: BTreeSet<RecordKey> = mg
                    .members
                    .iter()
                    .map(|k| self.resolve_mirror(k))
                    .filter(|k| self.state.source_records.contains_key(k))
                    .collect();
                if live_members.is_empty() {
                    continue;
                }
                let has_new_member = live_members
                    .iter()
                    .any(|m| !seen_legacy_members.contains(&(cid.clone(), m.clone())));
                if has_new_member {
                    for m in &live_members {
                        seen_legacy_members.insert((cid.clone(), m.clone()));
                    }
                    checkpoints
                        .entry(step)
                        .or_default()
                        .push((cid.clone(), live_members));
                }
            }
        }

        checkpoints
    }

    fn restore_legacy_groups(&mut self, groups: &[(CanonicalWorkoutId, BTreeSet<RecordKey>)]) {
        for (cid, members) in groups {
            let live_members: BTreeSet<RecordKey> = members
                .iter()
                .map(|k| self.resolve_mirror(k))
                .filter(|k| self.state.source_records.contains_key(k))
                .collect();
            if live_members.is_empty() {
                continue;
            }

            // Keep legacy groups disjoint from any other manual groups.
            self.state.manual_groups.retain(|other_cid, mg| {
                if other_cid == cid {
                    return true;
                }
                for key in &live_members {
                    mg.members.remove(key);
                    if mg.manual_primary.as_ref() == Some(key) {
                        mg.manual_primary = None;
                    }
                }
                !mg.members.is_empty()
            });

            let entry = self
                .state
                .manual_groups
                .entry(cid.clone())
                .or_insert_with(|| ManualGroupRecord {
                    canonical_id: cid.clone(),
                    members: BTreeSet::new(),
                    manual_primary: None,
                    is_legacy_link: true,
                });
            entry.members.extend(live_members.iter().cloned());
            entry.is_legacy_link = true;
            entry.manual_primary = entry
                .manual_primary
                .clone()
                .filter(|p| entry.members.contains(p));

            let members_vec: Vec<RecordKey> = entry.members.iter().cloned().collect();
            for i in 0..members_vec.len() {
                for j in (i + 1)..members_vec.len() {
                    let pair =
                        RecordKey::normalized_pair(members_vec[i].clone(), members_vec[j].clone());
                    self.state.keep_separate_pairs.remove(&pair);
                }
            }

            for member in &entry.members {
                self.state
                    .canonical_id_hints
                    .insert(member.clone(), cid.clone());
            }
        }
    }

    fn involved_keys_for_entry(&self, entry: &DecisionLogEntry) -> BTreeSet<RecordKey> {
        let mut keys = BTreeSet::new();
        match &entry.action {
            TriageAction::Merge {
                keys: action_keys,
                manual_primary,
            } => {
                for k in action_keys {
                    keys.insert(self.resolve_mirror(k));
                }
                if let Some(p) = manual_primary {
                    keys.insert(self.resolve_mirror(p));
                }
            }
            TriageAction::KeepSeparate { keys: action_keys } => {
                for k in action_keys {
                    keys.insert(self.resolve_mirror(k));
                }
            }
            TriageAction::Split { canonical_id } => {
                for (k, cid) in &entry.prior_state.canonical_id_hints {
                    if cid == canonical_id {
                        keys.insert(self.resolve_mirror(k));
                    }
                }
                if let Some(mg) = entry.prior_state.manual_groups.get(canonical_id) {
                    for k in &mg.members {
                        keys.insert(self.resolve_mirror(k));
                    }
                }
            }
            TriageAction::SetManualPrimary {
                canonical_id,
                primary_key,
            } => {
                keys.insert(self.resolve_mirror(primary_key));
                for (k, cid) in &entry.prior_state.canonical_id_hints {
                    if cid == canonical_id {
                        keys.insert(self.resolve_mirror(k));
                    }
                }
            }
            TriageAction::Undo { .. } => {}
        }
        keys
    }

    fn collect_base_hints_for_undo(
        &self,
        undone_keys: &BTreeSet<RecordKey>,
    ) -> BTreeMap<RecordKey, CanonicalWorkoutId> {
        let mut base_hints: BTreeMap<RecordKey, CanonicalWorkoutId> = BTreeMap::new();

        for entry in &self.state.decision_log {
            for (key, cid) in &entry.prior_state.canonical_id_hints {
                let resolved = self.resolve_mirror(key);
                if self.state.source_records.contains_key(&resolved) {
                    base_hints.entry(resolved).or_insert_with(|| cid.clone());
                }
            }
        }

        for (key, cid) in &self.state.canonical_id_hints {
            let resolved = self.resolve_mirror(key);
            if self.state.source_records.contains_key(&resolved) && !undone_keys.contains(&resolved)
            {
                base_hints.entry(resolved).or_insert_with(|| cid.clone());
            }
        }

        base_hints
    }

    fn replay_triage_action_gracefully(&mut self, action: &TriageAction) {
        let adjusted = match action {
            TriageAction::Merge {
                keys,
                manual_primary,
            } => {
                let live_keys: Vec<RecordKey> = keys
                    .iter()
                    .map(|k| self.resolve_mirror(k))
                    .filter(|k| self.state.source_records.contains_key(k))
                    .collect();
                let unique_live: BTreeSet<RecordKey> = live_keys.iter().cloned().collect();
                if unique_live.len() < 2 {
                    return;
                }
                let live_primary = manual_primary
                    .as_ref()
                    .map(|p| self.resolve_mirror(p))
                    .filter(|p| unique_live.contains(p));
                TriageAction::Merge {
                    keys: live_keys,
                    manual_primary: live_primary,
                }
            }
            TriageAction::KeepSeparate { keys } => {
                let live_keys: Vec<RecordKey> = keys
                    .iter()
                    .map(|k| self.resolve_mirror(k))
                    .filter(|k| self.state.source_records.contains_key(k))
                    .collect();
                let unique_live: BTreeSet<RecordKey> = live_keys.iter().cloned().collect();
                if unique_live.len() < 2 {
                    return;
                }
                TriageAction::KeepSeparate { keys: live_keys }
            }
            TriageAction::Split { .. } | TriageAction::SetManualPrimary { .. } => action.clone(),
            TriageAction::Undo { .. } => return,
        };

        // Dependent decisions whose target vanished after an undone decision or deletion
        // are skipped gracefully so Undo itself succeeds cleanly.
        let _ = self.apply_triage_action_effect(&adjusted);
    }

    fn upsert_record_inner(
        &mut self,
        mut record: SourceWorkoutRecord,
    ) -> Result<(IngestOutcome, bool), DedupeError> {
        if record.end_ms <= record.start_ms {
            return Err(DedupeError::InvalidDuration {
                start_ms: record.start_ms,
                end_ms: record.end_ms,
            });
        }

        if self.state.mirror_map.contains_key(&record.key) {
            let original_key = self.resolve_mirror(&record.key);
            return Ok((IngestOutcome::CollapsedMirror { original_key }, false));
        }

        if self.state.tombstones.contains_key(&record.key) {
            if record.contains_new_user_edit {
                self.state.conflicts.push(ConflictRecord {
                    key: record.key,
                    reason: "incoming user edit against tombstoned record".to_string(),
                    incoming_revision: record.revision,
                });
                return Ok((
                    IngestOutcome::BlockedByTombstone {
                        conflict_recorded: true,
                    },
                    true,
                ));
            }
            return Ok((
                IngestOutcome::BlockedByTombstone {
                    conflict_recorded: false,
                },
                false,
            ));
        }

        if let Some(existing) = self.state.source_records.get(&record.key) {
            if *existing == record {
                return Ok((IngestOutcome::IgnoredIdempotent, false));
            }

            if record.revision < existing.revision {
                return Ok((IngestOutcome::IgnoredIdempotent, false));
            }

            let gps_changed = gps_payload_changed(&existing.metrics, &record.metrics);
            if gps_changed {
                if record.metrics.gps_route_revision <= existing.metrics.gps_route_revision {
                    record.metrics.gps_route_revision = existing.metrics.gps_route_revision + 1;
                }
            } else {
                // Never regress internally bumped route revision on replay.
                record.metrics.gps_route_revision = record
                    .metrics
                    .gps_route_revision
                    .max(existing.metrics.gps_route_revision);
                if *existing == record {
                    return Ok((IngestOutcome::IgnoredIdempotent, false));
                }
            }

            self.state.source_records.insert(record.key.clone(), record);
            return Ok((IngestOutcome::Updated, true));
        }

        self.state.source_records.insert(record.key.clone(), record);
        Ok((IngestOutcome::Inserted, true))
    }

    fn delete_source_record_inner(
        &mut self,
        key: &RecordKey,
        deleted_at_ms: TimestampMs,
        revision: u64,
    ) -> (DeleteOutcome, bool) {
        let effective_key = self.resolve_mirror(key);

        if let Some(existing_tomb) = self.state.tombstones.get_mut(&effective_key) {
            let mut updated = false;
            if revision > existing_tomb.revision {
                existing_tomb.revision = revision;
                existing_tomb.deleted_at_ms = existing_tomb.deleted_at_ms.max(deleted_at_ms);
                updated = true;
            }
            if !self.state.source_records.contains_key(&effective_key) {
                return (DeleteOutcome::AlreadyDeletedOrMissing, updated);
            }
        } else {
            self.state.tombstones.insert(
                effective_key.clone(),
                Tombstone {
                    key: effective_key.clone(),
                    deleted_at_ms,
                    revision,
                },
            );
        }

        if !self.state.source_records.contains_key(&effective_key) {
            return (DeleteOutcome::AlreadyDeletedOrMissing, true);
        }

        // Capture prior canonical workout metadata before removal.
        let prior_group = self
            .canonical_workouts
            .iter()
            .find(|cw| cw.source_keys.contains(&effective_key))
            .map(|cw| {
                let remaining: Vec<RecordKey> = cw
                    .source_keys
                    .iter()
                    .filter(|k| *k != &effective_key)
                    .cloned()
                    .collect();
                let hk_uuids: BTreeSet<String> = cw.healthkit_uuids.iter().cloned().collect();
                (cw.id.clone(), hk_uuids, remaining)
            });

        let deleted_record = self.state.source_records.remove(&effective_key);
        let mut old_hk_uuids: BTreeSet<String> = BTreeSet::new();
        if let Some(ref rec) = deleted_record {
            if let Some(uuid) = rec.effective_healthkit_uuid() {
                old_hk_uuids.insert(uuid.to_string());
            }
        }

        let old_canonical_id = if let Some((cid, hk_uuids, remaining)) = prior_group {
            old_hk_uuids.extend(hk_uuids);
            for rem in &remaining {
                self.state
                    .canonical_id_hints
                    .insert(rem.clone(), cid.clone());
            }
            cid
        } else {
            self.state
                .canonical_id_hints
                .get(&effective_key)
                .cloned()
                .unwrap_or_else(|| CanonicalWorkoutId(format!("cw-{}", effective_key.stable_key())))
        };

        self.state.canonical_id_hints.remove(&effective_key);
        self.remove_key_from_manual_groups(&effective_key);
        self.state
            .auto_manual_primaries
            .retain(|_, primary| primary != &effective_key);

        self.recompute();

        if let Some(surviving) = self
            .canonical_workouts
            .iter()
            .find(|cw| cw.id == old_canonical_id)
        {
            let new_primary = surviving.primary_key.clone();
            // Ensure any review linked solely via the deleted HealthKit UUID remains
            // bound to the surviving canonical workout ID.
            let mut rebound_review = false;
            for review in self.state.reviews.values_mut() {
                if review.linked_canonical_id.is_none()
                    && review
                        .linked_healthkit_uuid
                        .as_ref()
                        .is_some_and(|u| old_hk_uuids.contains(u))
                {
                    review.linked_canonical_id = Some(old_canonical_id.clone());
                    rebound_review = true;
                }
            }
            if rebound_review {
                self.recompute();
            }
            return (
                DeleteOutcome::GroupRecomputed {
                    canonical_id: old_canonical_id,
                    new_primary,
                },
                true,
            );
        }

        // All sources for this canonical workout are gone: retain linked reviews privately.
        self.state.auto_manual_primaries.remove(&old_canonical_id);
        let live_hk_uuids: BTreeSet<&str> = self
            .canonical_workouts
            .iter()
            .flat_map(|cw| cw.healthkit_uuids.iter().map(String::as_str))
            .collect();

        let review_ids_to_orphan: Vec<String> = self
            .state
            .reviews
            .iter()
            .filter(|(_, review)| {
                let matches_canonical =
                    review.linked_canonical_id.as_ref() == Some(&old_canonical_id);
                let matches_orphaned_hk = review
                    .linked_healthkit_uuid
                    .as_deref()
                    .is_some_and(|u| old_hk_uuids.contains(u) && !live_hk_uuids.contains(u));
                matches_canonical || matches_orphaned_hk
            })
            .map(|(id, _)| id.clone())
            .collect();

        let mut orphaned_review_ids = Vec::with_capacity(review_ids_to_orphan.len());
        for review_id in review_ids_to_orphan {
            if let Some(review) = self.state.reviews.remove(&review_id) {
                self.state.orphaned_reviews.insert(
                    review_id.clone(),
                    OrphanedReview {
                        review,
                        original_canonical_id: old_canonical_id.clone(),
                        status: OrphanedReviewStatus::PromptKeepOrDelete,
                    },
                );
                orphaned_review_ids.push(review_id);
            }
        }
        orphaned_review_ids.sort();

        (
            DeleteOutcome::CanonicalRemoved {
                canonical_id: old_canonical_id,
                orphaned_review_ids,
            },
            true,
        )
    }

    fn recompute_and_persist(&mut self) -> Result<(), DedupeError> {
        self.recompute();
        self.store.save_snapshot(&self.state)
    }

    fn recompute(&mut self) {
        let mut candidate_groups: Vec<CandidateGroup> = Vec::new();
        let mut triage_items: Vec<TriageItem> = Vec::new();

        // Step A: Collect active manual groups intact.
        let mut manual_member_keys: BTreeSet<RecordKey> = BTreeSet::new();
        let mut active_manual_indices: Vec<(CanonicalWorkoutId, Vec<RecordKey>, usize)> =
            Vec::new();

        for (cid, mg) in &self.state.manual_groups {
            let live_members: Vec<RecordKey> = mg
                .members
                .iter()
                .filter(|k| self.state.source_records.contains_key(*k))
                .cloned()
                .collect();
            if live_members.is_empty() {
                continue;
            }
            for k in &live_members {
                manual_member_keys.insert(k.clone());
            }
            let manual_primary = mg
                .manual_primary
                .clone()
                .filter(|p| live_members.contains(p));
            let group_idx = candidate_groups.len();
            candidate_groups.push(CandidateGroup {
                members: live_members.clone(),
                manual_canonical_id: Some(cid.clone()),
                manual_primary,
                is_manual_group: true,
                possible_duplicate: false,
            });
            active_manual_indices.push((cid.clone(), live_members, group_idx));
        }

        // Step B: Remaining live records not in any manual group.
        let free_records: Vec<&SourceWorkoutRecord> = self
            .state
            .source_records
            .values()
            .filter(|rec| !manual_member_keys.contains(&rec.key))
            .collect();

        // Step C: Detect conflicts between free records and existing manual groups.
        let mut conflicting_free_keys: BTreeSet<RecordKey> = BTreeSet::new();

        for free_rec in &free_records {
            for (mg_cid, mg_members, mg_group_idx) in &active_manual_indices {
                let mut conflict_overlaps: Vec<PairOverlapDetail> = Vec::new();
                let mut conflict_reasons: BTreeSet<TriageReason> = BTreeSet::new();

                for member_key in mg_members {
                    let member_rec = &self.state.source_records[member_key];
                    let (first, second) = if free_rec.key <= member_rec.key {
                        (*free_rec, member_rec)
                    } else {
                        (member_rec, *free_rec)
                    };
                    match evaluate_pair(first, second, &self.state.keep_separate_pairs) {
                        PairVerdict::AutoMatch(stats) => {
                            conflict_reasons.insert(TriageReason::ConflictsWithManualGroup);
                            conflict_overlaps.push(PairOverlapDetail {
                                key_a: first.key.clone(),
                                key_b: second.key.clone(),
                                overlap_ms: stats.overlap_ms,
                                ratio_a: stats.ratio_a,
                                ratio_b: stats.ratio_b,
                            });
                        }
                        PairVerdict::NeedsReview { stats, reasons } => {
                            conflict_reasons.insert(TriageReason::ConflictsWithManualGroup);
                            conflict_reasons.extend(reasons);
                            conflict_overlaps.push(PairOverlapDetail {
                                key_a: first.key.clone(),
                                key_b: second.key.clone(),
                                overlap_ms: stats.overlap_ms,
                                ratio_a: stats.ratio_a,
                                ratio_b: stats.ratio_b,
                            });
                        }
                        PairVerdict::NoRelation => {}
                    }
                }

                if !conflict_overlaps.is_empty() {
                    conflicting_free_keys.insert(free_rec.key.clone());
                    candidate_groups[*mg_group_idx].possible_duplicate = true;

                    let mut involved_keys: BTreeSet<RecordKey> =
                        mg_members.iter().cloned().collect();
                    involved_keys.insert(free_rec.key.clone());
                    let record_keys: Vec<RecordKey> = involved_keys.into_iter().collect();

                    conflict_overlaps
                        .sort_by(|a, b| a.key_a.cmp(&b.key_a).then_with(|| a.key_b.cmp(&b.key_b)));

                    let (source_labels, time_ranges) =
                        collect_labels_and_ranges(&record_keys, &self.state.source_records);

                    triage_items.push(TriageItem {
                        id: TriageId(format!(
                            "triage-conflict-{}__{}",
                            mg_cid.0,
                            free_rec.key.stable_key()
                        )),
                        kind: TriageKind::ManualGroupConflict,
                        record_keys,
                        source_labels,
                        time_ranges,
                        overlap_ratios: conflict_overlaps,
                        reasons: conflict_reasons.into_iter().collect(),
                        status: TriageStatus::Unresolved,
                    });
                }
            }
        }

        // Conflicting free records remain separate singletons marked possible_duplicate.
        for key in &conflicting_free_keys {
            candidate_groups.push(CandidateGroup {
                members: vec![key.clone()],
                manual_canonical_id: None,
                manual_primary: None,
                is_manual_group: false,
                possible_duplicate: true,
            });
        }

        // Step D: Partition non-conflicting free records via auto-match clique analysis.
        let non_conflicting_free: Vec<&SourceWorkoutRecord> = free_records
            .into_iter()
            .filter(|rec| !conflicting_free_keys.contains(&rec.key))
            .collect();

        let analysis =
            partition_auto_components(&non_conflicting_free, &self.state.keep_separate_pairs);

        let mut covered_triage_pairs: BTreeSet<(RecordKey, RecordKey)> = BTreeSet::new();

        for mut clique in analysis.auto_cliques {
            clique.sort();
            clique.dedup();
            candidate_groups.push(CandidateGroup {
                members: clique,
                manual_canonical_id: None,
                manual_primary: None,
                is_manual_group: false,
                possible_duplicate: false,
            });
        }

        for failed in analysis.failed_cliques {
            let mut sorted_keys = failed.members;
            sorted_keys.sort();
            sorted_keys.dedup();

            let mut overlap_ratios: Vec<PairOverlapDetail> = Vec::new();
            for i in 0..sorted_keys.len() {
                for j in (i + 1)..sorted_keys.len() {
                    let key_a = &sorted_keys[i];
                    let key_b = &sorted_keys[j];
                    covered_triage_pairs
                        .insert(RecordKey::normalized_pair(key_a.clone(), key_b.clone()));
                    let rec_a = &self.state.source_records[key_a];
                    let rec_b = &self.state.source_records[key_b];
                    let stats = compute_overlap(rec_a, rec_b);
                    overlap_ratios.push(PairOverlapDetail {
                        key_a: key_a.clone(),
                        key_b: key_b.clone(),
                        overlap_ms: stats.overlap_ms,
                        ratio_a: stats.ratio_a,
                        ratio_b: stats.ratio_b,
                    });
                }
            }

            let mut reasons: BTreeSet<TriageReason> = BTreeSet::from([TriageReason::FailedClique]);
            for fp in failed.failing_pairs {
                reasons.extend(fp.reasons);
            }

            let (source_labels, time_ranges) =
                collect_labels_and_ranges(&sorted_keys, &self.state.source_records);
            let joined_id = sorted_keys
                .iter()
                .map(RecordKey::stable_key)
                .collect::<Vec<_>>()
                .join("__");

            triage_items.push(TriageItem {
                id: TriageId(format!("triage-clique-{joined_id}")),
                kind: TriageKind::FailedClique,
                record_keys: sorted_keys.clone(),
                source_labels,
                time_ranges,
                overlap_ratios,
                reasons: reasons.into_iter().collect(),
                status: TriageStatus::Unresolved,
            });

            for key in sorted_keys {
                candidate_groups.push(CandidateGroup {
                    members: vec![key],
                    manual_canonical_id: None,
                    manual_primary: None,
                    is_manual_group: false,
                    possible_duplicate: true,
                });
            }
        }

        for key in analysis.singletons {
            candidate_groups.push(CandidateGroup {
                members: vec![key],
                manual_canonical_id: None,
                manual_primary: None,
                is_manual_group: false,
                possible_duplicate: false,
            });
        }

        // Map each key to its candidate group index for Step E cross-group pair checks.
        let mut key_to_group: BTreeMap<RecordKey, usize> = BTreeMap::new();
        for (idx, group) in candidate_groups.iter().enumerate() {
            for key in &group.members {
                key_to_group.insert(key.clone(), idx);
            }
        }

        // Step E: Pairwise NeedsReview triage items across distinct non-conflicting groups.
        for i in 0..non_conflicting_free.len() {
            for j in (i + 1)..non_conflicting_free.len() {
                let rec_a = non_conflicting_free[i];
                let rec_b = non_conflicting_free[j];
                let group_a = key_to_group[&rec_a.key];
                let group_b = key_to_group[&rec_b.key];
                if group_a == group_b {
                    continue;
                }
                let pair = RecordKey::normalized_pair(rec_a.key.clone(), rec_b.key.clone());
                if covered_triage_pairs.contains(&pair) {
                    continue;
                }

                let (first, second) = if rec_a.key <= rec_b.key {
                    (rec_a, rec_b)
                } else {
                    (rec_b, rec_a)
                };

                if let PairVerdict::NeedsReview { stats, reasons } =
                    evaluate_pair(first, second, &self.state.keep_separate_pairs)
                {
                    candidate_groups[group_a].possible_duplicate = true;
                    candidate_groups[group_b].possible_duplicate = true;

                    let unique_reasons: BTreeSet<TriageReason> = reasons.into_iter().collect();
                    let record_keys = vec![first.key.clone(), second.key.clone()];
                    let source_labels = vec![
                        first.attribution.display_label(),
                        second.attribution.display_label(),
                    ];
                    let time_ranges = vec![
                        (first.start_ms, first.end_ms),
                        (second.start_ms, second.end_ms),
                    ];
                    let overlap_ratios = vec![PairOverlapDetail {
                        key_a: first.key.clone(),
                        key_b: second.key.clone(),
                        overlap_ms: stats.overlap_ms,
                        ratio_a: stats.ratio_a,
                        ratio_b: stats.ratio_b,
                    }];

                    triage_items.push(TriageItem {
                        id: TriageId(format!(
                            "triage-pair-{}__{}",
                            first.key.stable_key(),
                            second.key.stable_key()
                        )),
                        kind: TriageKind::PairReview,
                        record_keys,
                        source_labels,
                        time_ranges,
                        overlap_ratios,
                        reasons: unique_reasons.into_iter().collect(),
                        status: TriageStatus::Unresolved,
                    });
                }
            }
        }

        // Step F: Deterministic and stable CanonicalWorkoutId assignment.
        let mut used_ids: BTreeSet<CanonicalWorkoutId> = BTreeSet::new();
        for group in &candidate_groups {
            if let Some(ref cid) = group.manual_canonical_id {
                used_ids.insert(cid.clone());
            }
        }

        // Sort non-manual group indices deterministically by sorted member keys before ID allocation.
        let mut non_manual_indices: Vec<usize> = candidate_groups
            .iter()
            .enumerate()
            .filter(|(_, g)| g.manual_canonical_id.is_none())
            .map(|(idx, _)| idx)
            .collect();
        non_manual_indices.sort_by(|&a, &b| {
            candidate_groups[a]
                .members
                .cmp(&candidate_groups[b].members)
        });

        let mut assigned_ids: Vec<Option<CanonicalWorkoutId>> = vec![None; candidate_groups.len()];
        for (idx, group) in candidate_groups.iter().enumerate() {
            if let Some(ref cid) = group.manual_canonical_id {
                assigned_ids[idx] = Some(cid.clone());
            }
        }

        for idx in non_manual_indices {
            let members = &candidate_groups[idx].members;
            let chosen = members
                .iter()
                .filter_map(|k| self.state.canonical_id_hints.get(k))
                .filter(|cid| !used_ids.contains(*cid))
                .min()
                .cloned()
                .unwrap_or_else(|| {
                    let member_set: BTreeSet<RecordKey> = members.iter().cloned().collect();
                    derive_unique_canonical_id(&member_set, &used_ids)
                });
            used_ids.insert(chosen.clone());
            assigned_ids[idx] = Some(chosen);
        }

        // Refresh canonical_id_hints for all live members so subsequent updates/deletes preserve IDs.
        let mut new_hints: BTreeMap<RecordKey, CanonicalWorkoutId> = BTreeMap::new();
        for (idx, group) in candidate_groups.iter().enumerate() {
            let cid = assigned_ids[idx]
                .as_ref()
                .expect("every candidate group has an assigned canonical id");
            for key in &group.members {
                new_hints.insert(key.clone(), cid.clone());
            }
        }
        self.state.canonical_id_hints = new_hints;

        // Step G: Resolve each group view with attributed metrics, sets, and matching reviews.
        let mut canonical_workouts: Vec<CanonicalWorkout> =
            Vec::with_capacity(candidate_groups.len());

        for (idx, group) in candidate_groups.into_iter().enumerate() {
            let cid = assigned_ids[idx]
                .take()
                .expect("every candidate group has an assigned canonical id");

            let member_refs: Vec<&SourceWorkoutRecord> = group
                .members
                .iter()
                .map(|k| &self.state.source_records[k])
                .collect();

            let effective_manual_primary = if group.is_manual_group {
                group.manual_primary.as_ref()
            } else {
                self.state
                    .auto_manual_primaries
                    .get(&cid)
                    .filter(|p| group.members.contains(*p))
            };

            let group_hk_uuids: BTreeSet<&str> = member_refs
                .iter()
                .filter_map(|m| m.effective_healthkit_uuid())
                .collect();

            let matching_reviews: Vec<WorkoutReview> = self
                .state
                .reviews
                .values()
                .filter(|review| {
                    review.linked_canonical_id.as_ref() == Some(&cid)
                        || review
                            .linked_healthkit_uuid
                            .as_deref()
                            .is_some_and(|u| group_hk_uuids.contains(u))
                })
                .cloned()
                .collect();

            let canonical = resolve_group_view(
                cid,
                &member_refs,
                effective_manual_primary,
                group.is_manual_group,
                group.possible_duplicate,
                &self.state.policy,
                matching_reviews,
            );
            canonical_workouts.push(canonical);
        }

        canonical_workouts
            .sort_by(|a, b| a.start_ms.cmp(&b.start_ms).then_with(|| a.id.cmp(&b.id)));
        triage_items.sort_by(|a, b| a.id.cmp(&b.id));

        self.canonical_workouts = canonical_workouts;
        self.triage_items = triage_items;
    }
}

fn gps_payload_changed(old: &WorkoutMetrics, new: &WorkoutMetrics) -> bool {
    old.gps_route_completed != new.gps_route_completed
        || old.gps_route_consent != new.gps_route_consent
        || old.gps_route_points != new.gps_route_points
        || old.gps_route_hash != new.gps_route_hash
}

fn derive_unique_canonical_id(
    members: &BTreeSet<RecordKey>,
    used_ids: &BTreeSet<CanonicalWorkoutId>,
) -> CanonicalWorkoutId {
    let min_key = members
        .iter()
        .next()
        .expect("canonical group must contain at least one member");
    let base = format!("cw-{}", min_key.stable_key());
    let candidate = CanonicalWorkoutId(base.clone());
    if !used_ids.contains(&candidate) {
        return candidate;
    }
    let mut suffix: u64 = 1;
    loop {
        let next = CanonicalWorkoutId(format!("{base}-{suffix}"));
        if !used_ids.contains(&next) {
            return next;
        }
        suffix += 1;
    }
}

fn collect_labels_and_ranges(
    keys: &[RecordKey],
    records: &BTreeMap<RecordKey, SourceWorkoutRecord>,
) -> (Vec<String>, Vec<(TimestampMs, TimestampMs)>) {
    let mut labels = Vec::with_capacity(keys.len());
    let mut ranges = Vec::with_capacity(keys.len());
    for key in keys {
        let rec = &records[key];
        labels.push(rec.attribution.display_label());
        ranges.push((rec.start_ms, rec.end_ms));
    }
    (labels, ranges)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::MemoryStore;
    #[cfg(feature = "sqlite")]
    use crate::store::SqliteStore;
    use crate::types::{parse_rfc3339_to_ms, DeviceKind, SourceAttribution, WorkoutSubtype};

    fn ts(iso: &str) -> TimestampMs {
        parse_rfc3339_to_ms(iso).expect("valid RFC3339 timestamp")
    }

    #[allow(clippy::too_many_arguments)]
    fn make_record(
        ecosystem: Ecosystem,
        origin_id: &str,
        subtype: WorkoutSubtype,
        start_iso: &str,
        end_iso: &str,
        app: &str,
        device_id: &str,
        device_kind: DeviceKind,
        hr_series_count: u32,
    ) -> SourceWorkoutRecord {
        let mut metrics = WorkoutMetrics::default();
        if hr_series_count > 0 {
            metrics.hr_series_count = hr_series_count;
            metrics.avg_hr_bpm = Some(145.0);
        }
        SourceWorkoutRecord {
            key: RecordKey::new(ecosystem, origin_id),
            revision: 1,
            title: None,
            subtype,
            start_ms: ts(start_iso),
            end_ms: ts(end_iso),
            tz_offset_minutes: Some(0),
            attribution: SourceAttribution::new(
                ecosystem,
                Some(app.to_string()),
                Some(device_id.to_string()),
                device_kind,
            ),
            metrics,
            hearth_fit: None,
            healthkit_uuid: None,
            contains_new_user_edit: false,
        }
    }

    fn find_group_containing<'a>(
        engine: &'a DedupeEngine<impl DedupeStore>,
        key: &RecordKey,
    ) -> &'a CanonicalWorkout {
        engine
            .canonical_workouts()
            .iter()
            .find(|cw| cw.source_keys.contains(key))
            .expect("source key must belong to a canonical workout")
    }

    fn assert_all_source_records_intact(
        engine: &DedupeEngine<impl DedupeStore>,
        keys: &[&RecordKey],
    ) {
        for key in keys {
            assert!(
                engine.source_record(key).is_some(),
                "source record {key:?} must never be deleted by triage or undo"
            );
        }
    }

    #[test]
    fn undo_reverts_only_target_decision_preserving_later_unrelated_decisions() {
        // Case 1: Undo KeepSeparate(A, B) while later unrelated Merge(C, D) and
        // SetManualPrimary(cw_ef, F) survive untouched.
        {
            let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
            let a = make_record(
                Ecosystem::AppleHealth,
                "run-a",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T08:00:00Z",
                "2026-06-15T08:40:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                200,
            );
            let b = make_record(
                Ecosystem::HealthConnect,
                "run-b",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T08:01:00Z",
                "2026-06-15T08:41:00Z",
                "app-beta",
                "watch-beta",
                DeviceKind::WatchOrWearable,
                50,
            );
            // C and D do not auto-match (different subtypes / disjoint windows).
            let c = make_record(
                Ecosystem::AppleHealth,
                "walk-c",
                WorkoutSubtype::Walking,
                "2026-06-15T10:00:00Z",
                "2026-06-15T10:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                100,
            );
            let d = make_record(
                Ecosystem::HealthConnect,
                "hike-d",
                WorkoutSubtype::Hiking,
                "2026-06-15T10:25:00Z",
                "2026-06-15T11:00:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );
            // E and F auto-match; E is richer automatic primary, then F is set as manual primary.
            let e = make_record(
                Ecosystem::AppleHealth,
                "cycle-e",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-15T14:00:00Z",
                "2026-06-15T15:00:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                300,
            );
            let f = make_record(
                Ecosystem::HealthConnect,
                "cycle-f",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-15T14:00:30Z",
                "2026-06-15T15:00:30Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );

            let (ka, kb, kc, kd, ke, kf) = (
                a.key.clone(),
                b.key.clone(),
                c.key.clone(),
                d.key.clone(),
                e.key.clone(),
                f.key.clone(),
            );
            for rec in [a, b, c, d, e, f] {
                engine.upsert_record(rec).unwrap();
            }

            let cw_ef_id = find_group_containing(&engine, &ke).id.clone();
            assert_eq!(find_group_containing(&engine, &ke).primary_key, ke);

            let d1 = engine
                .apply_triage_action(TriageAction::KeepSeparate {
                    keys: vec![ka.clone(), kb.clone()],
                })
                .unwrap();
            let _d2 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![kc.clone(), kd.clone()],
                    manual_primary: None,
                })
                .unwrap();
            let _d3 = engine
                .apply_triage_action(TriageAction::SetManualPrimary {
                    canonical_id: cw_ef_id.clone(),
                    primary_key: kf.clone(),
                })
                .unwrap();

            assert_ne!(
                find_group_containing(&engine, &ka).id,
                find_group_containing(&engine, &kb).id
            );

            // Undo D1 surgically.
            engine
                .apply_triage_action(TriageAction::Undo { decision_id: d1 })
                .unwrap();

            // (A, B) reverts and auto-merges again.
            let cw_ab = find_group_containing(&engine, &ka);
            assert_eq!(cw_ab.source_keys, vec![ka.clone(), kb.clone()]);

            // Later unrelated Merge(C, D) survives untouched.
            let cw_cd = find_group_containing(&engine, &kc);
            assert!(cw_cd.is_manual_group);
            assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);

            // Later unrelated SetManualPrimary(cw_ef, F) survives untouched.
            let cw_ef = find_group_containing(&engine, &ke);
            assert_eq!(cw_ef.id, cw_ef_id);
            assert_eq!(cw_ef.manual_primary, Some(kf.clone()));
            assert_eq!(cw_ef.primary_key, kf);

            assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd, &ke, &kf]);
        }

        // Case 2: Undo Merge(A, B) while later unrelated KeepSeparate(C, D) and
        // Split(cw_ef) survive untouched.
        {
            let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
            let a = make_record(
                Ecosystem::AppleHealth,
                "str-a",
                WorkoutSubtype::TraditionalStrength,
                "2026-06-15T07:00:00Z",
                "2026-06-15T07:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                120,
            );
            let b = make_record(
                Ecosystem::HealthConnect,
                "yoga-b",
                WorkoutSubtype::Yoga,
                "2026-06-15T07:20:00Z",
                "2026-06-15T07:50:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );
            let c = make_record(
                Ecosystem::AppleHealth,
                "run-c",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T09:00:00Z",
                "2026-06-15T09:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                100,
            );
            let d = make_record(
                Ecosystem::HealthConnect,
                "run-d",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T09:00:00Z",
                "2026-06-15T09:30:00Z",
                "app-beta",
                "watch-beta",
                DeviceKind::WatchOrWearable,
                80,
            );
            let e = make_record(
                Ecosystem::AppleHealth,
                "row-e",
                WorkoutSubtype::Rowing,
                "2026-06-15T12:00:00Z",
                "2026-06-15T12:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                100,
            );
            let f = make_record(
                Ecosystem::HealthConnect,
                "row-f",
                WorkoutSubtype::Rowing,
                "2026-06-15T12:01:00Z",
                "2026-06-15T12:31:00Z",
                "app-beta",
                "watch-beta",
                DeviceKind::WatchOrWearable,
                80,
            );

            let (ka, kb, kc, kd, ke, kf) = (
                a.key.clone(),
                b.key.clone(),
                c.key.clone(),
                d.key.clone(),
                e.key.clone(),
                f.key.clone(),
            );
            for rec in [a, b, c, d, e, f] {
                engine.upsert_record(rec).unwrap();
            }

            let cw_ef_id = find_group_containing(&engine, &ke).id.clone();

            let d1 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![ka.clone(), kb.clone()],
                    manual_primary: Some(kb.clone()),
                })
                .unwrap();
            let _d2 = engine
                .apply_triage_action(TriageAction::KeepSeparate {
                    keys: vec![kc.clone(), kd.clone()],
                })
                .unwrap();
            let _d3 = engine
                .apply_triage_action(TriageAction::Split {
                    canonical_id: cw_ef_id,
                })
                .unwrap();

            engine
                .apply_triage_action(TriageAction::Undo { decision_id: d1 })
                .unwrap();

            // (A, B) unmerges.
            assert_eq!(
                find_group_containing(&engine, &ka).source_keys,
                vec![ka.clone()]
            );
            assert_eq!(
                find_group_containing(&engine, &kb).source_keys,
                vec![kb.clone()]
            );
            // KeepSeparate(C, D) survives untouched.
            assert_ne!(
                find_group_containing(&engine, &kc).id,
                find_group_containing(&engine, &kd).id
            );
            // Split(cw_ef) survives untouched.
            assert_ne!(
                find_group_containing(&engine, &ke).id,
                find_group_containing(&engine, &kf).id
            );

            assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd, &ke, &kf]);
        }

        // Case 3: Undo Split(cw_ab) while later unrelated Merge(C, D) survives untouched.
        {
            let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
            let a = make_record(
                Ecosystem::AppleHealth,
                "swim-a",
                WorkoutSubtype::SwimmingIndoor,
                "2026-06-15T08:00:00Z",
                "2026-06-15T08:45:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                150,
            );
            let b = make_record(
                Ecosystem::HealthConnect,
                "swim-b",
                WorkoutSubtype::SwimmingIndoor,
                "2026-06-15T08:00:30Z",
                "2026-06-15T08:45:30Z",
                "app-beta",
                "watch-beta",
                DeviceKind::WatchOrWearable,
                120,
            );
            let c = make_record(
                Ecosystem::AppleHealth,
                "core-c",
                WorkoutSubtype::CoreTraining,
                "2026-06-15T16:00:00Z",
                "2026-06-15T16:20:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                60,
            );
            let d = make_record(
                Ecosystem::HealthConnect,
                "pilates-d",
                WorkoutSubtype::Pilates,
                "2026-06-15T16:05:00Z",
                "2026-06-15T16:30:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );

            let (ka, kb, kc, kd) = (a.key.clone(), b.key.clone(), c.key.clone(), d.key.clone());
            for rec in [a, b, c, d] {
                engine.upsert_record(rec).unwrap();
            }

            let cw_ab_id = find_group_containing(&engine, &ka).id.clone();
            let d1 = engine
                .apply_triage_action(TriageAction::Split {
                    canonical_id: cw_ab_id,
                })
                .unwrap();
            let _d2 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![kc.clone(), kd.clone()],
                    manual_primary: None,
                })
                .unwrap();

            engine
                .apply_triage_action(TriageAction::Undo { decision_id: d1 })
                .unwrap();

            // (A, B) re-merges via auto-matching.
            assert_eq!(
                find_group_containing(&engine, &ka).source_keys,
                vec![ka.clone(), kb.clone()]
            );
            // Merge(C, D) survives untouched.
            let cw_cd = find_group_containing(&engine, &kc);
            assert!(cw_cd.is_manual_group);
            assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);

            assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd]);
        }

        // Case 4: Undo SetManualPrimary(cw_ab, B) while later unrelated Merge(C, D)
        // survives untouched.
        {
            let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
            let a = make_record(
                Ecosystem::AppleHealth,
                "run-auto-a",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T06:00:00Z",
                "2026-06-15T06:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                250,
            );
            let b = make_record(
                Ecosystem::HealthConnect,
                "run-auto-b",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T06:00:00Z",
                "2026-06-15T06:30:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );
            let c = make_record(
                Ecosystem::AppleHealth,
                "walk-late-c",
                WorkoutSubtype::Walking,
                "2026-06-15T18:00:00Z",
                "2026-06-15T18:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                90,
            );
            let d = make_record(
                Ecosystem::HealthConnect,
                "hike-late-d",
                WorkoutSubtype::Hiking,
                "2026-06-15T18:20:00Z",
                "2026-06-15T19:00:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );

            let (ka, kb, kc, kd) = (a.key.clone(), b.key.clone(), c.key.clone(), d.key.clone());
            for rec in [a, b, c, d] {
                engine.upsert_record(rec).unwrap();
            }

            let cw_ab_id = find_group_containing(&engine, &ka).id.clone();
            assert_eq!(find_group_containing(&engine, &ka).primary_key, ka);

            let d1 = engine
                .apply_triage_action(TriageAction::SetManualPrimary {
                    canonical_id: cw_ab_id,
                    primary_key: kb.clone(),
                })
                .unwrap();
            let _d2 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![kc.clone(), kd.clone()],
                    manual_primary: None,
                })
                .unwrap();

            assert_eq!(find_group_containing(&engine, &ka).primary_key, kb);

            engine
                .apply_triage_action(TriageAction::Undo { decision_id: d1 })
                .unwrap();

            // (A, B) returns to automatic primary A.
            let cw_ab = find_group_containing(&engine, &ka);
            assert_eq!(cw_ab.source_keys, vec![ka.clone(), kb.clone()]);
            assert_eq!(cw_ab.manual_primary, None);
            assert_eq!(cw_ab.primary_key, ka);

            // Merge(C, D) survives untouched.
            let cw_cd = find_group_containing(&engine, &kc);
            assert!(cw_cd.is_manual_group);
            assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);

            assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd]);
        }
    }

    #[test]
    fn undo_dependent_later_action_skips_gracefully_and_preserves_unrelated() {
        let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
        let a = make_record(
            Ecosystem::AppleHealth,
            "dep-a",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T08:00:00Z",
            "2026-06-15T08:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            180,
        );
        let b = make_record(
            Ecosystem::HealthConnect,
            "dep-b",
            WorkoutSubtype::Yoga,
            "2026-06-15T08:15:00Z",
            "2026-06-15T08:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );
        let c = make_record(
            Ecosystem::AppleHealth,
            "unrel-c",
            WorkoutSubtype::Walking,
            "2026-06-15T11:00:00Z",
            "2026-06-15T11:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            100,
        );
        let d = make_record(
            Ecosystem::HealthConnect,
            "unrel-d",
            WorkoutSubtype::Hiking,
            "2026-06-15T11:15:00Z",
            "2026-06-15T11:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );

        let (ka, kb, kc, kd) = (a.key.clone(), b.key.clone(), c.key.clone(), d.key.clone());
        for rec in [a, b, c, d] {
            engine.upsert_record(rec).unwrap();
        }

        // D1 merges A and B; D2 sets manual primary B on that merged group; D3 merges C and D.
        let d1 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![ka.clone(), kb.clone()],
                manual_primary: None,
            })
            .unwrap();
        let cw_ab_id = find_group_containing(&engine, &ka).id.clone();
        let _d2 = engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: cw_ab_id,
                primary_key: kb.clone(),
            })
            .unwrap();
        let _d3 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![kc.clone(), kd.clone()],
                manual_primary: None,
            })
            .unwrap();

        // Undoing D1 must succeed cleanly even though D2 targeted the merged (A, B) group.
        let undone_id = engine
            .apply_triage_action(TriageAction::Undo {
                decision_id: d1.clone(),
            })
            .unwrap();
        assert_eq!(undone_id, d1);

        // A and B are separated cleanly with no manual primary.
        let cw_a = find_group_containing(&engine, &ka);
        let cw_b = find_group_containing(&engine, &kb);
        assert_eq!(cw_a.source_keys, vec![ka.clone()]);
        assert_eq!(cw_b.source_keys, vec![kb.clone()]);
        assert_eq!(cw_a.manual_primary, None);
        assert_eq!(cw_b.manual_primary, None);

        // Unrelated Merge(C, D) survives untouched.
        let cw_cd = find_group_containing(&engine, &kc);
        assert!(cw_cd.is_manual_group);
        assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);

        // Error handling on already-undone and unknown decision IDs.
        assert!(matches!(
            engine.apply_triage_action(TriageAction::Undo { decision_id: d1 }),
            Err(DedupeError::InvalidAction(_))
        ));
        assert!(matches!(
            engine.apply_triage_action(TriageAction::Undo {
                decision_id: DecisionId("dec-999999".to_string()),
            }),
            Err(DedupeError::DecisionNotFound(_))
        ));

        assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd]);
    }

    #[test]
    fn undo_out_of_order_produces_identical_state_in_both_orders() {
        let setup_engine = || {
            let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
            let a = make_record(
                Ecosystem::AppleHealth,
                "ooo-a",
                WorkoutSubtype::Walking,
                "2026-06-15T07:00:00Z",
                "2026-06-15T07:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                100,
            );
            let b = make_record(
                Ecosystem::HealthConnect,
                "ooo-b",
                WorkoutSubtype::Hiking,
                "2026-06-15T07:20:00Z",
                "2026-06-15T07:50:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );
            let c = make_record(
                Ecosystem::AppleHealth,
                "ooo-c",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T10:00:00Z",
                "2026-06-15T10:30:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                200,
            );
            let d = make_record(
                Ecosystem::HealthConnect,
                "ooo-d",
                WorkoutSubtype::RunningOutdoor,
                "2026-06-15T10:00:00Z",
                "2026-06-15T10:30:00Z",
                "app-beta",
                "watch-beta",
                DeviceKind::WatchOrWearable,
                100,
            );
            let e = make_record(
                Ecosystem::AppleHealth,
                "ooo-e",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-15T14:00:00Z",
                "2026-06-15T14:45:00Z",
                "app-alpha",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                220,
            );
            let f = make_record(
                Ecosystem::HealthConnect,
                "ooo-f",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-15T14:00:00Z",
                "2026-06-15T14:45:00Z",
                "app-beta",
                "phone-beta",
                DeviceKind::Phone,
                0,
            );
            let keys = (
                a.key.clone(),
                b.key.clone(),
                c.key.clone(),
                d.key.clone(),
                e.key.clone(),
                f.key.clone(),
            );
            for rec in [a, b, c, d, e, f] {
                engine.upsert_record(rec).unwrap();
            }
            let cw_ef_id = find_group_containing(&engine, &keys.4).id.clone();

            let d1 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![keys.0.clone(), keys.1.clone()],
                    manual_primary: None,
                })
                .unwrap();
            let d2 = engine
                .apply_triage_action(TriageAction::KeepSeparate {
                    keys: vec![keys.2.clone(), keys.3.clone()],
                })
                .unwrap();
            let d3 = engine
                .apply_triage_action(TriageAction::SetManualPrimary {
                    canonical_id: cw_ef_id,
                    primary_key: keys.5.clone(),
                })
                .unwrap();
            (engine, keys, (d1, d2, d3))
        };

        // Order 1: undo D1, then D2, then D3.
        let (mut eng1, (ka, kb, kc, kd, ke, kf), (d1, d2, d3)) = setup_engine();
        eng1.apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .unwrap();
        assert_eq!(
            find_group_containing(&eng1, &ka).source_keys,
            vec![ka.clone()]
        );
        assert_ne!(
            find_group_containing(&eng1, &kc).id,
            find_group_containing(&eng1, &kd).id
        );
        assert_eq!(find_group_containing(&eng1, &ke).primary_key, kf);

        eng1.apply_triage_action(TriageAction::Undo { decision_id: d2 })
            .unwrap();
        assert_eq!(
            find_group_containing(&eng1, &kc).source_keys,
            vec![kc.clone(), kd.clone()]
        );
        assert_eq!(find_group_containing(&eng1, &ke).primary_key, kf);

        eng1.apply_triage_action(TriageAction::Undo { decision_id: d3 })
            .unwrap();
        assert_eq!(find_group_containing(&eng1, &ke).primary_key, ke);

        // Order 2: undo D3, then D1, then D2.
        let (mut eng2, _, (d1, d2, d3)) = setup_engine();
        eng2.apply_triage_action(TriageAction::Undo { decision_id: d3 })
            .unwrap();
        assert_eq!(find_group_containing(&eng2, &ke).primary_key, ke);
        assert_eq!(
            find_group_containing(&eng2, &ka).source_keys,
            vec![ka.clone(), kb.clone()]
        );
        assert_ne!(
            find_group_containing(&eng2, &kc).id,
            find_group_containing(&eng2, &kd).id
        );

        eng2.apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .unwrap();
        assert_eq!(
            find_group_containing(&eng2, &ka).source_keys,
            vec![ka.clone()]
        );
        assert_ne!(
            find_group_containing(&eng2, &kc).id,
            find_group_containing(&eng2, &kd).id
        );

        eng2.apply_triage_action(TriageAction::Undo { decision_id: d2 })
            .unwrap();

        assert_eq!(eng1.canonical_workouts(), eng2.canonical_workouts());
        assert_all_source_records_intact(&eng1, &[&ka, &kb, &kc, &kd, &ke, &kf]);
        assert_all_source_records_intact(&eng2, &[&ka, &kb, &kc, &kd, &ke, &kf]);
    }

    #[test]
    fn undo_preserves_legacy_links_across_unrelated_and_split_decisions() {
        let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();
        let l1 = make_record(
            Ecosystem::HearthFit,
            "legacy-1",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T06:00:00Z",
            "2026-06-15T06:45:00Z",
            "hearth-fit",
            "phone-alpha",
            DeviceKind::Phone,
            0,
        );
        let l2 = make_record(
            Ecosystem::AppleHealth,
            "legacy-2",
            WorkoutSubtype::Yoga,
            "2026-06-15T06:05:00Z",
            "2026-06-15T06:50:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            180,
        );
        let l3 = make_record(
            Ecosystem::HearthFit,
            "legacy-3",
            WorkoutSubtype::CoreTraining,
            "2026-06-15T09:00:00Z",
            "2026-06-15T09:30:00Z",
            "hearth-fit",
            "phone-alpha",
            DeviceKind::Phone,
            0,
        );
        let l4 = make_record(
            Ecosystem::HealthConnect,
            "legacy-4",
            WorkoutSubtype::Pilates,
            "2026-06-15T09:05:00Z",
            "2026-06-15T09:35:00Z",
            "app-beta",
            "watch-beta",
            DeviceKind::WatchOrWearable,
            140,
        );
        let a = make_record(
            Ecosystem::AppleHealth,
            "other-a",
            WorkoutSubtype::Walking,
            "2026-06-15T13:00:00Z",
            "2026-06-15T13:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            100,
        );
        let b = make_record(
            Ecosystem::HealthConnect,
            "other-b",
            WorkoutSubtype::Hiking,
            "2026-06-15T13:15:00Z",
            "2026-06-15T13:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );

        let (kl1, kl2, kl3, kl4, ka, kb) = (
            l1.key.clone(),
            l2.key.clone(),
            l3.key.clone(),
            l4.key.clone(),
            a.key.clone(),
            b.key.clone(),
        );
        for rec in [l1, l2, l3, l4, a, b] {
            engine.upsert_record(rec).unwrap();
        }

        // Import first legacy link before any triage decision.
        let legacy_12_id = engine.import_legacy_link(kl1.clone(), kl2.clone()).unwrap();

        // D1 splits legacy_12; then a second legacy link is imported AFTER D1.
        let d1 = engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: legacy_12_id.clone(),
            })
            .unwrap();
        let legacy_34_id = engine.import_legacy_link(kl3.clone(), kl4.clone()).unwrap();

        // D2 merges unrelated (A, B); D3 sets manual primary on legacy_34.
        let d2 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![ka.clone(), kb.clone()],
                manual_primary: None,
            })
            .unwrap();
        let d3 = engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: legacy_34_id.clone(),
                primary_key: kl3.clone(),
            })
            .unwrap();

        // Undo D2: Split(legacy_12) and SetManualPrimary(legacy_34, L3) both survive,
        // and legacy_34 remains linked.
        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d2 })
            .unwrap();
        assert_eq!(
            find_group_containing(&engine, &ka).source_keys,
            vec![ka.clone()]
        );
        assert_ne!(
            find_group_containing(&engine, &kl1).id,
            find_group_containing(&engine, &kl2).id
        );
        let cw_34 = find_group_containing(&engine, &kl3);
        assert_eq!(cw_34.id, legacy_34_id);
        assert_eq!(cw_34.source_keys, vec![kl4.clone(), kl3.clone()]);
        assert_eq!(cw_34.manual_primary, Some(kl3.clone()));

        // Undo D1: legacy_12 is restored while legacy_34's manual primary still survives.
        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .unwrap();
        let cw_12 = find_group_containing(&engine, &kl1);
        assert_eq!(cw_12.id, legacy_12_id);
        assert!(cw_12.is_manual_group);
        assert_eq!(cw_12.source_keys, vec![kl2.clone(), kl1.clone()]);
        assert_eq!(
            find_group_containing(&engine, &kl3).manual_primary,
            Some(kl3.clone())
        );

        // Undo D3: legacy_34 stays linked as a legacy group, reverting only its manual primary.
        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d3 })
            .unwrap();
        let cw_34_after = find_group_containing(&engine, &kl3);
        assert_eq!(cw_34_after.id, legacy_34_id);
        assert!(cw_34_after.is_manual_group);
        assert_eq!(cw_34_after.manual_primary, None);
        assert_eq!(cw_34_after.primary_key, kl4);

        assert_all_source_records_intact(&engine, &[&kl1, &kl2, &kl3, &kl4, &ka, &kb]);
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn undo_persists_surgically_across_sqlite_restart() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("dedupe-undo.sqlite");

        let a = make_record(
            Ecosystem::AppleHealth,
            "sql-a",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T08:00:00Z",
            "2026-06-15T08:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            200,
        );
        let b = make_record(
            Ecosystem::HealthConnect,
            "sql-b",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T08:00:30Z",
            "2026-06-15T08:30:30Z",
            "app-beta",
            "watch-beta",
            DeviceKind::WatchOrWearable,
            100,
        );
        let c = make_record(
            Ecosystem::AppleHealth,
            "sql-c",
            WorkoutSubtype::Walking,
            "2026-06-15T11:00:00Z",
            "2026-06-15T11:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            90,
        );
        let d = make_record(
            Ecosystem::HealthConnect,
            "sql-d",
            WorkoutSubtype::Hiking,
            "2026-06-15T11:15:00Z",
            "2026-06-15T11:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );
        let e = make_record(
            Ecosystem::AppleHealth,
            "sql-e",
            WorkoutSubtype::CyclingOutdoor,
            "2026-06-15T15:00:00Z",
            "2026-06-15T16:00:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            260,
        );
        let f = make_record(
            Ecosystem::HealthConnect,
            "sql-f",
            WorkoutSubtype::CyclingOutdoor,
            "2026-06-15T15:00:00Z",
            "2026-06-15T16:00:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );

        let (ka, kb, kc, kd, ke, kf) = (
            a.key.clone(),
            b.key.clone(),
            c.key.clone(),
            d.key.clone(),
            e.key.clone(),
            f.key.clone(),
        );

        let (d1, d2, cw_ef_id) = {
            let store = SqliteStore::open(&db_path).unwrap();
            let mut engine = DedupeEngine::new(store).unwrap();
            for rec in [a, b, c, d, e, f] {
                engine.upsert_record(rec).unwrap();
            }
            let cw_ef_id = find_group_containing(&engine, &ke).id.clone();

            let d1 = engine
                .apply_triage_action(TriageAction::KeepSeparate {
                    keys: vec![ka.clone(), kb.clone()],
                })
                .unwrap();
            let d2 = engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![kc.clone(), kd.clone()],
                    manual_primary: None,
                })
                .unwrap();
            let _d3 = engine
                .apply_triage_action(TriageAction::SetManualPrimary {
                    canonical_id: cw_ef_id.clone(),
                    primary_key: kf.clone(),
                })
                .unwrap();

            engine
                .apply_triage_action(TriageAction::Undo {
                    decision_id: d1.clone(),
                })
                .unwrap();
            (d1, d2, cw_ef_id)
        };

        // Reopen from SQLite and verify surgical undo survived restart.
        let store = SqliteStore::open(&db_path).unwrap();
        let mut reopened = DedupeEngine::new(store).unwrap();

        assert_eq!(
            find_group_containing(&reopened, &ka).source_keys,
            vec![ka.clone(), kb.clone()]
        );
        let cw_cd = find_group_containing(&reopened, &kc);
        assert!(cw_cd.is_manual_group);
        assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);
        let cw_ef = find_group_containing(&reopened, &ke);
        assert_eq!(cw_ef.id, cw_ef_id);
        assert_eq!(cw_ef.manual_primary, Some(kf.clone()));
        assert_eq!(cw_ef.primary_key, kf);

        // Re-undoing D1 after restart is rejected; undoing D2 after restart reverts only D2.
        assert!(matches!(
            reopened.apply_triage_action(TriageAction::Undo { decision_id: d1 }),
            Err(DedupeError::InvalidAction(_))
        ));
        reopened
            .apply_triage_action(TriageAction::Undo { decision_id: d2 })
            .unwrap();
        assert_eq!(
            find_group_containing(&reopened, &kc).source_keys,
            vec![kc.clone()]
        );
        assert_eq!(
            find_group_containing(&reopened, &kd).source_keys,
            vec![kd.clone()]
        );
        assert_eq!(
            find_group_containing(&reopened, &ke).manual_primary,
            Some(kf.clone())
        );

        assert_all_source_records_intact(&reopened, &[&ka, &kb, &kc, &kd, &ke, &kf]);
    }

    #[test]
    fn undo_preserves_reverse_ingested_split_and_partial_deleted_merge() {
        let mut engine = DedupeEngine::new(MemoryStore::new()).unwrap();

        // Ingest F (lexicographically greater key) BEFORE E so their auto-matched
        // canonical ID is derived from F (`cw-health_connect:rev-f`).
        let f = make_record(
            Ecosystem::HealthConnect,
            "rev-f",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T08:00:00Z",
            "2026-06-15T08:30:00Z",
            "app-beta",
            "watch-beta",
            DeviceKind::WatchOrWearable,
            100,
        );
        let e = make_record(
            Ecosystem::AppleHealth,
            "rev-e",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T08:00:30Z",
            "2026-06-15T08:30:30Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            200,
        );
        let a = make_record(
            Ecosystem::AppleHealth,
            "pair-a",
            WorkoutSubtype::Walking,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            80,
        );
        let b = make_record(
            Ecosystem::HealthConnect,
            "pair-b",
            WorkoutSubtype::Hiking,
            "2026-06-15T10:15:00Z",
            "2026-06-15T10:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );
        let c = make_record(
            Ecosystem::AppleHealth,
            "tri-c",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T14:00:00Z",
            "2026-06-15T14:30:00Z",
            "app-alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            100,
        );
        let d = make_record(
            Ecosystem::HealthConnect,
            "tri-d",
            WorkoutSubtype::Yoga,
            "2026-06-15T14:15:00Z",
            "2026-06-15T14:45:00Z",
            "app-beta",
            "phone-beta",
            DeviceKind::Phone,
            0,
        );
        let g = make_record(
            Ecosystem::HearthFit,
            "tri-g",
            WorkoutSubtype::Pilates,
            "2026-06-15T14:20:00Z",
            "2026-06-15T14:50:00Z",
            "hearth-fit",
            "phone-alpha",
            DeviceKind::Phone,
            0,
        );

        let (ka, kb, kc, kd, ke, kf, kg) = (
            a.key.clone(),
            b.key.clone(),
            c.key.clone(),
            d.key.clone(),
            e.key.clone(),
            f.key.clone(),
            g.key.clone(),
        );
        for rec in [f, e, a, b, c, d, g] {
            engine.upsert_record(rec).unwrap();
        }

        let cw_ef_id = find_group_containing(&engine, &ke).id.clone();
        assert_eq!(cw_ef_id.0, "cw-health_connect:rev-f");

        let d1 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![ka.clone(), kb.clone()],
                manual_primary: None,
            })
            .unwrap();
        let _d2 = engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: cw_ef_id,
            })
            .unwrap();
        let _d3 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![kc.clone(), kd.clone(), kg.clone()],
                manual_primary: None,
            })
            .unwrap();

        // Delete one member (G) from the 3-way merged group (C, D, G).
        engine
            .delete_source_record(&kg, ts("2026-06-15T16:00:00Z"), 2)
            .unwrap();

        // Undo D1 surgically.
        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .unwrap();

        // (A, B) unmerges.
        assert_eq!(
            find_group_containing(&engine, &ka).source_keys,
            vec![ka.clone()]
        );
        assert_eq!(
            find_group_containing(&engine, &kb).source_keys,
            vec![kb.clone()]
        );
        // Split(cw-health_connect:rev-f) survives even though E < F lexicographically.
        assert_ne!(
            find_group_containing(&engine, &ke).id,
            find_group_containing(&engine, &kf).id
        );
        // Surviving members (C, D) of the 3-way merge remain merged after G's deletion.
        let cw_cd = find_group_containing(&engine, &kc);
        assert!(cw_cd.is_manual_group);
        assert_eq!(cw_cd.source_keys, vec![kc.clone(), kd.clone()]);

        assert_all_source_records_intact(&engine, &[&ka, &kb, &kc, &kd, &ke, &kf]);
    }
}
