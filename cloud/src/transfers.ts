import type { TransferEndReason, TransferProgress } from "./contract";

export type Owner = { enrollment: string; route: string; vault: string; run: string };
// Application close codes shared by Android and iOS. Never copy a close
// reason or an exception message into D1 or a response.
const failures = {
  4100:"incomplete", 4101:"network", 4102:"revoked", 4103:"vault_unavailable",
  4104:"permission", 4105:"rejected", 4106:"invalid_data", 4107:"too_large",
  4108:"protocol", 4109:"import_failed", 4110:"report_failed",
} as const;
type Failure = typeof failures[keyof typeof failures] | "invalid_report" | "stream_closed" |
  "stream_error" | "storage_error" | `http_${number}`;
export type End = "cancelled" | "superseded" | "lost_owner" | {error:Failure};

export function closeOutcome(code: number): End {
  if (code === 4001) return "cancelled";
  if (code === 4002) return "superseded";
  if (code >= 4400 && code <= 4599) return {error:`http_${code - 4000}`};
  if (Object.hasOwn(failures,code)) return {error:failures[code as keyof typeof failures]};
  return {error:code === 1006 ? "stream_error" : "stream_closed"};
}
export type Activity = { enrollment: string; route: string; run?: string };

// Only one aggregate per enrollment survives. A run is a server-generated
// socket identity, never a client-supplied identifier or a wall-clock lease.
export class Transfers {
  constructor(private db: D1Database) {}

  async report(owner: Omit<Owner, "run">, p: TransferProgress, run: string | null, start: boolean) {
    const state = p.finished ? "completed" : run ? "active" : "checkpoint";
    const result = await this.db.prepare(`INSERT INTO transfer_progress
        (enrollment_id,completed,total,finished,phase,percent,eta_seconds,run_id,state,updated_at,end_reason)
      SELECT d.id,?,?,?,?,?,?,?,?,?,? FROM phone_routes r
      JOIN vaults v ON v.id=r.vault_id AND v.is_primary=1 AND v.revoked_at IS NULL
      JOIN account_devices d ON d.vault_id=v.id AND d.user_id=v.user_id AND d.device_id=r.device_id
      WHERE r.bearer_hash=? AND v.token_hash=? AND d.id=? AND d.revoked_at IS NULL
      ON CONFLICT(enrollment_id) DO UPDATE SET completed=excluded.completed,
        total=excluded.total,finished=excluded.finished,phase=excluded.phase,
        percent=excluded.percent,eta_seconds=excluded.eta_seconds,run_id=excluded.run_id,
        state=excluded.state,updated_at=excluded.updated_at,
        end_reason=excluded.end_reason,error_code=NULL
      WHERE ? OR (excluded.run_id=transfer_progress.run_id AND transfer_progress.state='active')
        OR (excluded.run_id IS NULL AND transfer_progress.run_id IS NULL
            AND (transfer_progress.finished=0 OR excluded.finished=1))`)
      .bind(p.completed,p.total,Number(p.finished),p.phase ?? null,p.percent ?? null,p.etaSeconds ?? null,
        run,state,new Date().toISOString(),p.finished ? "finished" : null,owner.route,owner.vault,owner.enrollment,Number(start)).run();
    // Replacing the aggregate can also archive the previous outcome.
    return result.meta.changes > 0;
  }

  async end(enrollment: string, run: string, outcome: End) {
    const reason = typeof outcome === "string" ? outcome : "error";
    const state = reason === "lost_owner" ? "abandoned" : reason;
    const error = typeof outcome === "string" ? null : outcome.error;
    await this.db.prepare(`UPDATE transfer_progress SET state=?,end_reason=?,error_code=?,updated_at=?,eta_seconds=NULL
      WHERE enrollment_id=? AND run_id=? AND state='active' AND finished=0`)
      .bind(state,reason,error,new Date().toISOString(),enrollment,run).run();
  }

  // Read the run ids BEFORE asking the relay about live work. If a new run
  // starts during reconciliation, the guarded end() cannot retire it.
  async snapshot(vaultId: string, relay: (link: string) => Promise<Activity[]>, devices?: string[]) {
    const {results} = await this.db.prepare(`SELECT v.token_hash,d.id,d.device_id,r.bearer_hash,
        p.run_id,p.state,p.end_reason,p.error_code,p.completed,p.total,p.finished,p.phase,p.percent,p.eta_seconds
      FROM vaults v
      JOIN account_devices d ON d.vault_id=v.id AND d.user_id=v.user_id AND d.revoked_at IS NULL
      LEFT JOIN phone_routes r ON r.vault_id=v.id AND r.device_id=d.device_id
      LEFT JOIN transfer_progress p ON p.enrollment_id=d.id
      WHERE v.id=? AND v.is_primary=1 AND v.revoked_at IS NULL`)
      .bind(vaultId).all<{
        token_hash:string; id:string; device_id:string; bearer_hash:string|null; run_id:string|null;
        state:string|null; end_reason:TransferEndReason|null; error_code:string|null; completed:number; total:number; finished:number;
        phase:TransferProgress["phase"]|null; percent:number|null; eta_seconds:number|null;
      }>();
    const activity = results.length && devices?.length !== 0 ? await relay(results[0].token_hash) : [];
    const history = new Map<string, TransferProgress>();
    let progress: TransferProgress | undefined;
    for (const d of results) {
      const linked = d.bearer_hash && (!devices || devices.includes(d.device_id));
      const live = linked ? activity.filter(a => a.enrollment === d.id && a.route === d.bearer_hash) : [];
      const owned = d.state === "active" && live.some(a => a.run && a.run === d.run_id);
      // A first report may commit between the D1 read and the live check.
      // The relay advertises a run only after accepting its first D1 write.
      const concurrent = live.find(a => a.run && a.run !== d.run_id);
      const replacement = concurrent && await this.db.prepare(`SELECT 1 FROM transfer_progress
        WHERE enrollment_id=? AND run_id=? AND state='active' AND finished=0`)
        .bind(d.id,concurrent.run).first();
      const uploading = live.some(a => !a.run);
      if (devices && d.state === "active" && d.run_id && !owned) {
        // Only a full vault heartbeat reconciles orphaned owners. An absent
        // device was replaced, a missing socket lost its owner. Neither is done.
        const replaced = activity.some(a => a.enrollment === d.id && a.run === d.run_id);
        await this.end(d.id, d.run_id, !linked || replaced || replacement ? "superseded" : "lost_owner");
      }
      const active = owned || uploading || replacement;
      const counts: TransferProgress = {
        completed:d.completed, total:d.total, finished:d.finished === 1,
        ...(d.phase && d.percent !== null ? {phase:d.phase,percent:d.percent} : {}),
        ...(d.eta_seconds !== null && active ? {etaSeconds:d.eta_seconds} : {}),
      };
      if (d.state && !replacement) {
        history.set(d.id, {
          ...counts,
          ...(!counts.finished && !active ? {paused:true} : {}),
          ...(d.end_reason ? {endReason:d.end_reason} : {}),
          ...(d.error_code ? {errorCode:d.error_code} : {}),
        });
      }
      if (!active) continue;
      // One pending upload can precede the first counter or follow an
      // earlier completion. Never modify the saved receipt to represent it.
      progress ??= !replacement && !counts.finished && counts.total > 0 && (owned || d.state === "checkpoint")
        ? counts : {completed:0,total:1,finished:false};
    }
    return {history,progress};
  }
}
