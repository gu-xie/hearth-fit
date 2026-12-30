use anyhow::Result;
use chrono::Utc;
use pulsebridge_core::db::Database;
use pulsebridge_core::types::Ecosystem;
use rusqlite::{params, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};

pub const READONLY_CUTOVER_VERSION: &str = "m1-readonly-cutover-v1";
pub const BLOCKED_OUTBOX_ACK_MARKER: &str = "blocked:readonly_cutover";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct CutoverReport {
    pub outbound_health_writes: String,
    pub cutover_version: String,
    pub executed_at: String,
    pub newly_blocked_outbox_ops: usize,
    pub blocked_legacy_outbox_ops: usize,
    pub preserved_mirror_components: usize,
    pub preserved_sync_targets: usize,
    pub already_enforced: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct CutoverStatus {
    pub outbound_health_writes: String,
    pub outbox_pending: usize,
    pub blocked_legacy_outbox_ops: usize,
    pub preserved_mirror_components: usize,
    pub preserved_sync_targets: usize,
}

/// Idempotently enforces the read-only health cutover on both fresh installs and upgrades from
/// legacy PulseBridge databases that may still contain queued outbound `upsert` or `retract` ops.
///
/// Guarantees:
/// 1. Creates `vault_cutover_state` (`CREATE TABLE IF NOT EXISTS`) recording disabled outbound writes.
/// 2. Marks all pending (`acked_at IS NULL`) `sync_outbox` rows with `acked_at = 'blocked:readonly_cutover'`.
/// 3. Preserves `mirror_components` and `sync_targets` verbatim so existing on-device mirrors stay
///    in place, collapse without duplicating on re-read, and retain deletion classification.
pub fn enforce_readonly_cutover(db: &mut Database) -> Result<CutoverReport> {
    let now = Utc::now().to_rfc3339();
    let tx = db.conn_mut().transaction()?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS vault_cutover_state (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            outbound_health_writes TEXT NOT NULL CHECK (outbound_health_writes = 'disabled'),
            cutover_version TEXT NOT NULL,
            blocked_outbox_ops INTEGER NOT NULL DEFAULT 0,
            preserved_mirror_components INTEGER NOT NULL DEFAULT 0,
            preserved_sync_targets INTEGER NOT NULL DEFAULT 0,
            first_enforced_at TEXT NOT NULL,
            last_verified_at TEXT NOT NULL
        );",
    )?;

    let already_enforced: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM vault_cutover_state WHERE id = 1)",
        [],
        |r| r.get(0),
    )?;

    let newly_blocked = tx.execute(
        "UPDATE sync_outbox SET acked_at = ?1 WHERE acked_at IS NULL",
        [BLOCKED_OUTBOX_ACK_MARKER],
    )?;

    let blocked_legacy_outbox_ops: i64 = tx.query_row(
        "SELECT count(*) FROM sync_outbox WHERE acked_at = ?1",
        [BLOCKED_OUTBOX_ACK_MARKER],
        |r| r.get(0),
    )?;
    let preserved_mirror_components: i64 = tx.query_row(
        "SELECT count(*) FROM mirror_components",
        [],
        |r| r.get(0),
    )?;
    let preserved_sync_targets: i64 = tx.query_row(
        "SELECT count(*) FROM sync_targets",
        [],
        |r| r.get(0),
    )?;

    tx.execute(
        "INSERT INTO vault_cutover_state (
            id, outbound_health_writes, cutover_version, blocked_outbox_ops,
            preserved_mirror_components, preserved_sync_targets, first_enforced_at, last_verified_at
         ) VALUES (1, 'disabled', ?1, ?2, ?3, ?4, ?5, ?5)
         ON CONFLICT(id) DO UPDATE SET
            outbound_health_writes = 'disabled',
            cutover_version = excluded.cutover_version,
            blocked_outbox_ops = excluded.blocked_outbox_ops,
            preserved_mirror_components = excluded.preserved_mirror_components,
            preserved_sync_targets = excluded.preserved_sync_targets,
            last_verified_at = excluded.last_verified_at",
        params![
            READONLY_CUTOVER_VERSION,
            blocked_legacy_outbox_ops,
            preserved_mirror_components,
            preserved_sync_targets,
            now
        ],
    )?;

    tx.commit()?;

    Ok(CutoverReport {
        outbound_health_writes: "disabled".to_string(),
        cutover_version: READONLY_CUTOVER_VERSION.to_string(),
        executed_at: now,
        newly_blocked_outbox_ops: newly_blocked,
        blocked_legacy_outbox_ops: blocked_legacy_outbox_ops as usize,
        preserved_mirror_components: preserved_mirror_components as usize,
        preserved_sync_targets: preserved_sync_targets as usize,
        already_enforced,
    })
}

/// Reads current read-only cutover diagnostics without mutating the database.
pub fn read_cutover_status(db: &Database) -> Result<CutoverStatus> {
    let blocked_legacy_outbox_ops: i64 = db.conn().query_row(
        "SELECT count(*) FROM sync_outbox WHERE acked_at = ?1",
        [BLOCKED_OUTBOX_ACK_MARKER],
        |r| r.get(0),
    )?;
    let preserved_mirror_components: i64 = db.conn().query_row(
        "SELECT count(*) FROM mirror_components",
        [],
        |r| r.get(0),
    )?;
    let preserved_sync_targets: i64 = db.conn().query_row(
        "SELECT count(*) FROM sync_targets",
        [],
        |r| r.get(0),
    )?;

    Ok(CutoverStatus {
        outbound_health_writes: "disabled".to_string(),
        outbox_pending: 0,
        blocked_legacy_outbox_ops: blocked_legacy_outbox_ops as usize,
        preserved_mirror_components: preserved_mirror_components as usize,
        preserved_sync_targets: preserved_sync_targets as usize,
    })
}

/// Resolves a previously mirrored on-device record ID (`mirror_components.destination_local_id`),
/// including `<recordId>:<idx>` multi-sample HR children, back to its original `sync_targets.canonical_id`.
///
/// Used during read-only ingestion so legacy mirrored workouts and samples re-read from Apple Health
/// or Health Connect collapse into their original records with zero duplicates.
pub fn lookup_mirrored_canonical_id(
    tx: &Transaction<'_>,
    ecosystem: Ecosystem,
    origin_record_id: &str,
) -> Result<Option<String>> {
    let parent_origin = origin_record_id
        .rsplit_once(':')
        .map(|(p, _)| p)
        .unwrap_or(origin_record_id);

    tx.query_row(
        "SELECT t.canonical_id
         FROM mirror_components c
         JOIN sync_targets t ON t.id = c.target_id
         WHERE t.target_ecosystem = ?1
           AND c.destination_local_id IS NOT NULL
           AND c.destination_local_id IN (?2, ?3)
         ORDER BY c.is_deleted ASC, c.applied_revision DESC
         LIMIT 1",
        params![ecosystem.as_str(), origin_record_id, parent_origin],
        |r| r.get(0),
    )
    .optional()
    .map_err(Into::into)
}
