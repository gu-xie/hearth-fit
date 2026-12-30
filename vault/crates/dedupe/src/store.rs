use crate::types::{DedupeError, DedupeStore, EngineStateSnapshot};
#[cfg(feature = "sqlite")]
use std::path::Path;

/// In-memory `DedupeStore` implementation for unit tests and deterministic simulation testing.
#[derive(Debug, Clone, Default)]
pub struct MemoryStore {
    snapshot: EngineStateSnapshot,
}

impl MemoryStore {
    pub fn new() -> Self {
        Self::default()
    }
}

impl DedupeStore for MemoryStore {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError> {
        Ok(self.snapshot.clone())
    }

    fn save_snapshot(&mut self, snapshot: &EngineStateSnapshot) -> Result<(), DedupeError> {
        self.snapshot = snapshot.clone();
        Ok(())
    }
}

/// SQLite-backed `DedupeStore` implementation for restart-safe persistence verification.
#[cfg(feature = "sqlite")]
pub struct SqliteStore {
    _conn: rusqlite::Connection,
}

#[cfg(feature = "sqlite")]
impl SqliteStore {
    pub fn open<P: AsRef<Path>>(_path: P) -> Result<Self, DedupeError> {
        todo!("implement SqliteStore::open with WAL, foreign keys, and schema initialization")
    }

    pub fn open_in_memory() -> Result<Self, DedupeError> {
        todo!("implement SqliteStore::open_in_memory with schema initialization")
    }
}

#[cfg(feature = "sqlite")]
impl DedupeStore for SqliteStore {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError> {
        todo!("implement SqliteStore::load_snapshot")
    }

    fn save_snapshot(&mut self, _snapshot: &EngineStateSnapshot) -> Result<(), DedupeError> {
        todo!("implement SqliteStore::save_snapshot")
    }
}
