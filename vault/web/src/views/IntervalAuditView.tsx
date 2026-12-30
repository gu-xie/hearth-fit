import { useMemo, useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type { AuditResponse, PolicyResponse } from "../types";

interface IntervalAuditViewProps {
  audit: AuditResponse;
  policy: PolicyResponse;
  sprintUnpaired: boolean;
  onSwitchPolicy: (primaryWatchId: "apple_watch_ultra_3" | "fitbit_air") => Promise<void>;
}

interface MinutePair {
  minuteLabel: string;
  appleSteps: number;
  fitbitSteps: number;
  delta: number;
}

export function IntervalAuditView({
  audit,
  policy,
  sprintUnpaired,
  onSwitchPolicy,
}: IntervalAuditViewProps) {
  const [selectedMinuteIdx, setSelectedMinuteIdx] = useState(0);
  const [switching, setSwitching] = useState(false);

  const minutes: MinutePair[] = useMemo(() => {
    const byTime = new Map<string, { apple: number; fitbit: number }>();
    for (const row of audit.raw_dual_minutes) {
      const entry = byTime.get(row.start_time) ?? { apple: 0, fitbit: 0 };
      if (row.ecosystem === "ios") entry.apple += row.steps ?? 0;
      else entry.fitbit += row.steps ?? 0;
      byTime.set(row.start_time, entry);
    }
    return Array.from(byTime.entries())
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([iso, vals]) => {
        const d = new Date(iso);
        const cst = new Date(d.getTime() - 6 * 3600 * 1000);
        const label = `${String(cst.getUTCHours()).padStart(2, "0")}:${String(
          cst.getUTCMinutes(),
        ).padStart(2, "0")}`;
        return {
          minuteLabel: label,
          appleSteps: vals.apple,
          fitbitSteps: vals.fitbit,
          delta: vals.fitbit - vals.apple,
        };
      });
  }, [audit.raw_dual_minutes]);

  const totalAppleWalk = minutes.reduce((s, m) => s + m.appleSteps, 0);
  const totalFitbitWalk = minutes.reduce((s, m) => s + m.fitbitSteps, 0);
  const currentPrimary = policy.current?.primary_watch_id ?? "apple_watch_ultra_3";
  const activeMinute = minutes[selectedMinuteIdx];

  const handlePolicy = async (target: "apple_watch_ultra_3" | "fitbit_air") => {
    if (target === currentPrimary) return;
    setSwitching(true);
    try {
      await onSwitchPolicy(target);
    } finally {
      setSwitching(false);
    }
  };

  return (
    <>
      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Reconciliation Policy &amp; Destination Lanes</h2>
            <p className="card-subtitle">
              Immutable policy history — changing primary watch appends a new policy version without rewriting past intervals.
            </p>
          </div>
          <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
            <span className="pill" data-testid="policy-version-badge">
              Policy v{policy.current?.version ?? 2}
            </span>
            <button
              type="button"
              className={`btn sm ${currentPrimary === "apple_watch_ultra_3" ? "primary" : ""}`}
              disabled={switching}
              data-testid="policy-apple-btn"
              onClick={() => void handlePolicy("apple_watch_ultra_3")}
            >
              Apple Watch Primary
            </button>
            <button
              type="button"
              className={`btn sm ${currentPrimary === "fitbit_air" ? "primary" : ""}`}
              disabled={switching}
              data-testid="policy-fitbit-btn"
              onClick={() => void handlePolicy("fitbit_air")}
            >
              Fitbit Air Primary
            </button>
          </div>
        </div>

        <div className="grid-2">
          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <SourceMark source="apple" label="Apple Health Destination" />
              <span className="pill" data-testid="audit-apple-lane-status">
                {sprintUnpaired ? "Queued (Fitbit sprint cross-sync)" : "Native coverage (no duplicate write)"}
              </span>
            </div>
            <p className="card-subtitle" style={{ marginTop: 8 }}>
              {sprintUnpaired
                ? "Sprint unpaired: Fitbit Air sprint queued for export to Apple Health."
                : "Paired sprint & dual walk covered natively on Apple Watch; afternoon Fitbit gap-fill (+3,460 steps) written cleanly."}
            </p>
          </div>

          <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <SourceMark source="fitbit" label="Health Connect Destination" />
              <span className="pill" data-testid="audit-hc-lane-status">
                {sprintUnpaired ? "Queued (Apple sprint cross-sync)" : "Workout suppressed (paired)"}
              </span>
            </div>
            <p className="card-subtitle" style={{ marginTop: 8 }}>
              {sprintUnpaired
                ? "Sprint unpaired: Apple Watch sprint queued for export to Health Connect."
                : "Paired sprint suppressed; uncovered morning Apple steps (+400) gap-filled to Health Connect."}
            </p>
          </div>
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Minute-by-Minute Dual-Wear Walk Comparison (10:15–10:29 CST)</h2>
            <p className="card-subtitle" data-testid="audit-walk-totals">
              Apple Watch {totalAppleWalk.toLocaleString()} steps vs Fitbit Air {totalFitbitWalk.toLocaleString()} steps (Δ{" "}
              {totalFitbitWalk - totalAppleWalk} steps) · Canonical winner:{" "}
              {currentPrimary === "apple_watch_ultra_3" ? "Apple Watch Ultra 3" : "Fitbit Air"}
            </p>
          </div>
          {activeMinute && (
            <span className="pill metric" data-testid="selected-minute-summary">
              {activeMinute.minuteLabel} · Apple {activeMinute.appleSteps} · Fitbit {activeMinute.fitbitSteps} (Δ{" "}
              {activeMinute.delta})
            </span>
          )}
        </div>

        <div className="table-scroll">
          <div className="minute-bars" role="group" aria-label="Minute-by-minute step bars">
            {minutes.map((m, idx) => (
              <button
                key={m.minuteLabel}
                type="button"
                className={`minute-col ${idx === selectedMinuteIdx ? "selected" : ""}`}
                aria-pressed={idx === selectedMinuteIdx}
                data-testid={`minute-bar-${m.minuteLabel}`}
                onClick={() => setSelectedMinuteIdx(idx)}
              >
                <div className="bar-pair">
                  <div
                    className="bar-apple"
                    style={{ height: `${Math.max(12, Math.round((m.appleSteps / 110) * 86))}px` }}
                    title={`Apple ${m.appleSteps}`}
                  />
                  <div
                    className="bar-fitbit"
                    style={{ height: `${Math.max(12, Math.round((m.fitbitSteps / 110) * 86))}px` }}
                    title={`Fitbit ${m.fitbitSteps}`}
                  />
                </div>
                <span className="metric" style={{ fontSize: 11, color: "var(--text-muted)" }}>
                  {m.minuteLabel.slice(3)}
                </span>
              </button>
            ))}
          </div>
        </div>

        <div className="table-scroll" style={{ marginTop: 16 }}>
          <table className="data-table">
            <thead>
              <tr>
                <th>Minute (CST)</th>
                <th>Apple Watch Steps</th>
                <th>Fitbit Air Steps</th>
                <th>Delta (Fitbit − Apple)</th>
                <th>Export Decision</th>
              </tr>
            </thead>
            <tbody>
              {minutes.map((m, idx) => (
                <tr
                  key={m.minuteLabel}
                  tabIndex={0}
                  className={`interactive ${idx === selectedMinuteIdx ? "selected" : ""}`}
                  onClick={() => setSelectedMinuteIdx(idx)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" || e.key === " ") {
                      e.preventDefault();
                      setSelectedMinuteIdx(idx);
                    }
                  }}
                >
                  <td className="metric" style={{ fontWeight: 600 }}>{m.minuteLabel}</td>
                  <td className="metric">{m.appleSteps}</td>
                  <td className="metric">{m.fitbitSteps}</td>
                  <td className="metric">{m.delta >= 0 ? `+${m.delta}` : m.delta}</td>
                  <td>
                    <span className="pill">Suppressed (native coverage on both)</span>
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
