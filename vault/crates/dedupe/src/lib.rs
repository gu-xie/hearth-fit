//! Multi-source workout de-duplication, fixed richness scoring, triage lifecycle,
//! watch-first passive interval reconciliation, and sleep overlap selection.

pub mod engine;
pub mod mapping;
pub mod matching;
pub mod passive;
pub mod richness;
pub mod sleep;
pub mod store;
pub mod types;

pub use engine::DedupeEngine;
pub use mapping::{
    effective_subtype, normalize_apple_health_subtype, normalize_health_connect_subtype,
    subtype_compatibility,
};
pub use matching::{compute_overlap, evaluate_pair, partition_auto_components};
pub use passive::{allocate_integer_largest_remainder, reconcile_passive_intervals};
pub use richness::{compare_member_priority, resolve_group_view, score_record};
pub use sleep::reconcile_sleep_sessions;
pub use store::MemoryStore;
#[cfg(feature = "sqlite")]
pub use store::SqliteStore;
pub use types::*;
