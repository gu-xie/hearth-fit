import type { TransferProgress } from "./contract";

export type Owner = { enrollment: string; route: string; vault: string; run: string };
export type End = "cancelled" | "superseded" | "abandoned";
export type Activity = { enrollment: string; route: string; run?: string };

// Only one aggregate per enrollment survives. A run is a server-generated
// socket identity, never a client-supplied identifier or a wall-clock lease.
export class Transfers {
  constructor(private db: D1Database) {}

  async report(owner: Omit<Owner, "run">, p: TransferProgress, run: string | null, start: boolean) {
    const state = p.finished ? "completed" : run ? "active" : "checkpoint";
    const result = await this.db.prepare(`INSERT INTO transfer_progress
        (enrollment_id,completed,total,finished,phase,percent,eta_seconds,run_id,state,updated_at)
      SELECT d.id,?,?,?,?,?,?,?,?,? FROM phone_routes r
      JOIN vaults v ON v.id=r.vault_id AND v.is_primary=1 AND v.revoked_at IS NULL
      JOIN account_devices d ON d.vault_id=v.id AND d.user_id=v.user_id AND d.device_id=r.device_id
      WHERE r.bearer_hash=? AND v.token_hash=? AND d.id=? AND d.revoked_at IS NULL
      ON CONFLICT(enrollment_id) DO UPDATE SET completed=excluded.completed,
        total=excluded.total,finished=excluded.finished,phase=excluded.phase,
        percent=excluded.percent,eta_seconds=excluded.eta_seconds,run_id=excluded.run_id,
        state=excluded.state,updated_at=excluded.updated_at
      WHERE ? OR (excluded.run_id=transfer_progress.run_id AND transfer_progress.state='active')
        OR (excluded.run_id IS NULL AND transfer_progress.run_id IS NULL
            AND (transfer_progress.finished=0 OR excluded.finished=1))`)
      .bind(p.completed,p.total,Number(p.finished),p.phase ?? null,p.percent ?? null,p.etaSeconds ?? null,
        run,state,new Date().toISOString(),owner.route,owner.vault,owner.enrollment,Number(start)).run();
    return result.meta.changes === 1;
  }

  async end(enrollment: string, run: string, state: End) {
    await this.db.prepare(`UPDATE transfer_progress SET state=?,updated_at=?,eta_seconds=NULL
      WHERE enrollment_id=? AND run_id=? AND state='active' AND finished=0`)
      .bind(state,new Date().toISOString(),enrollment,run).run();
  }

  // Read the run ids BEFORE asking the relay about live work. If a new run
  // starts during reconciliation, the guarded end() cannot retire it.
  async snapshot(vaultId: string, relay: (link: string) => Promise<Activity[]>, devices?: string[]) {
    const {results} = await this.db.prepare(`SELECT v.token_hash,d.id,d.device_id,r.bearer_hash,
        p.run_id,p.state,p.completed,p.total,p.finished,p.phase,p.percent,p.eta_seconds
      FROM vaults v
      JOIN account_devices d ON d.vault_id=v.id AND d.user_id=v.user_id AND d.revoked_at IS NULL
      LEFT JOIN phone_routes r ON r.vault_id=v.id AND r.device_id=d.device_id
      LEFT JOIN transfer_progress p ON p.enrollment_id=d.id
      WHERE v.id=? AND v.is_primary=1 AND v.revoked_at IS NULL`)
      .bind(vaultId).all<{
        token_hash:string; id:string; device_id:string; bearer_hash:string|null; run_id:string|null;
        state:string|null; completed:number; total:number; finished:number;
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
        await this.end(d.id, d.run_id, !linked || replaced || replacement ? "superseded" : "abandoned");
      }
      const active = owned || uploading || replacement;
      const counts: TransferProgress = {
        completed:d.completed, total:d.total, finished:d.finished === 1,
        ...(d.phase && d.percent !== null ? {phase:d.phase,percent:d.percent} : {}),
        ...(d.eta_seconds !== null && active ? {etaSeconds:d.eta_seconds} : {}),
      };
      if (d.state && !replacement) {
        history.set(d.id, counts.finished || active ? counts : {...counts, paused:true});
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
