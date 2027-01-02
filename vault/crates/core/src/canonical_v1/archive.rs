//! Only superseded JSON is eligible for compression. SQLite storage classes
//! distinguish legacy/plain TEXT, zlib BLOBs and SQL NULL tombstones. Live
//! JSON stays directly indexable. No partial result on codec failure.
use miniz_oxide::{deflate::compress_to_vec_zlib, inflate::decompress_to_vec_zlib};
use rusqlite::{
    functions::FunctionFlags,
    types::{Value, ValueRef},
    Connection, Error, Result,
};

pub(crate) fn register(conn: &Connection) -> Result<()> {
    let flags = FunctionFlags::SQLITE_UTF8 | FunctionFlags::SQLITE_DETERMINISTIC;
    conn.create_scalar_function("vault_pack", 1, flags, |ctx| {
        if let ValueRef::Text(text) = ctx.get_raw(0) {
            let compressed = compress_to_vec_zlib(text, 6);
            if compressed.len() < text.len() {
                return Ok(Value::Blob(compressed));
            }
        }
        ctx.get::<Value>(0)
    })?;
    conn.create_scalar_function(
        "vault_unpack",
        1,
        flags | FunctionFlags::SQLITE_DIRECTONLY,
        |ctx| {
            if let ValueRef::Blob(blob) = ctx.get_raw(0) {
                let bytes = decompress_to_vec_zlib(blob)
                    .map_err(|_| Error::UserFunctionError("invalid vault archive".into()))?;
                return String::from_utf8(bytes)
                    .map(Value::Text)
                    .map_err(|_| Error::UserFunctionError("invalid vault text".into()));
            }
            ctx.get::<Value>(0)
        },
    )
}

pub(crate) fn installed(conn: &Connection) -> Result<bool> {
    conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='sample_key_sequence')",
        [],
        |row| row.get(0),
    )
}
