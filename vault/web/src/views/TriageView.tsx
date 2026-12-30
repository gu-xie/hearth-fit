import { useEffect, useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type { TriagePair, TriageResponse } from "../types";

interface TriageViewProps {
  triage: TriageResponse;
  onDecision: (iosId: string, androidId: string, decision: "keep_separate" | "pair" | "undo") => Promise<void>;
}

function fmtDur(sec: number): string {
  return `${Math.round(sec / 60)} min`;
}

export function TriageView({ triage, onDecision }: TriageViewProps) {
  const [selectedIdx, setSelectedIdx] = useState(0);
  const [pendingChoice, setPendingChoice] = useState<"keep_separate" | "pair">("keep_separate");
  const [busy, setBusy] = useState(false);

  const pairs = triage.pairs;
  const active: TriagePair | undefined = pairs[selectedIdx] ?? pairs[0];

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
      const k = e.key.toLowerCase();
      if (k === "j" && pairs.length > 0) {
        setSelectedIdx((i) => Math.min(pairs.length - 1, i + 1));
      } else if (k === "k" && pairs.length > 0) {
        setSelectedIdx((i) => Math.max(0, i - 1));
      } else if (k === "p") {
        setPendingChoice("pair");
      } else if (k === "s") {
        setPendingChoice("keep_separate");
      } else if (k === "c" && active && active.match_status === "needs_review" && !busy) {
        setBusy(true);
        void onDecision(active.ios_workout_id, active.android_workout_id, pendingChoice).finally(
          () => setBusy(false),
        );
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [active, busy, onDecision, pairs.length, pendingChoice]);

  const apply = async (decision: "keep_separate" | "pair" | "undo") => {
    if (!active) return;
    setBusy(true);
    try {
      await onDecision(active.ios_workout_id, active.android_workout_id, decision);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="grid-2">
      <section className="card">
        <div className="card-header">
          <div>
            <h2 className="card-title">Dedupe &amp; Triage Inbox</h2>
            <p className="card-subtitle">
              Keyboard: <kbd>J</kbd>/<kbd>K</kbd> navigate · <kbd>P</kbd> Pair · <kbd>S</kbd> Separate · <kbd>C</kbd> Confirm
            </p>
          </div>
          <span className="pill attention" data-testid="triage-needs-review-count">
            {triage.needs_review_count} needs review
          </span>
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          {pairs.map((p, idx) => (
            <button
              key={p.pair_id}
              type="button"
              onClick={() => setSelectedIdx(idx)}
              className="btn"
              style={{
                justifyContent: "space-between",
                width: "100%",
                padding: "12px 14px",
                background: idx === selectedIdx ? "var(--bg-selected)" : "var(--bg-elevated)",
                textAlign: "left",
              }}
            >
              <div>
                <div style={{ fontWeight: 600 }}>
                  {p.android_title} vs {p.ios_title}
                </div>
                <div className="card-subtitle">
                  Overlap: {Math.round(p.overlap_ios_ratio * 100)}% iOS / {Math.round(p.overlap_android_ratio * 100)}% Android
                </div>
              </div>
              {p.match_status === "needs_review" ? (
                <span className="pill attention">Needs Review</span>
              ) : p.match_status === "rejected_separate" ? (
                <span className="pill">Queued Separate</span>
              ) : (
                <span className="pill success">Paired</span>
              )}
            </button>
          ))}
        </div>
      </section>

      <section className="card">
        {active ? (
          <>
            <div className="card-header">
              <div>
                <h2 className="card-title">{active.android_title}</h2>
                <p className="card-subtitle">{active.reason}</p>
              </div>
              <span className="pill">
                {active.match_status === "needs_review"
                  ? "Pending decision"
                  : active.match_status === "rejected_separate"
                    ? "Kept separate (queued)"
                    : "Paired"}
              </span>
            </div>

            <div className="grid-2" style={{ marginBottom: 16 }}>
              <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
                <SourceMark source="apple" />
                <div style={{ fontWeight: 600, marginTop: 8 }}>{active.ios_title}</div>
                <div className="card-subtitle metric">{fmtDur(active.ios_duration_sec)}</div>
              </div>
              <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-hairline)" }}>
                <SourceMark source="fitbit" />
                <div style={{ fontWeight: 600, marginTop: 8 }}>{active.android_title}</div>
                <div className="card-subtitle metric">{fmtDur(active.android_duration_sec)}</div>
              </div>
            </div>

            {active.match_status === "needs_review" ? (
              <>
                <div style={{ display: "flex", gap: 8, marginBottom: 14, flexWrap: "wrap" }}>
                  <button
                    type="button"
                    className={`btn ${pendingChoice === "keep_separate" ? "primary" : ""}`}
                    onClick={() => setPendingChoice("keep_separate")}
                  >
                    Keep Separate (S)
                  </button>
                  <button
                    type="button"
                    className={`btn ${pendingChoice === "pair" ? "primary" : ""}`}
                    onClick={() => setPendingChoice("pair")}
                  >
                    Link as Dual-Recorded Pair (P)
                  </button>
                </div>

                <div className="banner" style={{ marginBottom: 14 }}>
                  <div>
                    <div style={{ fontWeight: 600 }}>Sync Impact Preview</div>
                    <div className="card-subtitle">
                      {pendingChoice === "keep_separate"
                        ? `Queues "${active.android_title}" to Apple Health and keeps "${active.ios_title}" independent in Health Connect.`
                        : `Links both sessions as one canonical workout and suppresses duplicate cross-ecosystem writes.`}
                    </div>
                  </div>
                </div>

                <button
                  type="button"
                  className="btn primary"
                  disabled={busy}
                  data-testid="triage-confirm-btn"
                  onClick={() => void apply(pendingChoice)}
                >
                  {busy ? "Applying…" : "Confirm Decision (C)"}
                </button>
              </>
            ) : (
              <div className="banner" data-testid="triage-resolved-banner">
                <span>
                  {active.match_status === "rejected_separate"
                    ? `Queued: "${active.android_title}" marked separate — cross-sync outbox updated.`
                    : `Linked: "${active.android_title}" paired with "${active.ios_title}" — duplicate export suppressed.`}
                </span>
                <button
                  type="button"
                  className="btn sm"
                  disabled={busy}
                  data-testid="triage-undo-btn"
                  onClick={() => void apply("undo")}
                >
                  Undo
                </button>
              </div>
            )}
          </>
        ) : (
          <p className="card-subtitle">No triage candidates in queue.</p>
        )}
      </section>
    </div>
  );
}
