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
            let entry = self
                .state
                .decision_log
                .iter_mut()
                .find(|e| e.id == decision_id)
                .ok_or_else(|| DedupeError::DecisionNotFound(decision_id.clone()))?;

            if entry.undone {
                return Err(DedupeError::InvalidAction(format!(
                    "decision {} has already been undone",
                    decision_id.0
                )));
            }

            let prior = entry.prior_state.clone();
            entry.undone = true;

            self.state.manual_groups = prior.manual_groups;
            self.state.keep_separate_pairs = prior.keep_separate_pairs;
            self.state.auto_manual_primaries = prior.auto_manual_primaries;
            self.state.canonical_id_hints = prior.canonical_id_hints;

            self.recompute_and_persist()?;
            return Ok(decision_id);
        }

        let prior_state = DecisionUndoSnapshot {
            manual_groups: self.state.manual_groups.clone(),
            keep_separate_pairs: self.state.keep_separate_pairs.clone(),
            auto_manual_primaries: self.state.auto_manual_primaries.clone(),
            canonical_id_hints: self.state.canonical_id_hints.clone(),
        };

        match &action {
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
            TriageAction::Undo { .. } => unreachable!("handled above"),
        }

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
