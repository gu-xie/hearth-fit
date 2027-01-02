//! Local, read-only evidence about synced preferences. Never infer the state
//! of a phone from its last push, a resolved conflict, or the vault winner.
use crate::db::{Database, MasterKey};
use anyhow::Result;
use hkdf::{
    hmac::{Hmac, Mac},
    Hkdf,
};
use serde::Serialize;
use serde_json::{json, Value};
use sha2::Sha256;
use std::path::Path;
use zeroize::Zeroizing;

struct Tags(Zeroizing<[u8; 32]>);

impl Tags {
    fn new(master: &MasterKey) -> Self {
        let mut key = Zeroizing::new([0; 32]);
        Hkdf::<Sha256>::new(None, master.as_bytes())
            .expand(b"hearth-fit/settings-diagnostic/v1", key.as_mut())
            .expect("fixed-length HKDF output");
        Self(key)
    }

    // Typed JSON tuples separate domains and frame variable-length inputs.
    // Do not include the writer in a value tag: two writers must be comparable.
    fn tag(&self, input: impl Serialize) -> Result<String> {
        let mut mac = Hmac::<Sha256>::new_from_slice(self.0.as_ref()).expect("32-byte HMAC key");
        mac.update(&Zeroizing::new(serde_json::to_vec(&input)?));
        Ok(hex::encode(mac.finalize().into_bytes()))
    }

    fn device(&self, id: &str) -> Result<Value> {
        // Only expose a short suffix for UUID-backed enrollment IDs. Legacy
        // IDs may be user text, so correlate those by their keyed tag alone.
        let suffix = id
            .len()
            .checked_sub(36)
            .and_then(|start| id.get(start..))
            .and_then(|tail| uuid::Uuid::parse_str(tail).ok())
            .map(|uuid| uuid.simple().to_string()[26..].to_owned());
        Ok(json!({"device_hash": self.tag(("device", id))?, "suffix": suffix}))
    }

    fn field(&self, id: &str) -> Result<Value> {
        // Only fixed schema labels are safe to display. Preference keys can
        // contain gym IDs, exercise names and free-form station names.
        let label = match id {
            "setting:selectedGymID"
            | "setting:setupGymID"
            | "setting:temporaryGymReturnID"
            | "setting:defaultSplit"
            | "setting:minutes"
            | "setting:goal"
            | "setting:trainingDaysPerWeek"
            | "setting:variability"
            | "setting:startWithSuggestions"
            | "setting:restAlertsEnabled"
            | "setting:anchorHeavyBarbellFirst"
            | "setting:distanceUnit"
            | "strength_profile:default"
            | "health_settings:ios"
            | "health_settings:android"
            | "coach_priority:default" => Some(id),
            _ => None,
        };
        Ok(json!({"field_hash": self.tag(("field", id))?, "label": label}))
    }

    fn value(&self, id: &str, raw: &str) -> Result<String> {
        self.tag(("value", id, parse_value(raw)?))
    }

    // Profiles are replicated as a single preference. Fingerprint each
    // member too, without assigning it a fictitious independent revision.
    fn members(&self, id: &str, value: &Value) -> Result<Vec<Value>> {
        let mut members = Vec::new();
        if let Some(object) = value.as_object() {
            for (name, member) in object {
                let label = match name.as_str() {
                    "age"
                    | "experience"
                    | "sex"
                    | "references"
                    | "preferredName"
                    | "distanceUnit"
                    | "importWorkouts"
                    | "useForRecovery"
                    | "includeMetrics"
                    | "remindToTrack"
                    | "reviewStoreID"
                    | "maxHeartRateBpm"
                    | "ageYears"
                    | "cardioBackfillVersion" => Some(name),
                    _ => None,
                };
                members.push(json!({
                    "label": label,
                    "field_hash": self.tag(("member", id, name))?,
                    "value_hash": self.tag(("member-value", id, name, member))?,
                }));
            }
        }
        Ok(members)
    }
}

fn parse_value(raw: &str) -> Result<Value> {
    let mut value: Value = serde_json::from_str(raw)?;
    value.sort_all_objects();
    Ok(value)
}

// Never echo a malformed timestamp from the database.
fn millis(raw: &str) -> Option<i64> {
    chrono::DateTime::parse_from_rfc3339(raw)
        .ok()
        .map(|t| t.timestamp_millis())
}

/// Only the existing encrypted database is opened. No startup, migrations,
/// preference cleanup, or export of underlying rows.
pub fn read(path: &Path, master: &MasterKey) -> Result<Value> {
    let db = Database::open_file_readonly(path, master)?;
    let snapshot = db.conn().unchecked_transaction()?;
    let tags = Tags::new(master);
    Ok(json!({
        "format": "settings-diagnostic-v1",
        "paired_phones": paired_phones(&snapshot, &tags)?,
        "device_snapshots": "unavailable",
        "vault_fields": vault_fields(&snapshot, &tags)?,
        "conflict_history": conflict_history(&snapshot, &tags)?,
    }))
}

fn paired_phones(snapshot: &rusqlite::Transaction<'_>, tags: &Tags) -> Result<Vec<Value>> {
    let mut phones = Vec::new();
    let mut devices = snapshot.prepare(
        "SELECT id FROM devices WHERE device_tier='phone' AND revoked_at IS NULL ORDER BY id",
    )?;
    let mut rows = devices.query([])?;
    while let Some(row) = rows.next()? {
        phones.push(tags.device(&row.get::<_, String>(0)?)?);
    }

    Ok(phones)
}

fn vault_fields(snapshot: &rusqlite::Transaction<'_>, tags: &Tags) -> Result<Vec<Value>> {
    // A lost edit can republish the winner at a newer revision. Keep the
    // original edit clock separate from both commit time and sync revision.
    let mut fields = Vec::new();
    let mut stmt = snapshot.prepare(
        "WITH settings(id, value_json, writer, revision, modified) AS (
            SELECT scope || ':' || pref_key, value_json, source_device_id, revision, updated_at
              FROM training_preferences
            UNION ALL
            SELECT entity_id, NULL, deleted_by_device_id, deleted_revision, deleted_at
              FROM training_tombstones WHERE entity_type='preference'
         )
         SELECT s.id, s.value_json, s.writer, s.revision, s.modified, e.edited_at
           FROM settings s LEFT JOIN training_field_edits e
             ON e.entity_type='preference' AND e.entity_id=s.id
            AND e.field_name='value' AND e.device_id=s.writer
          ORDER BY s.id",
    )?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let id: String = row.get(0)?;
        let raw: Option<String> = row.get(1)?;
        let value = raw.as_deref().map(parse_value).transpose()?;
        let value_hash = value
            .as_ref()
            .map(|v| tags.tag(("value", &id, v)))
            .transpose()?;
        fields.push(json!({
            "field": tags.field(&id)?,
            "value_hash": value_hash,
            "members": tags.members(&id, value.as_ref().unwrap_or(&Value::Null))?,
            "deleted": raw.is_none(),
            "last_writer": tags.device(&row.get::<_, String>(2)?)?,
            "revision": row.get::<_, i64>(3)?,
            "modified_at_ms": millis(&row.get::<_, String>(4)?),
            "normalized_edit_ms": row.get::<_, Option<i64>>(5)?,
        }));
    }

    Ok(fields)
}

fn conflict_history(snapshot: &rusqlite::Transaction<'_>, tags: &Tags) -> Result<Vec<Value>> {
    let mut conflicts = Vec::new();
    let mut stmt = snapshot.prepare(
        "SELECT entity_id, accepted_by_device_id, accepted_revision, accepted_value_json,
                incoming_by_device_id, base_revision, incoming_value_json,
                status, resolved_revision, resolved_value_json, created_at
           FROM sync_conflicts WHERE entity_type='preference' AND field_name='value'
          ORDER BY entity_id, created_at, conflict_id",
    )?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let id: String = row.get(0)?;
        let accepted = tags.value(&id, &row.get::<_, String>(3)?)?;
        let incoming = tags.value(&id, &row.get::<_, String>(6)?)?;
        let resolved = row
            .get::<_, Option<String>>(9)?
            .as_deref()
            .map(|s| tags.value(&id, s))
            .transpose()?;
        let (choice, expected) = match row.get::<_, String>(7)?.as_str() {
            "resolved_keep_accepted" => ("accepted", Some(&accepted)),
            "resolved_apply_incoming" => ("incoming", Some(&incoming)),
            "resolved_custom" => ("custom", None),
            "open" => ("open", None),
            _ => ("unknown", None),
        };
        conflicts.push(json!({
            "field": tags.field(&id)?,
            "recorded_at_ms": millis(&row.get::<_, String>(10)?),
            "accepted": {
                "writer": tags.device(&row.get::<_, String>(1)?)?,
                "revision": row.get::<_, i64>(2)?,
                "value_hash": accepted,
            },
            "incoming": {
                "writer": tags.device(&row.get::<_, String>(4)?)?,
                "base_revision": row.get::<_, i64>(5)?,
                "value_hash": incoming,
            },
            "choice": choice,
            "resolved_revision": row.get::<_, Option<i64>>(8)?,
            "resolved_hash": resolved,
            "resolution_matches_choice": expected.zip(resolved.as_ref()).map(|(a,b)| a == b),
            // The losing normalized timestamp is not retained.
            "latest_edit_verified": null,
        }));
    }
    Ok(conflicts)
}
