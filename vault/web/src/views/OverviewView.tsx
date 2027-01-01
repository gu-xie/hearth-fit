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
            <strong>GPS routes awaiting approval · {overview.counts.pending_gps}</strong>
          </span>
          <button type="button" className="btn sm" onClick={onOpenVaultDrawer}>
            Device Status
          </button>
        </div>
      )}

      {overview.counts.needs_review > 0 && (
        <div className="banner" role="status">
          <span>
            <strong>Workout pairs awaiting review · {overview.counts.needs_review}</strong>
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
              Recorded workouts in start time order (CST).
            </p>
          </div>
          <button type="button" className="btn sm" onClick={() => onNavigate("audit")}>
            Open Interval Audit
          </button>
        </div>

        {sprintUnpaired && <p data-testid="overview-sprint-status">Unpaired · Cross-sync queued</p>}
        {overview.workouts.length === 0 ? (
          <p className="card-subtitle">No workouts recorded for this day.</p>
        ) : (
          <div className="timeline-track">
            {overview.workouts.slice().sort((a, b) => Date.parse(a.start_time) - Date.parse(b.start_time)).map(w => (
              <div className={`timeline-seg ${w.ecosystem === "ios" ? "apple" : "fitbit"}`} key={w.id}>
                <strong>{formatTimeUtcToCst(w.start_time)}–{formatTimeUtcToCst(w.end_time)}</strong>
                <div>{w.title}</div>
              </div>
            ))}
          </div>
        )}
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
              <h2 className="card-title">Dual-Recorded Comparisons</h2>
              <p className="card-subtitle">
                Verify 1 Hz heart-rate lag, GPS drift, and split pace side-by-side.
              </p>
            </div>
            <button type="button" className="btn sm primary" onClick={() => onNavigate("compare")}>
              Open Studio
            </button>
          </div>
          <p style={{ margin: 0, color: "var(--text-secondary)" }}>
            {overview.counts.active_pairs
              ? `Active workout pairs · ${overview.counts.active_pairs}`
              : "No active workout pairs."}
          </p>
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Unified Workouts Ledger</h2>
            <p className="card-subtitle">
              Workouts recorded on {overview.date}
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
                      <span className="pill attention">GPS Pending</span>
                    ) : (
                      <span className="pill">Unpaired</span>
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
