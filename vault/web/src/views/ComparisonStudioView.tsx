import { useMemo, useRef, useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type { ComparisonDetail, ComparisonSummary, GpsPoint } from "../types";

interface ComparisonStudioViewProps {
  comparisons: ComparisonSummary[];
  detail: ComparisonDetail | null;
  unpairedSnapshot: { ios_workout_id: string; android_workout_id: string; title: string } | null;
  onUnpair: (pairId: string, iosId: string, androidId: string, title: string) => Promise<void>;
  onRestorePair: (iosId: string, androidId: string) => Promise<void>;
}

function projectPoints(
  apple: GpsPoint[],
  fitbit: GpsPoint[],
  w: number,
  h: number,
  pad: number,
) {
  const all = [...apple, ...fitbit];
  if (all.length === 0) {
    return {
      applePath: "",
      fitbitPath: "",
      project: (_lat: number, _lon: number) => ({ x: w / 2, y: h / 2 }),
    };
  }
  let minLat = Infinity;
  let maxLat = -Infinity;
  let minLon = Infinity;
  let maxLon = -Infinity;
  for (const p of all) {
    if (p.lat < minLat) minLat = p.lat;
    if (p.lat > maxLat) maxLat = p.lat;
    if (p.lon < minLon) minLon = p.lon;
    if (p.lon > maxLon) maxLon = p.lon;
  }
  const latSpan = Math.max(maxLat - minLat, 0.0002);
  const lonSpan = Math.max(maxLon - minLon, 0.0002);

  const project = (lat: number, lon: number) => ({
    x: pad + ((lon - minLon) / lonSpan) * (w - pad * 2),
    y: h - pad - ((lat - minLat) / latSpan) * (h - pad * 2),
  });

  const toPath = (pts: GpsPoint[]) =>
    pts
      .map((p, idx) => {
        const { x, y } = project(p.lat, p.lon);
        return `${idx === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`;
      })
      .join(" ");

  return {
    applePath: toPath(apple),
    fitbitPath: toPath(fitbit),
    project,
  };
}

export function ComparisonStudioView({
  comparisons,
  detail,
  unpairedSnapshot,
  onUnpair,
  onRestorePair,
}: ComparisonStudioViewProps) {
  const [hideMap, setHideMap] = useState(false);
  const [selectedSplit, setSelectedSplit] = useState<number>(1);
  const [confirmUnpairOpen, setConfirmUnpairOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const pinRefs = useRef<Record<number, SVGGElement | null>>({});

  const summary = comparisons[0];

  const projected = useMemo(() => {
    if (!detail) return null;
    return projectPoints(detail.apple_gps, detail.fitbit_gps, 640, 310, 48);
  }, [detail]);

  const handleSelectSplit = (km: number, focusPin = false) => {
    setSelectedSplit(km);
    if (focusPin) {
      requestAnimationFrame(() => pinRefs.current[km]?.focus());
    }
  };

  if (!detail || !summary) {
    return (
      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Comparison Studio</h2>
            <p className="card-subtitle">
              {unpairedSnapshot
                ? `"${unpairedSnapshot.title}" was unpaired — cross-sync queued to Apple Health and Health Connect.`
                : "No active dual-recorded workout pairs available."}
            </p>
          </div>
          {unpairedSnapshot && (
            <button
              type="button"
              className="btn primary"
              disabled={busy}
              data-testid="restore-pair-btn"
              onClick={() => {
                setBusy(true);
                void onRestorePair(
                  unpairedSnapshot.ios_workout_id,
                  unpairedSnapshot.android_workout_id,
                ).finally(() => setBusy(false));
              }}
            >
              Undo Unpair &amp; Restore Comparison
            </button>
          )}
        </div>
        <div className="banner" data-testid="unpaired-studio-banner">
          <span>
            Both native workouts are currently queued for independent cross-ecosystem sync. Overview and Interval Audit reflect this queued state.
          </span>
        </div>
      </section>
    );
  }

  const hr = detail.hr_stats;
  const gps = detail.gps_stats;
  const splits = detail.splits ?? [];
  const activeSplit = splits.find((s) => s.segment === selectedSplit) ?? splits[0];
  const appleDistKm = summary.apple.reported_distance_m != null ? summary.apple.reported_distance_m / 1000 : null;
  const fitbitDistKm = summary.fitbit.reported_distance_m != null ? summary.fitbit.reported_distance_m / 1000 : null;

  const hrW = 640;
  const hrH = 220;
  const maxT = Math.max(detail.duration_sec, 1);
  const toX = (t: number) => 42 + (t / maxT) * (hrW - 60);
  const toY = (bpm: number) => 190 - ((Math.max(100, Math.min(195, bpm)) - 100) / 95) * 165;

  const buildPath = (key: "apple_bpm" | "fitbit_bpm") => {
    let d = "";
    let penDown = false;
    for (const pt of detail.hr_trace) {
      const v = pt[key];
      if (v == null) {
        penDown = false;
        continue;
      }
      d += `${penDown ? "L" : "M"}${toX(pt.t).toFixed(1)},${toY(v).toFixed(1)} `;
      penDown = true;
    }
    return d;
  };

  const rampMinT = detail.ramp_1hz[0]?.t ?? 1265;
  const rampSpan = Math.max((detail.ramp_1hz[detail.ramp_1hz.length - 1]?.t ?? 1305) - rampMinT, 1);
  const rampPath = (key: "apple_bpm" | "fitbit_bpm") => {
    let d = "";
    let pen = false;
    for (const pt of detail.ramp_1hz) {
      const v = pt[key];
      if (v == null) {
        pen = false;
        continue;
      }
      const x = 18 + ((pt.t - rampMinT) / rampSpan) * 244;
      const y = 96 - ((Math.max(130, Math.min(190, v)) - 130) / 60) * 78;
      d += `${pen ? "L" : "M"}${x.toFixed(1)},${y.toFixed(1)} `;
      pen = true;
    }
    return d;
  };

  const hasGps = detail.apple_gps.length > 0 || detail.fitbit_gps.length > 0;

  return (
    <>
      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">{detail.title} · Side-by-Side Comparison</h2>
            <p className="card-subtitle">
              Dual-recorded on Apple Watch Ultra 3 &amp; Fitbit Air · Auto-paired (duplicate writes suppressed) · {hr.algo_version}
            </p>
          </div>
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button
              type="button"
              className="btn sm"
              data-testid="toggle-map-btn"
              onClick={() => setHideMap((v) => !v)}
            >
              {hideMap ? "Show map" : "Hide map"}
            </button>
            {!confirmUnpairOpen ? (
              <button
                type="button"
                className="btn sm danger"
                data-testid="unpair-open-btn"
                onClick={() => setConfirmUnpairOpen(true)}
              >
                Unpair…
              </button>
            ) : (
              <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
                <button
                  type="button"
                  className="btn sm danger"
                  disabled={busy}
                  data-testid="unpair-confirm-btn"
                  onClick={() => {
                    setBusy(true);
                    void onUnpair(
                      detail.pair_id,
                      detail.ios_workout_id,
                      detail.android_workout_id,
                      detail.title,
                    ).finally(() => {
                      setBusy(false);
                      setConfirmUnpairOpen(false);
                    });
                  }}
                >
                  Confirm Unpair
                </button>
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => setConfirmUnpairOpen(false)}
                >
                  Cancel
                </button>
              </div>
            )}
          </div>
        </div>

        {/* Canonical 4-column scorecard */}
        <div className="grid-4" style={{ marginBottom: 18 }}>
          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div className="kpi-label">Avg / Peak HR</div>
            <div style={{ fontWeight: 600, fontSize: 18, marginTop: 4 }} className="metric" data-testid="studio-hr-avg">
              {hr.apple_avg_bpm != null ? Math.round(hr.apple_avg_bpm) : "—"} / {hr.fitbit_avg_bpm != null ? Math.round(hr.fitbit_avg_bpm) : "—"} bpm
            </div>
            <div className="kpi-meta metric">
              Peak {hr.apple_peak_bpm != null ? Math.round(hr.apple_peak_bpm) : "—"} vs {hr.fitbit_peak_bpm != null ? Math.round(hr.fitbit_peak_bpm) : "—"} · Bias {hr.mean_bias_bpm != null ? hr.mean_bias_bpm.toFixed(1) : "—"} bpm
            </div>
          </div>

          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div className="kpi-label">HR Lag &amp; MAE</div>
            <div style={{ fontWeight: 600, fontSize: 18, marginTop: 4 }} className="metric" data-testid="studio-hr-lag">
              {hr.estimated_lag_sec != null ? `+${hr.estimated_lag_sec}s lag` : "Inconclusive"} · {hr.mae_bpm != null ? hr.mae_bpm.toFixed(1) : "—"} bpm
            </div>
            <div className="kpi-meta metric">
              Mutual coverage {hr.mutual_coverage_pct.toFixed(1)}% ({hr.excluded_seconds}s excluded)
            </div>
          </div>

          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div className="kpi-label">Distance &amp; GPS Drift</div>
            <div style={{ fontWeight: 600, fontSize: 18, marginTop: 4 }} className="metric">
              {appleDistKm != null ? appleDistKm.toFixed(2) : "—"} vs {fitbitDistKm != null ? fitbitDistKm.toFixed(2) : "—"} km
            </div>
            <div className="kpi-meta metric">
              Median {gps.median_offset_m != null ? gps.median_offset_m.toFixed(1) : "—"}m · Max {gps.max_drift_m != null ? gps.max_drift_m.toFixed(1) : "—"}m
            </div>
          </div>

          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div className="kpi-label">Energy (Capability Note)</div>
            <div style={{ fontWeight: 600, fontSize: 18, marginTop: 4 }} className="metric">
              {summary.apple.active_calories_kcal != null ? `${Math.round(summary.apple.active_calories_kcal)} active` : "—"} /{" "}
              {summary.fitbit.total_calories_kcal != null ? `${Math.round(summary.fitbit.total_calories_kcal)} total` : "—"}
            </div>
            <div className="kpi-meta">Fitbit reports total kcal only (not active kcal)</div>
          </div>
        </div>

        {/* Dynamic GPS map projected strictly from stored GPS coordinates (H8) */}
        {!hideMap ? (
          hasGps && projected ? (
            <div>
              <div className="map-scroll-shell">
                <svg
                  className="gps-map-svg"
                  viewBox="0 0 640 310"
                  role="img"
                  aria-label="Dual-track GPS comparison map"
                >
                  <rect x="0" y="0" width="640" height="310" fill="var(--map-land)" />
                  <path
                    d={projected.applePath}
                    fill="none"
                    stroke="var(--apple)"
                    strokeWidth="3.2"
                  />
                  <path
                    d={projected.fitbitPath}
                    fill="none"
                    stroke="var(--fitbit)"
                    strokeWidth="2.8"
                    strokeDasharray="8 4"
                  />
                  <text
                    x="18"
                    y="24"
                    fontSize="11"
                    fill="var(--text-secondary)"
                    style={{ pointerEvents: "none" }}
                  >
                    Live projected GPS ({detail.apple_gps.length} Apple / {detail.fitbit_gps.length} Fitbit pts)
                  </text>

                  {splits.map((s) => {
                    if (s.lat == null || s.lon == null) return null;
                    const pt = projected.project(s.lat, s.lon);
                    const isSel = selectedSplit === s.segment;
                    return (
                      <g
                        key={s.segment}
                        ref={(el) => {
                          pinRefs.current[s.segment] = el;
                        }}
                        tabIndex={0}
                        role="button"
                        aria-label={`Segment ${s.segment}`}
                        aria-pressed={isSel}
                        data-testid={`gps-pin-seg-${s.segment}`}
                        style={{ cursor: "pointer" }}
                        onClick={() => handleSelectSplit(s.segment)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter" || e.key === " ") {
                            e.preventDefault();
                            handleSelectSplit(s.segment, true);
                          }
                        }}
                      >
                        <circle cx={pt.x} cy={pt.y} r="25" fill="transparent" />
                        <circle
                          cx={pt.x}
                          cy={pt.y}
                          r={isSel ? "11" : "8.5"}
                          fill={isSel ? "var(--action-bg)" : "var(--bg-surface)"}
                          stroke={isSel ? "var(--apple)" : "var(--text-secondary)"}
                          strokeWidth="2"
                        />
                        <text
                          x={pt.x}
                          y={pt.y + 4}
                          textAnchor="middle"
                          fontSize="10"
                          fontWeight="600"
                          fill={isSel ? "var(--action-fg)" : "var(--text-primary)"}
                          style={{ pointerEvents: "none" }}
                        >
                          {s.segment}
                        </text>
                      </g>
                    );
                  })}
                </svg>
              </div>
              <div className="map-legend-bar" data-testid="gps-map-legend">
                <div style={{ display: "flex", gap: 12, alignItems: "center", flexWrap: "wrap" }}>
                  <SourceMark source="apple" label="Apple Watch (solid)" />
                  <SourceMark source="fitbit" label="Fitbit Air (dashed 8-4)" />
                </div>
                {activeSplit && (
                  <span className="metric">
                    Segment {activeSplit.segment} ({activeSplit.start_sec}s–{activeSplit.end_sec}s) · Apple HR {activeSplit.apple_hr_bpm ?? "—"} · Fitbit HR{" "}
                    {activeSplit.fitbit_hr_bpm ?? "—"} · Drift {activeSplit.drift_m.toFixed(1)}m
                  </span>
                )}
              </div>
            </div>
          ) : (
            <div className="banner">
              <span>No GPS streams recorded for this pair yet.</span>
            </div>
          )
        ) : (
          <div className="banner" data-testid="map-hidden-notice">
            <span>GPS map hidden for privacy. Split telemetry and 1 Hz HR agreement remain active below.</span>
          </div>
        )}
      </section>

      <section className="grid-2">
        <div className="card">
          <div className="card-header">
            <div>
              <h2 className="card-title">1 Hz Heart-Rate Agreement</h2>
              <p className="card-subtitle">
                Computed strictly over mutually valid seconds (dropouts excluded, zero interpolation)
              </p>
            </div>
          </div>
          <div className="chart-scroll">
            <svg className="hr-chart-svg" viewBox={`0 0 ${hrW} ${hrH}`} role="img" aria-label="Heart rate comparison chart">
              {[120, 140, 160, 180].map((bpm) => (
                <g key={bpm}>
                  <line x1="42" x2={hrW - 18} y1={toY(bpm)} y2={toY(bpm)} stroke="var(--chart-grid)" strokeWidth="1" />
                  <text x="6" y={toY(bpm) + 4} fontSize="11" fill="var(--chart-axis)">
                    {bpm}
                  </text>
                </g>
              ))}
              <path d={buildPath("apple_bpm")} fill="none" stroke="var(--apple)" strokeWidth="2.2" />
              <path d={buildPath("fitbit_bpm")} fill="none" stroke="var(--fitbit)" strokeWidth="2" strokeDasharray="8 4" />
            </svg>
          </div>
        </div>

        <div className="card">
          <div className="card-header">
            <div>
              <h2 className="card-title">1 Hz Ramp Window Inset</h2>
              <p className="card-subtitle">
                Cross-correlation lag: {hr.estimated_lag_sec != null ? `+${hr.estimated_lag_sec}s` : "insufficient variance"}
              </p>
            </div>
          </div>
          <svg viewBox="0 0 280 112" style={{ width: "100%", height: "auto" }} role="img" aria-label="1 Hz HR ramp">
            <rect x="0" y="0" width="280" height="112" rx="8" fill="var(--bg-elevated)" />
            <path d={rampPath("apple_bpm")} fill="none" stroke="var(--apple)" strokeWidth="2.4" />
            <path d={rampPath("fitbit_bpm")} fill="none" stroke="var(--fitbit)" strokeWidth="2.2" strokeDasharray="8 4" />
          </svg>
          <p className="card-subtitle" style={{ marginTop: 10 }}>
            RMSE <strong>{hr.rmse_bpm != null ? hr.rmse_bpm.toFixed(1) : "—"} bpm</strong> · Mutual samples{" "}
            <strong>{hr.valid_seconds.toLocaleString()} / {hr.duration_sec.toLocaleString()} s</strong>.
          </p>
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Segment Splits (Computed from Stored Telemetry)</h2>
            <p className="card-subtitle">
              Click or press Enter on any split to highlight the matching GPS marker above.
            </p>
          </div>
        </div>
        <div className="table-scroll">
          <table className="data-table">
            <thead>
              <tr>
                <th>Segment</th>
                <th>Window</th>
                <th>Apple HR</th>
                <th>Fitbit HR</th>
                <th>GPS Offset</th>
              </tr>
            </thead>
            <tbody>
              {splits.map((s) => (
                <tr
                  key={s.segment}
                  tabIndex={0}
                  className={`interactive ${selectedSplit === s.segment ? "selected" : ""}`}
                  onClick={() => handleSelectSplit(s.segment)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" || e.key === " ") {
                      e.preventDefault();
                      handleSelectSplit(s.segment);
                    }
                  }}
                >
                  <td className="metric" style={{ fontWeight: 600 }}>Segment {s.segment}</td>
                  <td className="metric">{s.start_sec}s – {s.end_sec}s</td>
                  <td className="metric">{s.apple_hr_bpm != null ? `${s.apple_hr_bpm} bpm` : "—"}</td>
                  <td className="metric">{s.fitbit_hr_bpm != null ? `${s.fitbit_hr_bpm} bpm` : "—"}</td>
                  <td className="metric">{s.drift_m.toFixed(1)} m</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
}
