# Phone health batch protocol

Both iOS and Android can keep their existing authenticated v2 transport. Only POST to `/api/v1/sync/canonical/health` or `/api/v1/sync/push` accepts this optional inner framing. Preserve the method, path, device identity, canonical JSON schema and receipt checks. The Worker and Durable Object see an ordinary v2 envelope. Do not use HTTP Content-Encoding.

1. Serialize the existing JSON page. Keep the original bytes for fallback. Up to 8 MiB of UTF-8 is allowed before compression.
2. For a payload at least 4 KiB, try raw RFC 1951 DEFLATE. Prefix the compressed bytes with ASCII HFZ1 and a four-byte unsigned big-endian length of the original JSON. Use plain JSON if the result would grow.
3. Seal the complete payload once. Keep the encoded envelope at or below 2 MiB (the Axum body limit). This leaves room for the second base64 expansion under the 24 MiB tunnel frame and 16 MiB relay limit. Halve the page on oversize or 413. Single oversize records fail without a checkpoint.
4. A legacy 400 on a framed upload allows one retry with the same JSON sealed afresh. Never downgrade auth or treat an HTTP status alone as a receipt. Verify the authenticated batch ID for workouts or the full accounting of accepted, stale and tombstoned health rows. Persist the page token only after all splits succeed. Replay stable origins after a lost response.
5. Keep at most four independent cursor streams in flight while active, one in background. Keep dependent changes for a single cursor ordered. The relay allows twelve pending requests per credential with a 22 s timeout. The iPhone requests up to 4,000 raw samples or 2,000 other records, retaining the separate foreground route flow. Apply the same byte limits even when the offline queue supplies a page. For HTTP 503 retry the same batch identity with a fresh seal after 250, 500 and 1,000 ms. Cancellation, exhausted retries and disconnects leave the durable cursor in place.

## Android Health Connect adoption

Use Deflater with nowrap=true and finish the stream before encrypting. Implement byte-aware page splitting, checkpoint each Health Connect changes token or date window only after its receipt, and schedule the same single-lane drain through WorkManager. Preserve the current permissions and exclusion of routes. A compatibility vector for 500 ASCII A bytes is in the Rust codec test. Current Android JSON uploads remain supported.

### Bulk index lifecycle

For initial heart-rate pages, prefix each unique batch ID with `bulk-v1/`. On a first large page (1,000 rows or more) a vault with at most 250,000 existing points can maintain the same unique identity in timestamp-first order within each ecosystem. Normal time indexes and conflict checks remain active. For larger existing stores, the vault avoids a disruptive initial swap. The file-backed SQLCipher page cache can grow to 128 MiB.

After all pages, send an empty health request with batch ID `finish-bulk-v1`. The encrypted response may include `index_pending: true`. Retry the finish request after three seconds while pending. The vault atomically restores the origin-first index on a maintenance writer. Retain the checkpoint and retry after an interruption or 503. A legacy page or deletion can also trigger restoration. Android can keep the existing JSON protocol until it supports these optional markers.

### Mac admission and timing

The canonical health endpoint shares four in-flight slots across LAN and relay. Authenticated decryption, inflation and parsing can overlap. Queueing and decoding share a two-second admission budget. A single writer yields for 25 ms before each batch, then checks pause, device identity, key and revocation under the database lock. Losing the HTTP client cannot release a running writer. On 503, retain the unacknowledged page and retry with backoff.

From `vault/`, run `HEARTH_INGEST_COMPARE=1 cargo test --release --locked -p pulsebridge-server --test canonical_feed_tests encrypted_ingest_page_comparison -- --nocapture`. Each case prepares the same 16,000 synthetic records before timing, sends framed v2 requests through the router, authenticates receipts and checks the final row count. This isolates in-memory handler throughput, including admission. Use the separate file-backed benchmark for disk and index costs.
