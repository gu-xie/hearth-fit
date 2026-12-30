# Architecture Decision Records (ADRs — PulseBridge v2)

---

## ADR-001: Thin Native On-Device Sync Agents (Swift & Kotlin)
- **Context:** Apple HealthKit and Android Health Connect are local encrypted health stores requiring native OS background observers, anchor/change-token lifecycle management, foreground route consent, and locked-device handling. Even with newer Google Health cloud APIs, local-store access, fine-grained deletion tracking, and local-first privacy justify on-device agents.
- **Decision:** Build thin, native **Swift (iOS)** and **Kotlin (Android)** sync agents owning all background reads, durable local SQLite/Room queues, E2EE networking, and echo-safe writes—eliminating Expo/React Native headless background JS runtime fragility.

## ADR-002: Rust Mac Mini Menu Bar Vault + Unified React Web Dashboard
- **Context:** Running Docker + FastAPI on a Mac mini adds operational overhead, while duplicating complex GPS overlay maps, 1 Hz HR drift charts, dedupe triage, and minute-by-minute interval audit UIs across macOS, iOS, and Android triples UI maintenance.
- **Decision:** Adopt the Hearth Money **Privacy Vault** blueprint: a single-binary **Rust macOS Menu Bar `.app`** (`SQLCipher` AES-256 WAL + macOS Keychain + embedded Axum API + `crates/reconcile` + `crates/compare` + LaunchAgent) serving one **React 19 + TypeScript Web Dashboard** accessible from Mac, iPad, iPhone, and Pixel.
- **Consequences:** Zero Docker or Python runtime dependencies, fast Rust Deterministic Simulation Testing (2,000+ fault-injection seeds), rich cross-device analytics built once, and lean native mobile agents.

## ADR-003: Dual-Mode Transport (E2EE Cloudflare `VaultRelayDO` + Direct LAN / Tailscale)
- **Context:** Phones must sync seamlessly on cellular without toggling a VPN, while raw health telemetry should never sit in third-party clouds or traverse edges in plaintext.
- **Decision:** Use an outbound persistent TLS WebSocket from the Mac Vault to a Cloudflare Worker + Hibernatable `VaultRelayDO` (zero open router ports, near-$0 idle cost) combined with **application-layer E2EE (`X25519` + `XChaCha20-Poly1305`)** for all phone sync payloads, plus Direct LAN / Tailscale support for local zero-relay dashboard access.

## ADR-004: Separate `sync_targets`, Append-Only `sync_outbox`, and `mirror_components`
- **Context:** Mutable sync ledger pagination (`after_seq`) can permanently miss retractions or updates on previously synced entities, and a single `target_local_id` cannot track multi-object workouts (workout + route + associated samples).
- **Decision:** Split mutable desired/applied state (`sync_targets`) from immutable delivery sequencing (`sync_outbox`) and track every physical destination object in `mirror_components`, backed by revision-checked ACKs and classified `tombstones`.

## ADR-005: Boundary-Partitioned Interval Reconciliation & Unified Materialization
- **Context:** Fixed 5-minute buckets and "foreign winner = destination gap" heuristics can double-count when both watches overlap or when workout-associated metrics overlap passive exports.
- **Decision:** Partition observations at actual sample and `policy_versions` boundaries, compute destination-native coverage independently from canonical unified totals, subtract workout-covered metrics from independent passive exports, and export only genuinely uncovered intervals.

## ADR-006: Reciprocal Dual-Workout Pairing with Containment Triage
- **Context:** Overlap ratios normalized only by `min(dur_A, dur_B)` falsely merge short cooldowns into long workouts.
- **Decision:** Require bidirectional overlap checks, strict subtype compatibility, and unique reciprocal best matches for automatic pairing (suppressing cross-sync and preserving both raw streams for Comparison Studio). Route partial containment overlaps to the **Dedupe & Triage Inbox** for explicit non-destructive user review.

## ADR-007: Independent Stage-2 GPS Route Enrichment & Hearth Fit Compatibility
- **Context:** Android blocks reading another app's `ExerciseRoute` in the background (`ConsentRequired`), and **Hearth Fit** (`gu-xie/hearth-fit`) is a local-first read-only Apple Health strength consumer that keys private workout reviews to HealthKit workout UUIDs.
- **Decision:** Sync Android workout summaries and HR immediately in the background (Stage 1), prompt foreground `ExerciseRouteRequestContract()` consent on Pixel (Stage 2) with a privacy-locked pre-consent UI, and attach/update iOS `HKWorkoutRoute` objects independently via `HKWorkoutRouteBuilder` without replacing the parent `HKWorkout` UUID.
