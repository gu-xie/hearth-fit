# PulseBridge v2 — Dual-Workout Comparison Engine & Unified Web Dashboard

The comparison engine runs natively in **Rust** (`crates/compare`) inside the Mac mini Vault (no Python runtime to bundle) and serves structured JSON reports to the **Unified React 19 + TypeScript Web Dashboard** (`web/`).

---

## 1. Deterministic Comparison Pipeline (`crates/compare`)

All reports include `algo_version` and source revisions in `comparison_reports` cache keys and return JSON `null` (`—` in UI) for any unavailable or statistically unsupported field.

### 1.1 Temporal Alignment & Mutual Coverage
1. Align Apple Watch Ultra 3 and Fitbit Air onto a shared 1 Hz elapsed-time grid (`0..duration_sec`).
2. Never interpolate across pause boundaries or dropouts longer than 10 s; mark explicit half-open exclusion windows `[start_sec, end_sec)` (e.g., optical dropout or wrist-flex artifacts).
3. Compute all agreement statistics strictly over **mutually observed valid seconds**, and always report `mutual_coverage_pct` alongside the metrics.

### 1.2 Heart-Rate Agreement
- **Summary metrics:** Apple avg/peak HR, Fitbit avg/peak HR, and signed delta (`Fitbit − Apple`).
- **Bias & Error:** Mean bias $\text{mean}(HR_{\text{fitbit}} - HR_{\text{apple}})$, MAE, and RMSE across mutually valid seconds.
- **Normalized Cross-Correlation Lag:** Normalized Pearson correlation over `[-15 s, +15 s]` (positive lag = Fitbit trailing Apple ramps). Automatically suppressed (`null`) when coverage or signal variance is insufficient.
- **Downsampled & Ramp-Inset Payloads:** LTTB/boundary-preserving trace points for the full workout plus high-resolution 1 Hz sprint-ramp slices.

### 1.3 Symmetric GPS Track Comparison
- Separate **reported workout distance** from **GPS-reconstructed Haversine distance**.
- Match points symmetrically within a bounded time tolerance and accuracy filter; report **median spatial offset**, **95th percentile offset**, and **max drift location** tied to exact cumulative-distance split coordinates.
- Simplify display polylines via Douglas-Peucker (~2 m tolerance) while preserving split boundaries.

### 1.4 Honest Measurement Rules
- Disagreement reports relative sensor difference without declaring either watch "more accurate."
- Active energy and total energy use incompatible definitions and are **never subtracted** from each other.

---

## 2. Unified Web Dashboard Views (`web/`)

Implements the smoked-graphite (dark) and crisp-alabaster (light) visual tokens (`web/src/styles/tokens.css`) with fixed device identity encoding (**Ice Blue** solid/circle for Apple, **Terracotta** dashed/diamond for Fitbit, neutral ink for unified totals):

1. **Overview:** Reconciled daily totals (with honest `Partial coverage` annotations), full-width watch-first activity timeline (`06:00–15:00` with clickable dual-wear overlap windows), device health cards separating sync health from pending GPS approvals, and recent workouts across all scenarios.
2. **Dedupe & Triage Inbox:** Keyboard-first 3-pane workspace (`J/K`, `Enter`/`Space`, `P`, `S`, `C`, `Esc`, `⌘K`) with containment overlap diagrams, always-visible destination impact previews, explicit `Confirm decision`, distinct `Queued for sync` vs. `Synced` states, and reversible `Undo`.
3. **Comparison Studio:** Flagship dual-workout workspace with dual-track SVG GPS map (`Hide map` privacy toggle, `46px` unobstructed split pins), canonical 4-column scorecard (`Δ Fitbit − Apple`), 1 Hz HR agreement plot + zoomed sprint-ramp inset + explicit dropout bands, and synchronized per-km splits table.
4. **Interval Audit & Minute-by-Minute Comparison:** 8-lane synchronized reconciliation timeline (`Policy v2`, Apple Watch, iPhone, Fitbit Air, Pixel → Unified selection, `→ Apple Health`, `→ Health Connect`) with `Day / Hour / 15 min / 1 min` zoom, metric switcher (`Steps`, `Heart Rate`, `Distance`, `Active Energy`), and a **minute-by-minute side-by-side** bar overlay and tabular comparison table.
