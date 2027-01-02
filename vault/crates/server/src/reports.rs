//! One bounded queue per reader. Only the active query occupies a blocking
//! thread. Authentication and response encryption are never shared.
use crate::routes::json_err;
use axum::{
    body::Bytes,
    http::{header, StatusCode},
    response::{IntoResponse, Response},
};
use chrono::NaiveDate;
use pulsebridge_core::db::Database;
use serde::Serialize;
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
};
use tokio::sync::{broadcast, Semaphore};

#[derive(Clone, Debug, Eq, Hash, PartialEq)]
pub(crate) enum Report {
    Feed(NaiveDate, i32, u64),
    Trends(NaiveDate, NaiveDate, i32, u64),
    Sleep(NaiveDate, NaiveDate, i32, u64),
    Hrv(NaiveDate, NaiveDate, i32),
    Rhr(NaiveDate, NaiveDate, i32),
    Inventory,
    Overview(String),
    Triage,
    Comparisons,
    Comparison(String),
    Audit(String),
    Policy,
    Diagnostics,
    Conflicts(Option<String>, Option<String>, Option<String>),
}

#[derive(Clone)]
pub(crate) struct ReportError(pub StatusCode, pub &'static str, pub String);

impl IntoResponse for ReportError {
    fn into_response(self) -> Response {
        json_err(self.0, self.1, self.2)
    }
}

fn unavailable() -> ReportError {
    ReportError(
        StatusCode::INTERNAL_SERVER_ERROR,
        "report_failed",
        "Report unavailable".into(),
    )
}

type Output = Result<Bytes, ReportError>;

pub(crate) struct Reports {
    db: Arc<Mutex<Database>>,
    slot: Arc<Semaphore>,
    pending: Mutex<HashMap<Report, broadcast::Sender<Output>>>,
}

impl Reports {
    pub fn new(db: Arc<Mutex<Database>>) -> Arc<Self> {
        Arc::new(Self {
            db,
            slot: Arc::new(Semaphore::new(1)),
            pending: Mutex::default(),
        })
    }

    // Keep one consistent WAL snapshot across all SELECTs. Move the permit
    // into the blocking task so a disconnected caller can't free it early.
    pub async fn snapshot<T: Send + 'static>(
        &self,
        read: impl FnOnce(&Database) -> Result<T, ReportError> + Send + 'static,
    ) -> Result<T, ReportError> {
        let slot = self
            .slot
            .clone()
            .acquire_owned()
            .await
            .map_err(|_| unavailable())?;
        let db = self.db.clone();
        tokio::task::spawn_blocking(move || {
            let _slot = slot;
            let db = db.lock().map_err(|_| unavailable())?;
            let _snapshot = db
                .conn()
                .unchecked_transaction()
                .map_err(|_| unavailable())?;
            read(&db)
        })
        .await
        .map_err(|_| unavailable())?
    }

    pub async fn query<T: Serialize + 'static>(
        self: &Arc<Self>,
        key: Report,
        read: impl FnOnce(&Database) -> Result<T, ReportError> + Send + 'static,
    ) -> Output {
        let mut rx = {
            let mut pending = self.pending.lock().map_err(|_| unavailable())?;
            if let Some(tx) = pending.get(&key) {
                tx.subscribe()
            } else {
                if pending.len() >= 12 {
                    return Err(ReportError(
                        StatusCode::TOO_MANY_REQUESTS,
                        "report_busy",
                        "Retry report shortly".into(),
                    ));
                }
                let (tx, rx) = broadcast::channel(1);
                pending.insert(key.clone(), tx.clone());
                let reader = self.clone();
                // The leader may time out before its followers. Finish and
                // evict independently, including on query failure or panic.
                tokio::spawn(async move {
                    let result = reader
                        .snapshot(move |db| {
                            serde_json::to_vec(&read(db)?)
                                .map(Bytes::from)
                                .map_err(|_| unavailable())
                        })
                        .await;
                    reader.pending.lock().unwrap().remove(&key);
                    let _ = tx.send(result);
                });
                rx
            }
        };
        rx.recv().await.map_err(|_| unavailable())?
    }

    pub async fn dashboard<T: Serialize + 'static>(
        self: &Arc<Self>,
        key: Report,
        read: impl FnOnce(&Database) -> Result<T, ReportError> + Send + 'static,
    ) -> Response {
        match self.query(key, read).await {
            Ok(bytes) => ([(header::CONTENT_TYPE, "application/json")], bytes).into_response(),
            Err(error) => error.into_response(),
        }
    }
}

#[cfg(test)]
mod ingest_tests;
