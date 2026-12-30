//! Wire protocol frames shared 1:1 with `cloud/src/vaultRelay.ts`.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct TunnelHttpRequestFrame {
    #[serde(rename = "type")]
    pub kind: String,
    pub request_id: String,
    pub method: String,
    pub path: String,
    pub query: String,
    pub headers: BTreeMap<String, String>,
    pub body_base64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct TunnelHttpResponseFrame {
    #[serde(rename = "type")]
    pub kind: String,
    pub request_id: String,
    pub status: u16,
    pub headers: BTreeMap<String, String>,
    pub body_base64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TunnelSseEventFrame {
    #[serde(rename = "type")]
    pub kind: String,
    pub event: String,
    pub data: serde_json::Value,
    pub timestamp: String,
}
