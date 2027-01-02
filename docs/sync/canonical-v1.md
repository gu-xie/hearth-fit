# Canonical dataset v1

Vault 0.2.7 · #241 · #242. Normative for vault, paired iOS and Android replicas,
web and QA. [Synthetic vectors](fixtures/canonical-v1/) include every key and
null. Run `python3 docs/sync/check_canonical.py` to replay both transfers,
including a repeated page. No device queries or clock access are needed.

## Transfer

Use GET `/api/v1/sync/canonical/v1/snapshot` and GET
`/api/v1/sync/canonical/v1/changes` under the existing paired-device read
authentication and vault-authenticated v2 E2EE response rules. The fixtures
show decrypted JSON. No owner token, plaintext device feed or write-back.
Web uses the same logical projection behind its own authorized boundary.

* Start a full snapshot without a cursor. To continue either transfer, send
  `?cursor=<percent-encoded next_cursor>` on the same endpoint. Start changes
  with the last terminal `changes_cursor` as `cursor`. No other required parameters.
  Treat cursors as opaque. Bind integrity, vault, pairing generation, version,
  operation, lower bound, pinned upper revision and exclusive last key. Never log
  cursors. Reject malformed or wrong-scope cursors, including revoked pairings.
  On 410 (history no longer available), stage a fresh snapshot.
* Clients may request `encoding=zlib` on either endpoint. Each page is
  compressed independently before v2 sealing, only when smaller. Without
  negotiation the body remains JSON. Authenticate first. An opted-in reader
  accepts a single zlib stream (first byte `0x78`) or ordinary JSON. Reject
  truncated streams and trailing bytes. Decode before validating JSON,
  applying a receipt, or calculating a semantic digest.
* Every page has `version:1`, `revision` (inclusive frozen high water),
  `reporting_time_zone` (IANA name at that revision), `records`, `next_cursor`
  and `changes_cursor`. Exactly one cursor is non-null. Empty terminal pages
  are valid. A snapshot enumerates live rows by (kind,id), strictly ascending
  UTF-8 bytes. Changes enumerate all events after the committed revision through
  the high water by (revision,kind,id). No OFFSET. Concurrent commits belong
  to the next pull. Empty changes may advance the revision.
* Each row is `{kind,id,revision,data,replaced_by}`. Revision is the last
  mutation of this key. A null data value deletes the key. Only a merged-away
  workout can have non-null replaced_by, the surviving workout id. Move local
  references and follow subsequent replacements in revision order. A split
  upserts every live identity and deletes any retired identity. Never locally
  infer a merge from titles, clocks or source overlap.
* Stage the entire transfer against an empty map (snapshot) or the prior map
  (changes). Apply by (kind,id), retain deletion revisions while staging, ignore
  older events and accept identical replays. Reject same-key same-revision
  disagreements, unsupported versions, inconsistent headers or incomplete chains.
  Atomically publish the map, zone, revision and changes cursor only after the
  terminal page. Discard staged work on failure. Offline local additions remain
  a distinct pending overlay until acknowledged and matched by source identity.
  Exclude pending data from parity checks. Erase pairing state on unpair.

### Storage boundary for the replication lane

The core model owns schema and materialization. On the writer before starting a
new transfer call `pulsebridge_core::canonical_v1::refresh(db: &mut Database,
now_ms: i64) -> anyhow::Result<i64>` to advance clock-dependent state. Read
`canonical_v1_meta(id=1,revision,reporting_time_zone)` atomically and pin that
pair in the cursor. Core owns `canonical_v1_records(kind TEXT,id TEXT,revision
INTEGER,reporting_date TEXT,data_json TEXT,replaced_by TEXT,valid_to INTEGER)`.
SQL NULL data_json is a tombstone. Otherwise data_json is the compact UTF-8
JSON object for data. valid_to is exclusive, NULL means current. At revision R
select revision <= R AND (valid_to IS NULL OR valid_to > R) AND data_json
IS NOT NULL. For changes use the revision range alone, including retired versions.
Indexes support both keys and current reporting_date scans. Replication owns
HTTP, cursor sealing, paging and envelope encoding. This revision sequence is
independent of legacy triage revisions. No endpoint should rebuild analytics.

## Semantics

All keys shown in the vectors are required. Use integer UTC Unix milliseconds
and half-open intervals. All dates are Gregorian YYYY-MM-DD. Convert each
instant using the vault's shared global `reporting_time_zone` preference (vault
system IANA zone captured on migration, UTC if unavailable). A change rebuilds
history. Use the zone's rules at each instant, including both occurrences of a
repeated hour. Civil days run between consecutive local dates, even on 23/25
hour days. Never apply the phone's current offset to history. Quantize once in
the vault to nearest integer, halves away from zero. Missing scalars are null,
empty collections are [], measured zero stays zero.

Keep raw records by family, ecosystem and native identity, with device,
source revision, deletion classification and tombstone history. Preserve
distinct sources and raw edits even when their display rows collapse. An
import is never an authoritative deletion of another source. Only accept
source-authorized mutations under existing revision, conflict and tombstone
guards. Latest-edit-wins is confined to settings. Effective preferences, policy,
triage, edits, source changes, day rollover and newly eligible sleep advance
the dataset revision. Publish derived rows and their events in the same
transaction. Invalidate old and new dates and their dependent 28 subsequent
calendar days, including the seven-day history. Recompute policy-dependent
winners when priority changes.

* **workout** — opaque stable dedupe id. Date is local start. Preserve the
  engine's canonical identity hints, manual primary, explicit keep-separate
  pairs and unresolved groups. Retain every contributor in sources (ecosystem,
  origin_record_id, device_id, revision). Ecosystems are apple_health,
  health_connect and hearth_fit. A training source identifies its session.
  Keep attached sets (id, exercise, reps, weight_g) and review_ids. Subtype
  uses hearth-dedupe snake case. active_ms excludes known pauses. Use in-window
  HR from every eligible raw or contributing stream regardless of primary
  device. Keep one valid reading (30–260 bpm) per timestamp, breaking ties by
  source key. Report sample count, mean, peak and contributing ecosystems.
  Fall back to valid workout aggregates when samples are absent. Rate effort
  1–10 using the vault analytics review, sets, HR, then MET rules. Use this
  same effort in strain. Never add duplicate workout durations or energies.
* **day** — id equals date. Materialize dates with observations. Missing dates
  represent no observations. For steps, distance and active energy, split at
  local date boundaries and UTC hour boundaries. Allocate interval totals by
  elapsed time (integer largest remainder, earliest tie). Within each bucket
  choose one device per metric by greatest union of valid covered milliseconds,
  then greatest valid total, active primary watch, then ascending ecosystem and
  device id. Reject deleted, negative, nonfinite and empty intervals. Resolve
  overlaps on a device by the finer interval then native id. Sum only winning
  buckets. distance_mm is millimetres and active_energy_mkcal is thousandths
  of a kcal. No addition of daily previews to intervals.
* Select completed main sleep by local wake date. Exclude in-bed-only records,
  invalid intervals and naps (require at least 3 h asleep and local wake
  03:00 through 13:00 inclusive). Use sleep.rs strict-overlap clusters, preferring
  stages, longer effective sleep, wearable, active primary, earlier start and
  stable key. Among disjoint qualifying winners take longest asleep, then staged,
  earliest start and source key. Include actual stage intervals. HRV is in
  thousandths of a millisecond, RHR in thousandths of a bpm. Preserve the
  health_summary recovery formula, separate HRV device/method series and
  seven-observation minimum in the prior 28 days. readiness is rounded points
  (0–100), null for insufficient inputs. strain_milli is 1000 times daily load
  (sum active minutes × effort / 5 plus steps / 1000, null if steps missing).
  workout_efforts links every workout. source_counts counts live source
  workouts before merging by ecosystem for that date.
* **sources** — singleton id all. Same counts across all dates, including
  connected ecosystems with zero workouts. List Hearth Fit for native sessions.
* **today** — singleton id today. The current reporting date, steps, strain,
  completed main sleep and readiness. Require wake date equal to today and
  0 <= now_ms − end_ms <= 129600000. Otherwise both sleep and readiness are
  null, message is exactly “No sleep recorded last night”, and both rings
  display “–”. Never substitute a previous day. A qualifying night with
  insufficient baseline has null readiness and null message. Offline, suppress
  stale Today rings using the same guard without changing the committed hash.

## Semantic parity

Construct `{version:1,reporting_time_zone,records:[{kind,id,data},…]}` from
the final live map, sorted by (kind,id). Use exactly the v1 fields in the
vectors. Omit transport metadata, revisions **of rows**, cursors, tombstones,
local state, UI formatting and pending overlays. Keep source revisions. Sort
sources by (ecosystem,origin_record_id,device_id), sets by id, review_ids and
HR ecosystems lexically, stages by (start_ms,end_ms,stage), workout_efforts
by id. Compare strings by unsigned UTF-8 bytes. Preserve Unicode scalar values
exactly. Reject duplicate keys and noninteger or unsafe JSON numbers
(outside ±9007199254740991). Recursively order object keys by UTF-8 bytes.
Encode compact JSON, no BOM, whitespace or trailing newline. Use decimal
integers, lowercase literals, literal non-ASCII and slash, escape quote and
backslash, use short escapes for backspace, tab, LF, form feed and CR and
lowercase u00xx escapes for remaining controls. SHA-256 of UTF-8 bytes, lowercase hex.

Each screen hashes the same envelope restricted to its input rows, extracted
from its actual rendered data model before localization. Today uses today and
sources. Week uses the seven dates ending today (day and workout). Journal
uses workout rows for the last 30 dates, trailing 12 calendar months (strictly
after the clamped anniversary), or all history through today. Its totals are
row count, distinct dates and sum of active_ms. Health uses day and sources.
Muscles uses workouts with sets. Web and both replicas hash the full envelope
and the same screen subsets. [Expected data](fixtures/canonical-v1/expected.json)
uses indexes into the normalized records array to specify exact screen inputs,
with independent digests and Journal totals. Compare at equal revision and
reporting date. Never hash ciphertext, page boundaries or a supplied digest.

Each transfer file is a list of exchanges. The outer cursor is the request
cursor (null means omit), response is one decrypted page. In the example the
two November workouts initially remain distinct. A manual merge at revision
11 moves w2 to w1. At revision 12 an unrelated October day is deleted and
the clock rolls to November 2. The November 1 sleep crosses the Chicago fall
transition. Its elapsed time is eight hours. Keep both repeated hours.
