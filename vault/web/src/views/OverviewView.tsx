import { SourceMark } from "../components/SourceMark";
import type { DevicesResponse, OverviewResponse } from "../types";

interface OverviewViewProps {
  overview: OverviewResponse;
  devices: DevicesResponse | null;
  sprintUnpaired: boolean;
  onNavigate: (tab: "overview" | "triage" | "compare" | "audit") => void;
  onOpenVaultDrawer: () => void;
}

function formatDuration(sec: number): string {
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return s === 0 ? `${m}m` : `${m}m ${String(s).padStart(2, "0")}s`;
}

function formatTimeUtcToCst(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const cst = new Date(d.getTime() - 6 * 3600 * 1000);
  const hh = String(cst.getUTCHours()).padStart(2, "0");
  const mm = String(cst.getUTCMinutes()).padStart(2, "0");
  return `${hh}:${mm}`;
}

export function OverviewView({
  overview,
  devices,
  sprintUnpaired,
  onNavigate,
  onOpenVaultDrawer,
}: OverviewViewProps) {
  const u = overview.unified;

  return (
    <>
      {overview.counts.pending_gps > 0 && (
        <div className="banner attention" role="status">
          <span>
            <strong>{overview.counts.pending_gps} GPS route awaiting approval on Google Pixel</strong>{" "}
            — Lunch Neighborhood Walk synced to Apple Health; attach route in the Android app to preserve the existing Hearth Fit workout UUID.
          </span>
          <button type="button" className="btn sm" onClick={onOpenVaultDrawer}>
            Device Status
          </button>
        </div>
      )}

      {overview.counts.needs_review > 0 && (
        <div className="banner" role="status">
          <span>
            <strong>{overview.counts.needs_review} workout pair held for triage</strong> — Evening
            Cooldown Walk overlapped Evening Endurance Run without matching duration.
          </span>
          <button type="button" className="btn sm primary" onClick={() => onNavigate("triage")}>
            Review Triage
          </button>
        </div>
      )}

      <section className="grid-3" aria-label="Unified daily totals">
        <div className="card">
          <div className="kpi-label">Unified Steps</div>
          <div className="kpi-value metric" data-testid="unified-steps">
            {u.steps.toLocaleString()}
          </div>
          <div className="kpi-meta metric">
            Apple Watch {u.apple_steps.toLocaleString()} + Fitbit Air {u.fitbit_steps.toLocaleString()} (gap-fill)
          </div>
        </div>

        <div className="card">
          <div className="kpi-label">Unified Distance</div>
          <div className="kpi-value metric">{u.distance_km.toFixed(2)} km</div>
          <div className="kpi-meta">
            Policy v{overview.policy.version} · Primary: {overview.policy.primary_watch_id === "apple_watch_ultra_3" ? "Apple Watch Ultra 3" : "Fitbit Air"}
          </div>
        </div>

        <div className="card">
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
            <span className="kpi-label">Active Energy</span>
            {u.active_kcal_partial_coverage && (
              <span className="pill attention">Partial coverage</span>
            )}
          </div>
          <div className="kpi-value metric">{u.active_kcal.toLocaleString()} kcal</div>
          <div className="kpi-meta">{u.active_kcal_note}</div>
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Watch-First Day Timeline · {overview.date}</h2>
            <p className="card-subtitle">
              Dual-wear intervals suppress cross-ecosystem writes automatically; midday handoff gap-fills cleanly.
            </p>
          </div>
          <button type="button" className="btn sm" onClick={() => onNavigate("audit")}>
            Open Interval Audit
          </button>
        </div>

        <div className="timeline-track">
          <div className="timeline-seg dual" style={{ gridColumn: "span 4" }}>
            <div style={{ fontWeight: 600 }}>07:12–07:54 · Sprint Intervals</div>
            <div className="card-subtitle" data-testid="overview-sprint-status">
              {sprintUnpaired
                ? "Unpaired · Cross-sync queued to both stores"
                : "Paired · 6,140 Apple steps · Dual-wear suppressed"}
            </div>
          </div>
          <div className="timeline-seg apple" style={{ gridColumn: "span 2" }}>
            <div style={{ fontWeight: 600 }}>07:55–10:15</div>
            <div className="card-subtitle">Apple Watch · +240 steps → Health Connect</div>
          </div>
          <div className="timeline-seg dual" style={{ gridColumn: "span 2" }}>
            <div style={{ fontWeight: 600 }}>10:15–10:30</div>
            <div className="card-subtitle">Dual Walk · 1,420 Apple vs 1,386 Fitbit</div>
          </div>
          <div className="timeline-seg fitbit" style={{ gridColumn: "span 4" }}>
            <div style={{ fontWeight: 600 }}>12:15–14:35 · Pixel + Fitbit Handoff</div>
            <div className="card-subtitle">Fitbit Air · +3,460 steps + Lunch Walk → Apple Health</div>
          </div>
        </div>
      </section>

      <section className="grid-2">
        <div className="card">
          <div className="card-header">
            <div>
              <h2 className="card-title">Connected Devices</h2>
              <p className="card-subtitle">
                E2EE X25519 keys verified locally in macOS Keychain &amp; SQLCipher Vault
              </p>
            </div>
            <button type="button" className="btn sm" onClick={onOpenVaultDrawer}>
              Manage Vault
            </button>
          </div>

          <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
            {(devices?.devices ?? []).map((dev) => (
              <div
                key={dev.id}
                style={{
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  padding: "10px 12px",
                  borderRadius: "var(--radius-control)",
                  background: "var(--bg-elevated)",
                  border: "1px solid var(--border-hairline)",
                }}
              >
                <div>
                  <div style={{ fontWeight: 600 }}>
                    {dev.display_name} {dev.watch_name ? `· ${dev.watch_name}` : ""}
                  </div>
                  <div className="card-subtitle">
                    {dev.revoked ? "Revoked — sync blocked" : `E2EE verified · Last ACK ${dev.last_ack_at ? formatTimeUtcToCst(dev.last_ack_at) : "—"}`}
                  </div>
                </div>
                {dev.revoked ? (
                  <span className="pill error">Revoked</span>
                ) : (
                  <SourceMark source={dev.ecosystem === "ios" ? "apple" : "fitbit"} label={dev.ecosystem === "ios" ? "iOS" : "Android"} />
                )}
              </div>
            ))}
          </div>
        </div>

        <div className="card">
          <div className="card-header">
            <div>
              <h2 className="card-title">Active Dual-Recorded Comparison</h2>
              <p className="card-subtitle">
                Verify 1 Hz heart-rate lag, GPS drift, and split pace side-by-side.
              </p>
            </div>
            <button type="button" className="btn sm primary" onClick={() => onNavigate("compare")}>
              Open Studio
            </button>
          </div>
          <p style={{ margin: 0, color: "var(--text-secondary)" }}>
            Morning Sprint Intervals was recorded simultaneously on Apple Watch Ultra 3 and Fitbit Air.
            PulseBridge automatically deduplicates both native stores while preserving full 1 Hz telemetry for side-by-side audit.
          </p>
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Unified Workouts Ledger</h2>
            <p className="card-subtitle">
              All workouts across Scenarios 1 (Pixel → Apple), 2 (Apple → Google), and 3 (Dual-Wear)
            </p>
          </div>
        </div>
        <div className="table-scroll">
          <table className="data-table">
            <thead>
              <tr>
                <th>Workout</th>
                <th>Source</th>
                <th>Start (CST)</th>
                <th>Duration</th>
                <th>Distance</th>
                <th>Avg / Peak HR</th>
                <th>Sync &amp; Pair State</th>
              </tr>
            </thead>
            <tbody>
              {overview.workouts.map((w) => (
                <tr key={w.id}>
                  <td style={{ fontWeight: 500 }}>{w.title}</td>
                  <td>
                    <SourceMark source={w.ecosystem === "ios" ? "apple" : "fitbit"} />
                  </td>
                  <td className="metric">{formatTimeUtcToCst(w.start_time)}</td>
                  <td className="metric">{formatDuration(w.active_duration_sec)}</td>
                  <td className="metric">
                    {w.reported_distance_m != null
                      ? `${(w.reported_distance_m / 1000).toFixed(2)} km`
                      : "—"}
                  </td>
                  <td className="metric">
                    {w.avg_hr_bpm != null ? `${Math.round(w.avg_hr_bpm)}` : "—"} /{" "}
                    {w.max_hr_bpm != null ? `${Math.round(w.max_hr_bpm)} bpm` : "—"}
                  </td>
                  <td>
                    {w.pair_status === "auto_matched" || w.pair_status === "manual_paired" ? (
                      <span className="pill success">Paired · Deduped</span>
                    ) : w.pair_status === "needs_review" ? (
                      <span className="pill attention">Needs Review</span>
                    ) : w.route_status === "pending_foreground_consent" ? (
                      <span className="pill attention">Synced · GPS Pending</span>
                    ) : (
                      <span className="pill">Cross-Synced</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
}
