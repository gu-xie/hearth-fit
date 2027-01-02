import { useMemo, useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type { AuditResponse, PolicyResponse } from "../types";

interface IntervalAuditViewProps {
  reportingDate: string;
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
  reportingDate,
  audit,
  policy,
  sprintUnpaired,
  onSwitchPolicy,
}: IntervalAuditViewProps) {
  const [selectedMinuteIdx, setSelectedMinuteIdx] = useState(0);
  const [switching, setSwitching] = useState(false);

  const wrongDate = audit.date != null && audit.date !== reportingDate;
  const warning = audit.date == null
    ? "This Vault only returns a fixed 15-minute demo window. Update Vault to audit the full reporting day."
    : wrongDate ? "Vault returned a different reporting date. Its minute readings are hidden." : null;

  const minutes: MinutePair[] = useMemo(() => {
    if (wrongDate) return [];
    const byTime = new Map<string, { apple: number; fitbit: number }>();
    for (const row of audit.raw_dual_minutes) {
      const start = Date.parse(row.start_time);
      if (!Number.isFinite(start)) continue;
      const local = new Date(start - 6 * 3600_000).toISOString();
      if (local.slice(0, 10) !== reportingDate) continue;
      const minute = local.slice(11, 16);
      const entry = byTime.get(minute) ?? { apple: 0, fitbit: 0 };
      if (row.ecosystem === "ios") entry.apple += row.steps ?? 0;
      else entry.fitbit += row.steps ?? 0;
      byTime.set(minute, entry);
    }
    return Array.from(byTime.entries())
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([minuteLabel, vals]) => ({
        minuteLabel,
        appleSteps: vals.apple,
        fitbitSteps: vals.fitbit,
        delta: vals.fitbit - vals.apple,
      }));
  }, [audit.raw_dual_minutes, reportingDate, wrongDate]);

  const minuteRange = minutes.length > 1
    ? `${minutes[0].minuteLabel}–${minutes[minutes.length - 1].minuteLabel}`
    : minutes[0]?.minuteLabel;
  const totalAppleWalk = minutes.reduce((s, m) => s + m.appleSteps, 0);
  const totalFitbitWalk = minutes.reduce((s, m) => s + m.fitbitSteps, 0);
  const currentPrimary = policy.current?.primary_watch_id ?? "apple_watch_ultra_3";
  const activeMinute = minutes[selectedMinuteIdx];
  function decisions(field: "export_ios" | "export_android") {
    const counts = new Map<string, number>();
    for (const interval of audit.intervals) {
      const decision = interval[field];
      counts.set(decision, (counts.get(decision) ?? 0) + 1);
    }
    return [...counts].map(([decision, n]) => `${decision.replaceAll("_", " ")} · ${n}`).join(", ")
      || "No interval decisions recorded.";
  }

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
            <h2 className="card-title">Reconciliation Policy &amp; Export Decisions</h2>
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
          {(["apple", "fitbit"] as const).map(source => {
            const apple = source === "apple";
            return (
              <div key={source} className="card">
                <SourceMark source={source} label={apple ? "Apple Health Destination" : "Health Connect Destination"} />
                <p className="card-subtitle" data-testid={apple ? "audit-apple-lane-status" : "audit-hc-lane-status"}>
                  {sprintUnpaired && "Queued after unpairing · "}
                  {decisions(apple ? "export_ios" : "export_android")}
                </p>
              </div>
            );
          })}
        </div>
      </section>

      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Minute-by-Minute Step Comparison</h2>
            {minuteRange && (
              <p className="card-subtitle" data-testid="audit-minute-range">{reportingDate} · {minuteRange} CST</p>
            )}
            <p className="card-subtitle" data-testid="audit-walk-totals">
              {minutes.length
                ? `iOS ${totalAppleWalk.toLocaleString()} steps vs Android ${totalFitbitWalk.toLocaleString()} steps (Δ ${totalFitbitWalk - totalAppleWalk})`
                : warning ? `Reporting date · ${reportingDate}` : `${reportingDate} · No minute readings available.`}
            </p>
          </div>
          {activeMinute && (
            <span className="pill metric" data-testid="selected-minute-summary">
              {activeMinute.minuteLabel} · Apple {activeMinute.appleSteps} · Fitbit {activeMinute.fitbitSteps} (Δ{" "}
              {activeMinute.delta})
            </span>
          )}
        </div>

        {warning && <p className="banner attention" role="status">{warning}</p>}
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
                  {m.minuteLabel}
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
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
}
