use crate::types::{
    BatchIngestReport, CanonicalSleepEntry, CanonicalWorkout, CanonicalWorkoutId, ConflictRecord,
    DailyTotalsSummary, DecisionId, DedupeError, DedupeStore, DeleteOutcome, Ecosystem,
    EngineStateSnapshot, IngestOutcome, LateDataPatch, OrphanedReview, PassiveIntervalSample,
    ReconciledPassiveInterval, RecordKey, SleepSession, SourceWorkoutRecord, SyncBatch,
    TimestampMs, TriageAction, TriageItem, WorkoutReview,
};

/// Stateful multi-source de-duplication, triage, passive interval, and sleep engine.
pub struct DedupeEngine<S: DedupeStore> {
    _store: S,
    _state: EngineStateSnapshot,
    _canonical_workouts: Vec<CanonicalWorkout>,
    _triage_items: Vec<TriageItem>,
}

impl<S: DedupeStore> DedupeEngine<S> {
    pub fn new(_store: S) -> Result<Self, DedupeError> {
        todo!("load persisted state from store and recompute derived views")
    }

    pub fn register_mirror(
        &mut self,
        _mirror: RecordKey,
        _original: RecordKey,
    ) -> Result<(), DedupeError> {
        todo!("register mirror mapping and persist")
    }

    pub fn import_legacy_link(
        &mut self,
        _local_key: RecordKey,
        _imported_key: RecordKey,
    ) -> Result<CanonicalWorkoutId, DedupeError> {
        todo!("preserve legacy Hearth Fit overlap link during migration")
    }

    pub fn upsert_record(
        &mut self,
        _record: SourceWorkoutRecord,
    ) -> Result<IngestOutcome, DedupeError> {
        todo!("ingest or update source record respecting mirror map and tombstones")
    }

    pub fn ingest_sync_batch(
        &mut self,
        _batch: SyncBatch,
    ) -> Result<BatchIngestReport, DedupeError> {
        todo!("ingest batch idempotently; empty reads or revoked permissions never delete")
    }

    pub fn attach_late_data(
        &mut self,
        _key: &RecordKey,
        _patch: LateDataPatch,
    ) -> Result<CanonicalWorkoutId, DedupeError> {
        todo!("attach late GPS route or HR series while preserving canonical ID, HealthKit UUID, and reviews")
    }

    pub fn delete_source_record(
        &mut self,
        _key: &RecordKey,
        _deleted_at_ms: TimestampMs,
        _revision: u64,
    ) -> Result<DeleteOutcome, DedupeError> {
        todo!("tombstone source record, recompute winner or remove canonical and retain private review")
    }

    pub fn attach_review(&mut self, _review: WorkoutReview) -> Result<(), DedupeError> {
        todo!("attach or update user review linked to canonical workout or HealthKit UUID")
    }

    pub fn resolve_orphaned_review(
        &mut self,
        _review_id: &str,
        _keep: bool,
    ) -> Result<(), DedupeError> {
        todo!("keep privately or delete an orphaned Hearth Fit review")
    }

    pub fn apply_triage_action(
        &mut self,
        _action: TriageAction,
    ) -> Result<DecisionId, DedupeError> {
        todo!("apply Merge, KeepSeparate, Split, SetManualPrimary, or Undo and persist")
    }

    pub fn set_primary_watch(
        &mut self,
        _effective_from_ms: TimestampMs,
        _device_id: Option<String>,
    ) -> Result<u64, DedupeError> {
        todo!("append primary watch policy version and recompute")
    }

    pub fn upsert_passive_sample(
        &mut self,
        _sample: PassiveIntervalSample,
    ) -> Result<IngestOutcome, DedupeError> {
        todo!("upsert passive interval sample respecting passive tombstones")
    }

    pub fn delete_passive_by_prefix(
        &mut self,
        _ecosystem: Ecosystem,
        _origin_prefix: impl Into<String>,
        _deleted_at_ms: TimestampMs,
    ) -> Result<usize, DedupeError> {
        todo!(
            "soft-delete and tombstone matching passive samples including colon-suffixed children"
        )
    }

    pub fn reconcile_passive(&self) -> Vec<ReconciledPassiveInterval> {
        todo!("reconcile active passive interval samples under versioned device policy")
    }

    pub fn upsert_sleep_session(
        &mut self,
        _session: SleepSession,
    ) -> Result<IngestOutcome, DedupeError> {
        todo!("upsert sleep session and persist")
    }

    pub fn delete_sleep_session(
        &mut self,
        _key: &RecordKey,
        _deleted_at_ms: TimestampMs,
        _revision: u64,
    ) -> Result<bool, DedupeError> {
        todo!("delete and tombstone sleep session")
    }

    pub fn reconcile_sleep(&self) -> Vec<CanonicalSleepEntry> {
        todo!("reconcile overlapping sleep sessions while preserving separate naps")
    }

    pub fn canonical_workouts(&self) -> &[CanonicalWorkout] {
        &self._canonical_workouts
    }

    pub fn triage_items(&self) -> &[TriageItem] {
        &self._triage_items
    }

    pub fn unresolved_triage_items(&self) -> Vec<&TriageItem> {
        todo!("return unresolved triage items")
    }

    pub fn orphaned_reviews(&self) -> Vec<&OrphanedReview> {
        todo!("return orphaned reviews")
    }

    pub fn conflicts(&self) -> &[ConflictRecord] {
        &self._state.conflicts
    }

    pub fn source_record(&self, _key: &RecordKey) -> Option<&SourceWorkoutRecord> {
        todo!("look up active source record")
    }

    pub fn compute_daily_totals(
        &self,
        _day_start_ms: TimestampMs,
        _day_end_ms: TimestampMs,
    ) -> DailyTotalsSummary {
        todo!("compute daily totals counting each canonical workout once with duplicate warning")
    }

    pub fn state_snapshot(&self) -> &EngineStateSnapshot {
        &self._state
    }
}
