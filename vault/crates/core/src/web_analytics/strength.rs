//! Strength comes from the completed training log. Canonical attached_sets
//! lose warmups, completion order and logged times, so use canonical membership
//! only, then project the current non-deleted rows from the same DB snapshot.
#[path = "catalog.rs"]
mod catalog;

use super::effort::Set;
use crate::db::Database;
use anyhow::{Context, Result};
use chrono::DateTime;
use hearth_dedupe::{CanonicalWorkout, Ecosystem};
use rusqlite::OptionalExtension;
use serde_json::{json, Value};
use std::collections::BTreeMap;

const KG_PER_LB: f64 = 0.453_592_37;

#[derive(Default)]
pub(super) struct Session {
    pub split: Option<&'static str>,
    pub working_sets: usize,
    pub volume: f64,
    pub sets: Vec<Value>,
    pub exercises: Vec<Value>,
    pub muscles: Vec<Value>,
    // Includes reps in reserve for local auto-rating. Never serialize Session.
    pub rating_sets: Vec<Set>,
}

fn split_name(raw: &str) -> Option<&'static str> {
    [
        "Push",
        "Pull",
        "Legs",
        "Upper body",
        "Lower body",
        "Full body",
        "Fresh muscles",
        "Light day",
        "Core",
    ]
    .into_iter()
    .find(|split| split.eq_ignore_ascii_case(raw.trim()))
}

#[derive(Clone, Copy, Eq, PartialEq, Ord, PartialOrd)]
struct Exercise {
    title: &'static str,
    muscle: &'static str,
    per_hand: bool,
}

impl Exercise {
    // Never pass through an unchecked exercise label or plan title.
    fn lookup(raw: &str) -> Self {
        let (_, title, muscle, per_hand) = catalog::CATALOG
            .iter()
            .copied()
            .find(|(id, title, ..)| raw.eq_ignore_ascii_case(id) || raw.eq_ignore_ascii_case(title))
            .unwrap_or(("", "Other", "Other", false));
        Self {
            title,
            muscle,
            per_hand,
        }
    }

    fn group(self) -> &'static str {
        match self.muscle {
            "Chest" | "Shoulders" | "Triceps" => "Push",
            "Back" | "Biceps" => "Pull",
            "Quads" | "Glutes" | "Hamstrings" | "Calves" => "Legs",
            "Core" => "Core",
            _ => "Other",
        }
    }
}

fn estimated_one_rm(load: f64, reps: i64) -> f64 {
    if !load.is_finite() || load <= 0.0 || reps < 1 {
        return 0.0;
    }
    if reps == 1 {
        return load;
    }
    let estimate = load * (1.0 + reps.min(30) as f64 / 30.0);
    if estimate.is_finite() {
        estimate
    } else {
        0.0
    }
}

#[derive(Default)]
struct Best {
    e1rm: f64,
    load: f64,
    bodyweight_reps: i64,
}

impl Best {
    // SessionRecap measures its tolerance in pounds. The first positive
    // observation establishes a baseline. A new e1RM supersedes a load PR,
    // and only a bodyweight-only performance can earn a rep PR.
    fn record(&mut self, current: &Best) -> Option<&'static str> {
        let epsilon = KG_PER_LB * 1e-6;
        let pr = if current.load > 0.0 && self.load > 0.0 {
            if current.e1rm > self.e1rm + epsilon {
                Some("e1rm")
            } else if current.load > self.load + epsilon {
                Some("load")
            } else {
                None
            }
        } else if current.load == 0.0
            && self.bodyweight_reps > 0
            && current.bodyweight_reps > self.bodyweight_reps
        {
            Some("reps")
        } else {
            None
        };
        self.e1rm = self.e1rm.max(current.e1rm);
        self.load = self.load.max(current.load);
        self.bodyweight_reps = self.bodyweight_reps.max(current.bodyweight_reps);
        pr
    }
}

#[derive(Default)]
struct Lift {
    working_sets: usize,
    volume: f64,
    max_reps: i64,
    best: Best,
}

impl Lift {
    fn add(&mut self, exercise: Exercise, set: &Set) {
        if set.warmup {
            return;
        }
        self.working_sets += 1;
        if set.reps < 1 {
            return;
        }
        let volume = set.load * set.reps as f64 * if exercise.per_hand { 2.0 } else { 1.0 };
        if volume.is_finite() {
            self.volume += volume;
        }
        self.max_reps = self.max_reps.max(set.reps);
        if set.load == 0.0 {
            self.best.bodyweight_reps = self.best.bodyweight_reps.max(set.reps);
        }
        self.best.load = self.best.load.max(set.load);
        self.best.e1rm = self.best.e1rm.max(estimated_one_rm(set.load, set.reps));
    }
}

#[derive(Default)]
struct Recap {
    session: Session,
    order: Vec<Exercise>,
    lifts: BTreeMap<Exercise, Lift>,
}

impl Recap {
    fn add(&mut self, exercise: Exercise, set: Set, logged: Option<i64>) {
        if !self.order.contains(&exercise) {
            self.order.push(exercise);
        }
        self.lifts.entry(exercise).or_default().add(exercise, &set);
        let order = self.session.sets.len();
        self.session.sets.push(json!({
            "exercise": exercise.title, "order": order, "reps": set.reps, "load": set.load,
            "warmup": set.warmup, "logged": logged, "per_hand": exercise.per_hand,
            "muscle": exercise.muscle, "group": exercise.group(),
        }));
        self.session.rating_sets.push(set);
    }

    fn finish(mut self, history: &mut BTreeMap<Exercise, Best>) -> Session {
        let mut muscles = BTreeMap::new();
        for exercise in self.order {
            // Preserve plan order, ignoring unperformed and repeated lifts.
            let Some(lift) = self.lifts.remove(&exercise) else {
                continue;
            };
            let pr = if exercise.title == "Other" {
                // Unmapped exercises might be unrelated movements.
                None
            } else {
                history.entry(exercise).or_default().record(&lift.best)
            };
            self.session.exercises.push(json!({
                "exercise": exercise.title, "muscle": exercise.muscle, "group": exercise.group(),
                "per_hand": exercise.per_hand, "working_sets": lift.working_sets, "volume": lift.volume,
                "e1rm": lift.best.e1rm, "top_load": lift.best.load, "max_reps": lift.max_reps, "pr": pr,
            }));
            if lift.working_sets > 0 {
                self.session.working_sets += lift.working_sets;
                self.session.volume += lift.volume;
                let totals = muscles
                    .entry((exercise.muscle, exercise.group()))
                    .or_insert((0, 0.0));
                totals.0 += lift.working_sets;
                totals.1 += lift.volume;
            }
        }
        for ((muscle, group), (sets, volume)) in muscles {
            self.session.muscles.push(json!({
                "muscle": muscle, "group": group, "working_sets": sets, "volume": volume,
            }));
        }
        self.session
    }
}

/// Project only the sets attached to the shared workout. Keep raw set IDs,
/// labels outside the catalog and free-form titles inside the vault.
#[derive(Default)]
pub(super) struct History(BTreeMap<Exercise, Best>);

impl History {
    pub(super) fn session(
        &mut self,
        db: &Database,
        sets: &[Value],
        split: Option<&str>,
    ) -> Result<Session> {
        let mut recap = Recap::default();
        recap.session.split = split.and_then(split_name);
        // Membership, reps and mass are canonical. Join only the web detail
        // fields omitted by v1, by set ID in this same read transaction.
        let mut detail = db.conn().prepare_cached(
            "SELECT completed_index,is_warmup,logged_at FROM training_sets WHERE id=?1 AND is_deleted=0"
        )?;
        let mut ordered = Vec::with_capacity(sets.len());
        for row in sets {
            let id = row["id"].as_str().context("missing canonical set id")?;
            let metadata = detail
                .query_row([id], |r| {
                    Ok((
                        r.get::<_, i64>(0)?,
                        r.get::<_, bool>(1)?,
                        r.get::<_, Option<String>>(2)?,
                    ))
                })
                .optional()?;
            let (index, warmup, logged) = metadata.unwrap_or((i64::MAX, false, None));
            let logged = logged
                .and_then(|s| DateTime::parse_from_rfc3339(&s).ok())
                .map(|t| t.timestamp_millis());
            // V1 also accepts generic exercise names outside the phone
            // catalog. Keep a closed display vocabulary on the relay.
            let exercise = match row["exercise"]
                .as_str()
                .context("missing canonical exercise")?
            {
                "Row" => Exercise {
                    title: "Row",
                    muscle: "Back",
                    per_hand: false,
                },
                name => Exercise::lookup(name),
            };
            let set = Set {
                reps: row["reps"].as_i64().context("missing canonical reps")?,
                load: row["weight_g"].as_i64().unwrap_or(0) as f64 / 1000.,
                warmup,
                rir: None,
            };
            ordered.push((index, exercise, set, logged));
        }
        ordered.sort_by_key(|(index, ..)| *index);
        for (_, exercise, set, logged) in ordered {
            recap.add(exercise, set, logged);
        }
        Ok(recap.finish(&mut self.0))
    }
}

/// Compute PRs against all earlier completed sessions before any range paging.
pub(super) fn project(
    db: &Database,
    workouts: &[CanonicalWorkout],
) -> Result<BTreeMap<String, Session>> {
    let mut plans = db.conn().prepare(
        "SELECT split, plan_json FROM training_workouts
         WHERE id = ?1 AND status = 'completed' AND is_deleted = 0 AND finished_at IS NOT NULL",
    )?;
    let mut sets = db.conn().prepare(
        "SELECT exercise, load, reps, is_warmup, logged_at, reps_in_reserve
         FROM training_sets WHERE workout_id = ?1 AND is_deleted = 0
         ORDER BY completed_index, id",
    )?;
    let mut ordered: Vec<_> = workouts.iter().collect();
    ordered.sort_by_key(|w| w.start_ms);
    let mut sessions = BTreeMap::new();
    let mut history = BTreeMap::new();
    for w in ordered {
        let mut recap = None;
        for source in w
            .source_keys
            .iter()
            .filter(|k| k.ecosystem == Ecosystem::HearthFit)
        {
            let id = &source.origin_record_id;
            let Some((split, raw_plan)) = plans
                .query_row([id], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
                })
                .optional()?
            else {
                continue;
            };
            let recap = recap.get_or_insert_with(Recap::default);
            recap.session.split = recap.session.split.or_else(|| split_name(&split));
            let plan: Value = serde_json::from_str(&raw_plan).unwrap_or_default();
            let unit = plan["gym"]["unit"].as_str().unwrap_or("lb");
            let factor = if unit.eq_ignore_ascii_case("lb") {
                KG_PER_LB
            } else {
                1.0
            };
            if let Some(lifts) = plan["lifts"].as_array() {
                for name in lifts.iter().filter_map(|lift| lift["exercise"].as_str()) {
                    recap.order.push(Exercise::lookup(name));
                }
            }
            let mut rows = sets.query([id])?;
            while let Some(row) = rows.next()? {
                let exercise = Exercise::lookup(&row.get::<_, String>(0)?);
                let load = row.get::<_, f64>(1)? * factor;
                let set = Set {
                    load: if load.is_finite() { load.max(0.0) } else { 0.0 },
                    reps: row.get::<_, i64>(2)?.max(0),
                    warmup: row.get(3)?,
                    rir: row.get(5)?,
                };
                let logged = DateTime::parse_from_rfc3339(&row.get::<_, String>(4)?)
                    .ok()
                    .map(|t| t.timestamp_millis());
                recap.add(exercise, set, logged);
            }
        }
        if let Some(recap) = recap {
            sessions.insert(w.id.0.clone(), recap.finish(&mut history));
        }
    }
    Ok(sessions)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::MasterKey;
    use crate::dedupe_bridge::{load_dedupe_engine, sync_vault_to_dedupe_engine};
    use rusqlite::params;

    #[test]
    fn phone_catalog_has_one_mapping_per_lift() {
        let mut titles = std::collections::BTreeSet::new();
        for &(raw, title, muscle, per_hand) in catalog::CATALOG {
            let mapped = Exercise::lookup(raw);
            assert_eq!(mapped.title, title);
            assert_eq!(mapped.muscle, muscle);
            assert_eq!(mapped.per_hand, per_hand);
            assert_ne!(mapped.group(), "Other");
            assert!(titles.insert(title));
        }
        assert_eq!(titles.len(), 100);
        assert_eq!(catalog::CATALOG.iter().filter(|v| v.3).count(), 24);
        assert!(!Exercise::lookup("singleArmRow").per_hand);
        assert_eq!(Exercise::lookup("chinUp").muscle, "Biceps");
    }

    #[test]
    fn epley_matches_single_rep_and_clamps_after_thirty() {
        for (reps, expected) in [(0, 0.0), (1, 30.0), (5, 35.0), (12, 42.0), (35, 60.0)] {
            assert!((estimated_one_rm(30.0, reps) - expected).abs() < 1e-9);
        }
        assert_eq!(estimated_one_rm(-10.0, 10), 0.0);
        assert_eq!(estimated_one_rm(f64::INFINITY, 10), 0.0);
    }

    #[test]
    fn training_log_preserves_warmups_and_orders_but_only_working_sets_drive_records() -> Result<()>
    {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x54; 32]))?;
        for (day, split, unit, load, reps, pushups) in [
            (1, "Push", "kg", 10.0, 12, 5),
            (2, "private split", "lb", 24.0, 1, 8),
            (3, "Full body", "lb", 25.0, 12, 8),
        ] {
            let start = format!("2026-01-{day:02}T08:00:00Z");
            let finish = format!("2026-01-{day:02}T09:00:00Z");
            let id = format!("private workout {day}");
            let plan = json!({
                "gym": {"unit": unit, "name": "private gym"},
                "lifts": [{"exercise":"pushUp"}, {"exercise":"dumbbellBenchPress"}],
            });
            db.conn().execute(
                "INSERT INTO training_workouts (id,status,gym_id,split,minutes,plan_json,
                 started_at,finished_at,source_platform,source_device_id,origin_record_id,updated_at)
                 VALUES (?1,'completed','private gym',?2,60,?3,?4,?5,'ios','private phone',?1,?5)",
                params![id, split, plan.to_string(), start, finish],
            )?;
            // Out of insertion order. Warmup and tombstone would both blow away
            // every actual PR if included in the recap.
            for (i, name, weight, count) in [
                (2, "pushUp", 0.0, pushups),
                (1, "dumbbellBenchPress", load, reps),
                (0, "dumbbellBenchPress", 100.0, 20),
                (3, "private label", 500.0, 10),
            ] {
                db.conn().execute(
                    "INSERT INTO training_sets (id,workout_id,completed_index,exercise,load,reps,
                     is_warmup,reps_in_reserve,logged_at,source_platform,source_device_id,is_deleted,updated_at)
                     VALUES (?1,?2,?3,?4,?5,?6,?7,3,?8,'ios','private phone',?9,?8)",
                    params![format!("private set {day}-{i}"), id, i, name, weight, count, i==0, start, i==3],
                )?;
            }
        }
        sync_vault_to_dedupe_engine(&mut db)?;
        let mut workouts = load_dedupe_engine(&db)?.canonical_workouts().to_vec();
        assert_eq!(workouts.len(), 3);
        workouts.reverse();
        let sessions = project(&db, &workouts)?;
        let first = &sessions[&workouts[2].id.0];
        let second = &sessions[&workouts[1].id.0];
        let third = &sessions[&workouts[0].id.0];
        assert_eq!(first.split, Some("Push"));
        assert_eq!(second.split, None);
        assert_eq!(first.sets.len(), 3);
        assert_eq!(first.sets[0]["warmup"], true);
        assert_eq!(first.sets[1]["order"], 1);
        assert_eq!(first.sets[1]["logged"], workouts[2].start_ms);
        assert_eq!(first.sets[1]["per_hand"], true);
        assert_eq!(first.rating_sets[1].rir, Some(3));
        assert_eq!(first.working_sets, 2);
        assert_eq!(first.volume, 240.0);
        assert_eq!(
            first.muscles,
            vec![json!({"muscle":"Chest","group":"Push","working_sets":2,"volume":240.0})]
        );
        assert_eq!(first.exercises[0]["exercise"], "Push-up");
        assert_eq!(first.exercises[1]["e1rm"], 14.0);
        assert_eq!(first.exercises[1]["pr"], Value::Null);
        assert_eq!(second.sets[1]["load"], 24.0 * KG_PER_LB);
        assert_eq!(second.exercises[0]["pr"], "reps");
        assert_eq!(second.exercises[1]["pr"], "load");
        assert_eq!(third.exercises[0]["pr"], Value::Null);
        assert_eq!(third.exercises[1]["pr"], "e1rm");

        // Even a late edit that hasn't made it into attached_sets is read
        // directly from the log. Never forward raw exercise or timestamp text.
        db.conn().execute(
            "UPDATE training_sets SET exercise='private text', logged_at='private note'
             WHERE id='private set 1-1'",
            [],
        )?;
        let updated = project(&db, &workouts)?;
        let edited = &updated[&workouts[2].id.0];
        assert_eq!(edited.sets[1]["exercise"], "Other");
        assert_eq!(edited.sets[1]["logged"], Value::Null);
        let wire = json!([edited.sets, edited.exercises, edited.muscles]).to_string();
        for forbidden in [
            "private",
            "rir",
            "reps_in_reserve",
            "device_id",
            "workout_id",
        ] {
            assert!(!wire.contains(forbidden));
        }
        Ok(())
    }
}
