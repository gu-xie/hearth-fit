# Architecture Decision Records (ADRs — PulseBridge v2)

---

## ADR-001: Thin Native On-Device Sync Agents (Swift & Kotlin)
- **Status:** Active (outbound writes superseded by ADR-008 read-only cutover)
- **Context:** Apple HealthKit and Android Health Connect are local encrypted health stores requiring native OS background observers, anchor/change-token lifecycle management, foreground route consent, and locked-device handling. Even with newer Google Health cloud APIs, local-store access, fine-grained deletion tracking, and local-first privacy justify on-device agents.
- **Decision:** Build thin, native **Swift (iOS)** and **Kotlin (Android)** sync agents owning all background reads, durable local queues, and E2EE networking—eliminating Expo/React Native headless background JS runtime fragility. (Original v2 outbound echo-safe writes are permanently disabled by ADR-008.)

## ADR-002: Rust Mac Mini Menu Bar Vault + Unified React Web Dashboard
- **Context:** Running Docker + FastAPI on a Mac mini adds operational overhead, while duplicating complex GPS overlay maps, 1 Hz HR drift charts, dedupe triage, and minute-by-minute interval audit UIs across macOS, iOS, and Android triples UI maintenance.
- **Decision:** Adopt the Hearth Money **Privacy Vault** blueprint: a single-binary **Rust macOS Menu Bar `.app`** (`SQLCipher` AES-256 WAL + macOS Keychain + embedded Axum API + `crates/reconcile` + `crates/compare` + LaunchAgent) serving one **React 19 + TypeScript Web Dashboard** accessible from Mac, iPad, iPhone, and Pixel.
- **Consequences:** Zero Docker or Python runtime dependencies, fast Rust Deterministic Simulation Testing (2,000+ fault-injection seeds), rich cross-device analytics built once, and lean native mobile agents.

## ADR-003: Dual-Mode Transport (E2EE Cloudflare `VaultRelayDO` + Direct LAN / Tailscale)
- **Context:** Phones must sync seamlessly on cellular without toggling a VPN, while raw health telemetry should never sit in third-party clouds or traverse edges in plaintext.
- **Decision:** Use an outbound persistent TLS WebSocket from the Mac Vault to a Cloudflare Worker + Hibernatable `VaultRelayDO` (zero open router ports, near-$0 idle cost) combined with **application-layer E2EE (`X25519` + `XChaCha20-Poly1305`)** for all phone sync payloads, plus Direct LAN / Tailscale support for local zero-relay dashboard access.

## ADR-004: Separate `sync_targets`, Append-Only `sync_outbox`, and `mirror_components`
- **Status:** Superseded for outbound writes by ADR-008; tables preserved read-only for legacy mirror identity and deletion classification
- **Context:** Mutable sync ledger pagination (`after_seq`) can permanently miss retractions or updates on previously synced entities, and a single `target_local_id` cannot track multi-object workouts (workout + route + associated samples).
- **Decision:** Split mutable desired/applied state (`sync_targets`) from immutable delivery sequencing (`sync_outbox`) and track every physical destination object in `mirror_components`, backed by revision-checked ACKs and classified `tombstones`. Under ADR-008, pending `sync_outbox` rows are permanently blocked (`blocked:readonly_cutover`) while `sync_targets` and `mirror_components` remain preserved read-only so existing mirrored records collapse cleanly on re-read.

## ADR-005: Boundary-Partitioned Interval Reconciliation & Unified Materialization
- **Status:** Active for Vault-side canonical reconciliation; outbound exports superseded by ADR-008
- **Context:** Fixed 5-minute buckets and "foreign winner = destination gap" heuristics can double-count when both watches overlap or when workout-associated metrics overlap passive exports.
- **Decision:** Partition observations at actual sample and `policy_versions` boundaries, compute per-ecosystem native coverage independently from canonical unified totals, and account for workout-covered metrics without double-counting. (Original v2 outbound gap-fill exports are permanently disabled by ADR-008.)

## ADR-006: Reciprocal Dual-Workout Pairing with Containment Triage
- **Status:** Active for Vault pairing & Comparison Studio; cross-sync suppression superseded by ADR-008 (all outbound cross-sync disabled)
- **Context:** Overlap ratios normalized only by `min(dur_A, dur_B)` falsely merge short cooldowns into long workouts.
- **Decision:** Require bidirectional overlap checks, strict subtype compatibility, and unique reciprocal best matches for automatic pairing (preserving both raw streams for Comparison Studio). Route partial containment overlaps to the **Dedupe & Triage Inbox** for explicit non-destructive user review.

## ADR-007: Independent Stage-2 GPS Route Enrichment & Hearth Fit Compatibility
- **Status:** Stage-2 Android foreground consent active (Vault-only upload); iOS `HKWorkoutRouteBuilder` writes superseded by ADR-008
- **Context:** Android blocks reading another app's `ExerciseRoute` in the background (`ConsentRequired`), and **Hearth Fit** (`gu-xie/hearth-fit`) is a local-first read-only Apple Health strength consumer that keys private workout reviews to HealthKit workout UUIDs.
- **Decision:** Sync Android workout summaries and HR immediately in the background (Stage 1) and prompt foreground `ExerciseRouteRequestContract()` consent on Pixel (Stage 2) with a privacy-locked pre-consent UI. Originally, v2 attached Stage-2 routes to iOS via `HKWorkoutRouteBuilder` without replacing the parent `HKWorkout` UUID; under ADR-008, consented routes are stored in the Vault only and existing mirrored Apple Health `HKWorkout` UUIDs are left untouched so Hearth Fit review links stay intact.

## ADR-008: Permanent Read-Only Health Cutover & Legacy Mirror Preservation
- **Status:** Active (M1 read-only cutover)
- **Context:** Writing cross-ecosystem mirrors back into Apple Health and Android Health Connect introduces platform write-permission surface, downstream attribution quirks (e.g., Google Health total vs. active calories), and deletion/mirror hazards for merged Hearth Fit + PulseBridge apps.
- **Decision:** Permanently disable all outbound writes, updates, and deletions to Apple Health and Health Connect across the Mac Vault (`vault_cutover_state`, empty `sync/pull`, no-op `sync/ack`), iOS (`toShare: []`, `OutboxSyncExecutor` blocking all queued legacy ops, fail-closed `LiveHealthKitSyncStore`), and Android (strictly read-only Health Connect manifest & `READ_ONLY_PERMISSIONS`, zero `WRITE_*` permissions). Retain `NSHealthUpdateUsageDescription` only where required for App Store review while explicitly stating no changes are written to Apple Health.
- **Consequences:** Queued legacy `sync_outbox` rows are idempotently marked `blocked:readonly_cutover`, existing on-device mirrors and `mirror_components` / `sync_targets` identity maps are preserved verbatim (never deleted or wiped), re-ingested legacy mirrors collapse into their originating canonical records with zero duplicates, and user deletion of a legacy mirror never deletes the originating workout in the Vault.
