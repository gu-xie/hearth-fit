import type { TransferProgress } from "./contract";

export function parseProgress(body: string): TransferProgress | undefined {
  if (body.length > 256) return;
  let value;
  try { value = JSON.parse(body); } catch { return; }
  const keys = value && Object.keys(value).sort().join(",");
  const extended = keys === "completed,finished,percent,phase,total" ||
    keys === "completed,etaSeconds,finished,percent,phase,total";
  if (extended && (!["recent", "history", "samples", "finishing", "complete"].includes(value.phase) ||
      !Number.isSafeInteger(value.percent) || value.percent < 0 || value.percent > 100 ||
      (value.phase === "complete") !== value.finished || (value.percent === 100) !== value.finished ||
      ("etaSeconds" in value && (!Number.isSafeInteger(value.etaSeconds) || value.etaSeconds < 0 ||
        value.etaSeconds > 604800 || value.finished)))) return;
  if (!value || (!extended && keys !== "completed,finished,total") ||
      !Number.isSafeInteger(value.total) || !Number.isSafeInteger(value.completed) ||
      value.completed < 0 || value.completed > value.total || value.total > 2147483647 ||
      typeof value.finished !== "boolean" || (value.finished && value.completed !== value.total)) {
    return;
  }
  const { completed, total, finished } = value;
  return { completed, total, finished,
    ...(extended ? { phase: value.phase, percent: value.percent, etaSeconds: value.etaSeconds } : {}) };
}
